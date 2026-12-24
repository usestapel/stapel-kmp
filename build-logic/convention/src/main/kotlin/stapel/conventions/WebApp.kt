package stapel.conventions

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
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
    /**
     * The production build's ceilings in bytes: `base.wasm.raw`, `base.wasm.gzip`, `base.js.raw`, `base.js.gzip`
     * (the app without domain bricks), and one `brick.<key>` line per brick of [bricks] that adds to them.
     */
    abstract val sizeBudget: RegularFileProperty

    /** Keys of the domain bricks in the build; empty for an app that budgets its size as a whole. */
    abstract val bricks: ListProperty<String>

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
            bricks.set(ext.bricks)
            partial.set(providers.gradleProperty(SHOWCASE_BRICKS).map { true }.orElse(false))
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

/**
 * Sums the raw and gzip size of the distribution's `.wasm` and `.js` files and holds them to a budget: the
 * `base.` lines plus the caps of the bricks in the build. The ceiling is computed here, never written down,
 * so a new brick brings its own line and leaves everybody else's alone.
 */
abstract class CheckWebSize : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val distribution: DirectoryProperty

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val budget: RegularFileProperty

    @get:Input
    abstract val bricks: ListProperty<String>

    /** The build was narrowed to some bricks to measure them: lines of the others are not stale. */
    @get:Input
    abstract val partial: Property<Boolean>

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
        val budgeted = webSizeBudget(limits.stringPropertyNames().associateWith { limits.getProperty(it).trim() }, bricks.get(), partial.get())
        logger.lifecycle("web size ceiling: " + budgeted.ceiling.entries.sortedBy { it.key }.joinToString { (key, bytes) -> "$key=$bytes" })
        val over = budgeted.errors + webSizeErrors(measured, budgeted.ceiling)
        if (over.isNotEmpty()) {
            throw GradleException(
                "The production web build does not keep its budget (${budget.get().asFile.name}, docs/gates.md, 'The web size budget'):\n" +
                    over.joinToString("\n") { "  $it" },
            )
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

/** Raw and gzip bytes of `.wasm` one brick may add unless its line gives a reason for more. */
internal const val DEFAULT_BRICK_WASM_RAW = 700_000L
internal const val DEFAULT_BRICK_WASM_GZIP = 250_000L

private val WEB_SIZE_KEYS = listOf("wasm.raw", "wasm.gzip", "js.raw", "js.gzip")
private val BRICK_CAP = Regex("""(\d+)\s*/\s*(\d+)(?:\s+(\S.*))?""")

/** The [ceiling] a budget file gives a build, by measured key, and what is wrong with the file. */
internal class WebSizeBudget(val ceiling: Map<String, Long>, val errors: List<String>)

/**
 * The ceiling for a build with [bricks]: the `base.` lines plus each brick's cap. A brick's line is
 * `brick.<key>=default` or `brick.<key>=<wasm raw>/<wasm gzip> <reason>`, the reason being required above the
 * default. A brick without a line is an error naming the line to add; so is a line without its brick, unless
 * the build is [partial].
 */
internal fun webSizeBudget(lines: Map<String, String>, bricks: List<String>, partial: Boolean = false): WebSizeBudget {
    val errors = mutableListOf<String>()
    val ceiling = mutableMapOf<String, Long>()
    for (key in WEB_SIZE_KEYS) {
        val line = lines["base.$key"]
        val bytes = line?.toLongOrNull()
        when {
            line == null -> errors += "base.$key: no line"
            bytes == null || bytes <= 0 -> errors += "base.$key: '$line' is not a byte count"
            else -> ceiling[key] = bytes
        }
    }
    val caps = lines.filterKeys { it.startsWith("brick.") }.mapKeys { it.key.removePrefix("brick.") }
    for (brick in bricks.sorted()) {
        val line = caps[brick]
        if (line == null) {
            errors += "brick '$brick' is in the build without a line; add `brick.$brick=default`" +
                " (at most $DEFAULT_BRICK_WASM_RAW bytes of wasm, $DEFAULT_BRICK_WASM_GZIP gzip), or `brick.$brick=<raw>/<gzip> <why it needs more>`"
            continue
        }
        val cap = BRICK_CAP.matchEntire(line)
        val raw = if (line == "default") DEFAULT_BRICK_WASM_RAW else cap?.groupValues?.get(1)?.toLongOrNull()
        val gzip = if (line == "default") DEFAULT_BRICK_WASM_GZIP else cap?.groupValues?.get(2)?.toLongOrNull()
        if (raw == null || gzip == null) {
            errors += "brick.$brick: '$line' is neither `default` nor `<wasm raw>/<wasm gzip> <reason>`"
            continue
        }
        if ((raw > DEFAULT_BRICK_WASM_RAW || gzip > DEFAULT_BRICK_WASM_GZIP) && cap?.groupValues?.get(3).isNullOrBlank()) {
            errors += "brick.$brick: more than the default ($DEFAULT_BRICK_WASM_RAW/$DEFAULT_BRICK_WASM_GZIP) needs its reason on the line"
        }
        ceiling["wasm.raw"]?.let { ceiling["wasm.raw"] = it + raw }
        ceiling["wasm.gzip"]?.let { ceiling["wasm.gzip"] = it + gzip }
    }
    if (!partial) for (brick in caps.keys.sorted() - bricks.toSet()) errors += "brick.$brick: no such brick in the build; remove the line"
    for (key in lines.keys.sorted()) {
        if (!key.startsWith("brick.") && key.removePrefix("base.").let { it == key || it !in WEB_SIZE_KEYS }) {
            errors += "$key: unknown line (known: ${WEB_SIZE_KEYS.joinToString { "base.$it" }}, brick.<key>)"
        }
    }
    return WebSizeBudget(ceiling, errors)
}

/** Every measured size over its [ceiling]. */
internal fun webSizeErrors(measured: Map<String, Long>, ceiling: Map<String, Long>): List<String> =
    ceiling.keys.sorted().mapNotNull { key ->
        val size = measured.getValue(key)
        val limit = ceiling.getValue(key)
        if (size <= limit) return@mapNotNull null
        "$key: $size bytes > $limit, the base plus the bricks' caps (+${size - limit})." +
            " What one brick adds: -P$SHOWCASE_BRICKS=<key> against -P$SHOWCASE_BRICKS=none"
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
