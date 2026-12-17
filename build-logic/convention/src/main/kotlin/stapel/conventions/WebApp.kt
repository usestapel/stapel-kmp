package stapel.conventions

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Internal
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.process.ExecOperations
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import stapel.tools.web.gradle.pwa.installStapelPwa
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Properties
import java.util.zip.Deflater
import java.util.zip.GZIPOutputStream
import javax.inject.Inject

/** What `stapel.web-app` needs from the module: its size budget and its browser smoke script. */
abstract class StapelWebAppExtension {
    /** `wasm.raw`, `wasm.gzip`, `js.raw`, `js.gzip` in bytes: the production build's ceilings. */
    abstract val sizeBudget: RegularFileProperty

    /** A Node script run as `node <script> <distribution dir> <report dir>` with `CHROME_BIN` set. */
    abstract val smokeScript: RegularFileProperty
}

/**
 * `stapel.web-app`: a `wasmJs` application module. Adds `checkWebSize` (the production distribution
 * against the module's budget) and `webSmoke` (the module's Node script driving headless Chrome over the
 * production distribution; skipped with a notice when `CHROME_BIN` is unset); `check` and
 * `stapelCheckWeb` (part of `stapelCheckFast`) run both. `stapelPwa { }` is the published web plugin's (an installable web app).
 */
class WebAppPlugin : Plugin<Project> {
    override fun apply(target: Project) = with(target) {
        val ext = extensions.create("stapelWebApp", StapelWebAppExtension::class.java)
        installStapelPwa()
        val distribution = layout.buildDirectory.dir("dist/wasmJs/productionExecutable")
        val size = tasks.register("checkWebSize", CheckWebSize::class.java) {
            group = "verification"
            description = "Fails when the production web build exceeds the module's size budget."
            dependsOn("wasmJsBrowserDistribution")
            this.distribution.set(distribution)
            budget.set(ext.sizeBudget)
            report.set(layout.buildDirectory.file("reports/web-size.txt"))
        }
        val chrome = providers.environmentVariable(CHROME_BIN)
        val node = extensions.getByType(WasmNodeJsEnvSpec::class.java).executable
        val smoke = tasks.register("webSmoke", WebSmoke::class.java) {
            group = "verification"
            description = "Runs the module's headless-Chrome smoke over the production web build."
            dependsOn("wasmJsBrowserDistribution", ":kotlinWasmNpmInstall", "kotlinWasmNodeJsSetup")
            this.distribution.set(distribution)
            script.set(ext.smokeScript)
            nodeExecutable.set(node)
            chromeBin.set(chrome.orElse(""))
            nodeModules.set(rootProject.layout.buildDirectory.dir("wasm/node_modules"))
            reports.set(layout.buildDirectory.dir("reports/web-smoke"))
            outputs.upToDateWhen { false }
            onlyIf("$CHROME_BIN points at a Chrome") { chromeBin.get().isNotBlank() }
        }
        tasks.named("check") { dependsOn(size, smoke) }
        tasks.named(STAPEL_CHECK_WEB) { dependsOn(size, smoke) }
        Unit
    }
}

/** Sums the raw and gzip size of the distribution's `.wasm` and `.js` files and holds them to a budget. */
abstract class CheckWebSize : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val distribution: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val budget: RegularFileProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val files = distribution.get().asFile.walkTopDown().filter { it.isFile }.toList()
        val measured = webSizes(files)
        val limits = Properties().apply { budget.get().asFile.reader().use { load(it) } }
        val lines = measured.entries.sortedBy { it.key }.map { (key, bytes) -> "$key=$bytes" }
        report.get().asFile.writeText(lines.joinToString("\n", postfix = "\n"))
        logger.lifecycle("web size: " + lines.joinToString(", "))
        val over = webSizeErrors(measured, limits.stringPropertyNames().associateWith { limits.getProperty(it).trim() })
        if (over.isNotEmpty()) {
            throw GradleException("The production web build is over its budget (${budget.get().asFile.name}):\n" + over.joinToString("\n") { "  $it" })
        }
    }
}

/** Raw and gzip bytes of the `.wasm` and of the `.js` files among [files], keyed `wasm.raw` … `js.gzip`. */
internal fun webSizes(files: List<File>): Map<String, Long> {
    val out = mutableMapOf<String, Long>()
    for (kind in listOf("wasm", "js")) {
        val ofKind = files.filter { it.extension == kind }
        out["$kind.raw"] = ofKind.sumOf { it.length() }
        out["$kind.gzip"] = ofKind.sumOf { gzipSize(it.readBytes()) }
    }
    return out
}

/** Every budget line that is malformed, unknown or exceeded; a measured size without a budget is an error too. */
internal fun webSizeErrors(measured: Map<String, Long>, budget: Map<String, String>): List<String> {
    val errors = mutableListOf<String>()
    for (key in budget.keys.sorted()) {
        val limit = budget.getValue(key).toLongOrNull()
        val size = measured[key]
        when {
            size == null -> errors += "$key: not a measured size (known: ${measured.keys.sorted().joinToString()})"
            limit == null || limit <= 0 -> errors += "$key: '${budget[key]}' is not a byte count"
            size > limit -> errors += "$key: $size bytes > budget $limit (+${size - limit})"
        }
    }
    for (key in measured.keys.sorted() - budget.keys) errors += "$key: no budget line"
    return errors
}

private fun gzipSize(bytes: ByteArray): Long {
    val sink = ByteArrayOutputStream()
    object : GZIPOutputStream(sink) {
        init {
            def.setLevel(Deflater.BEST_COMPRESSION)
        }
    }.use { it.write(bytes) }
    return sink.size().toLong()
}

/** `node <script> <distribution> <reports>` with Chrome and the build's `node_modules` on hand. */
abstract class WebSmoke @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val distribution: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val script: RegularFileProperty

    @get:Input
    abstract val nodeExecutable: Property<String>

    @get:Internal
    abstract val chromeBin: Property<String>

    @get:Internal
    abstract val nodeModules: DirectoryProperty

    @get:OutputDirectory
    abstract val reports: DirectoryProperty

    @TaskAction
    fun run() {
        val out = reports.get().asFile.apply { deleteRecursively(); mkdirs() }
        exec.exec {
            commandLine(nodeExecutable.get(), script.get().asFile.absolutePath, distribution.get().asFile.absolutePath, out.absolutePath)
            environment(CHROME_BIN, chromeBin.get())
            environment("NODE_PATH", nodeModules.get().asFile.absolutePath)
        }
    }
}
