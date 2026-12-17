package stapel.conventions

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.services.BuildService
import org.gradle.api.services.BuildServiceParameters
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import org.jetbrains.kotlin.gradle.targets.js.ir.KotlinJsIrLink
import org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest
import org.jetbrains.kotlin.gradle.targets.js.yarn.YarnLockMismatchReport
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.binaryen.BinaryenPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsRootPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnPlugin
import org.jetbrains.kotlin.gradle.targets.wasm.yarn.WasmYarnRootEnvSpec
import java.io.File

/**
 * Modules that have no `wasmJs` target yet, one per line: `<artifact or project name>=<reason>`. Every
 * other Kotlin multiplatform module of the build gets the target; `checkWasmTargets` keeps the file
 * honest (a reason per line, no stale line, no web module depending on an opted-out one).
 */
internal const val WASM_OPT_OUT = "gradle/wasm-opt-out.properties"

/** Karma configuration merged into every module's generated `karma.conf.js` (timeouts, test server). */
internal const val KARMA_CONFIG_DIR = "gradle/karma.config.d"

/** The opt-in every `wasmJs` compilation needs for `@JsFun`, `JsAny` and friends (Kotlin 2.4). */
internal const val WASM_JS_INTEROP_OPT_IN = "kotlin.js.ExperimentalWasmJsInterop"

/** Environment variable naming the Chrome / Chromium binary the browser tests launch headless. */
internal const val CHROME_BIN = "CHROME_BIN"

/** `name -> reason` from [WASM_OPT_OUT]; a line without `=` or with a blank reason maps to "". */
internal fun parseWasmOptOuts(lines: List<String>): Map<String, String> = lines
    .map { it.trim() }
    .filter { it.isNotEmpty() && !it.startsWith("#") }
    .associate { line -> line.substringBefore('=').trim() to line.substringAfter('=', "").trim() }

internal fun Project.wasmOptOuts(): Map<String, String> {
    val f = rootProject.file(WASM_OPT_OUT)
    return if (f.isFile) parseWasmOptOuts(f.readLines()) else emptyMap()
}

/**
 * The registry's web column: `true` with a `wasmJs` target, `false:<opt-out reason>` without one, empty
 * for a module that is not Kotlin multiplatform (Gradle plugins, lint rules, the BOM and the catalog).
 */
internal fun Project.webColumn(): String {
    val kmp = extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return ""
    if (kmp.targets.findByName("wasmJs") != null) return "true"
    return "false:" + (wasmOptOuts()[name] ?: "").replace('|', '/')
}

/** Whether this module is listed in [WASM_OPT_OUT] (with or without a reason: the gate judges the reason). */
internal fun Project.isWasmOptedOut(): Boolean = name in wasmOptOuts()

/**
 * The `wasmJs` browser target of a Stapel Kotlin multiplatform module, unless the module is opted out.
 * Tests run in a headless Chrome under Karma ([CHROME_BIN] names the binary; a missing one fails the
 * test task with that sentence, never a silent skip).
 */
@OptIn(ExperimentalWasmDsl::class)
internal fun Project.applyStapelWasm(kmp: KotlinMultiplatformExtension) {
    if (isWasmOptedOut()) return
    val karmaDir = rootProject.file(KARMA_CONFIG_DIR)
    kmp.wasmJs {
        browser {
            testTask {
                useKarma {
                    useChromeHeadless()
                    useConfigDirectory(karmaDir)
                }
            }
        }
        compilerOptions { optIn.add(WASM_JS_INTEROP_OPT_IN) }
    }
    configureWebToolchains()
    requireChromeForBrowserTests()
    serializeWasmTestLinks()
    tasks.named("stapelCheckFast").configure { dependsOn(tasks.matching { it.name == "wasmJsBrowserTest" }) }
}

/**
 * One `wasmJs` test-executable link at a time in the whole build. A link runs in the shared Kotlin daemon
 * (`kotlin.daemon.jvmargs`, 3 GB) and lowers every dependency of the test binary at once: a cold link of
 * `stapel-chat-ui-demo`'s tests alone takes the daemon to about 3.6 GB resident, so two or three of them
 * beside the JVM and Android compilations of a `--continue` run exhaust it (`GC overhead limit exceeded`
 * in a CI job). Compilations and the other tasks keep running in parallel around the one link.
 */
internal fun Project.serializeWasmTestLinks() {
    val slot = gradle.sharedServices.registerIfAbsent(WASM_TEST_LINK_SLOT, WasmTestLinkSlot::class.java) {
        maxParallelUsages.set(1)
    }
    tasks.withType(KotlinJsIrLink::class.java).configureEach {
        if (name.startsWith("compileTest") && name.endsWith("KotlinWasmJs")) usesService(slot)
    }
}

/** The build service whose single slot [serializeWasmTestLinks] hands to one link at a time. */
abstract class WasmTestLinkSlot : BuildService<BuildServiceParameters.None>

private const val WASM_TEST_LINK_SLOT = "stapelWasmTestLinkSlot"

/** Fails a browser test task up front, with the fix, when [CHROME_BIN] does not name an executable. */
internal fun Project.requireChromeForBrowserTests() {
    val chrome = providers.environmentVariable(CHROME_BIN)
    tasks.withType(KotlinJsTest::class.java).configureEach {
        val label = path
        doFirst("requireChrome") {
            val bin = chrome.orNull
            val problem = when {
                bin.isNullOrBlank() -> "$CHROME_BIN is not set"
                !File(bin).canExecute() -> "$CHROME_BIN=$bin is not an executable file"
                else -> null
            }
            if (problem != null) {
                throw GradleException(
                    "$label runs the wasmJs tests in a headless Chrome and $problem. Install one " +
                        "(`npx playwright install chromium-headless-shell`, or any Chrome/Chromium 119+) and export " +
                        "$CHROME_BIN=<path to its binary>; `source scripts/env.sh` finds a Playwright-installed one. " +
                        "The browser is always started headless with its own profile (see docs/gates.md).",
                )
            }
        }
    }
}

/**
 * Node.js, Yarn and binaryen come from the Ivy repositories declared in `settings.gradle.kts` (the build
 * forbids project repositories); a `null` download base URL tells the Kotlin plugin not to add its own.
 * The Yarn lock of the wasm tooling lives in `kotlin-js-store/wasm/yarn.lock`, is committed, and a
 * mismatch or a lock that is new to the checkout fails the build (`kotlinWasmUpgradeYarnLock` rewrites it).
 */
@OptIn(ExperimentalWasmDsl::class)
internal fun Project.configureWebToolchains() {
    plugins.withType(WasmNodeJsPlugin::class.java) {
        extensions.findByType(WasmNodeJsEnvSpec::class.java)?.downloadBaseUrl?.set(null as String?)
    }
    plugins.withType(WasmNodeJsRootPlugin::class.java) {
        extensions.findByType(WasmNodeJsEnvSpec::class.java)?.downloadBaseUrl?.set(null as String?)
    }
    plugins.withType(BinaryenPlugin::class.java) {
        extensions.findByType(BinaryenEnvSpec::class.java)?.downloadBaseUrl?.set(null as String?)
    }
    plugins.withType(WasmYarnPlugin::class.java) {
        extensions.findByType(WasmYarnRootEnvSpec::class.java)?.apply {
            downloadBaseUrl.set(null as String?)
            yarnLockMismatchReport.set(YarnLockMismatchReport.FAIL)
            reportNewYarnLock.set(true)
            yarnLockAutoReplace.set(false)
        }
    }
}

/** `path|name|hasWasm|projectDeps` per Kotlin multiplatform Stapel module (main edges only). */
internal fun Project.wasmRows(): List<String> = rootProject.subprojects
    .filter { it.extensions.extraProperties.has(FAMILY_PROPERTY) }
    .mapNotNull { p ->
        val kmp = p.extensions.findByType(KotlinMultiplatformExtension::class.java) ?: return@mapNotNull null
        val hasWasm = kmp.targets.any { it.platformType == KotlinPlatformType.wasm }
        val deps = p.configurations
            .filter { c -> c.name.endsWith("Api") || c.name.endsWith("Implementation") }
            .filter { c -> !c.name.contains("Test", ignoreCase = false) && (c.name.startsWith("commonMain") || c.name.startsWith("wasmJsMain") || c.name.startsWith("skikoMain") || c.name.startsWith("webMain")) }
            .flatMap { c -> c.dependencies.withType(org.gradle.api.artifacts.ProjectDependency::class.java).map { it.path } }
            .distinct().sorted()
        "${p.path}|${p.name}|$hasWasm|${deps.joinToString(",")}"
    }
    .sortedBy { it.substringBefore('|') }

/**
 * `checkWasmTargets` (root): every Kotlin multiplatform module has a `wasmJs` target or a line in
 * [WASM_OPT_OUT] with a reason; every line names a module of the build that indeed has no target; a module
 * with the target never depends (main edges) on an opted-out one.
 */
abstract class CheckWasmTargets : DefaultTask() {
    /** Rows from [wasmRows]. */
    @get:Input abstract val rows: ListProperty<String>

    /** gradle/wasm-opt-out.properties. */
    @get:InputFiles @get:PathSensitive(PathSensitivity.RELATIVE) abstract val optOut: ConfigurableFileCollection

    /** Stamp. */
    @get:OutputFile abstract val stamp: RegularFileProperty

    @TaskAction
    fun run() {
        val optOuts = parseWasmOptOuts(optOut.files.filter { it.isFile }.flatMap { it.readLines() })
        val errors = wasmTargetErrors(rows.get(), optOuts)
        if (errors.isNotEmpty()) {
            throw GradleException("checkWasmTargets failed ($WASM_OPT_OUT):\n" + errors.joinToString("\n") { "  - $it" })
        }
        stamp.get().asFile.apply { parentFile.mkdirs() }.writeText("ok\n")
    }
}

/** The rules of [CheckWasmTargets], over rows `path|name|hasWasm|deps` and the opt-out table. */
internal fun wasmTargetErrors(rows: List<String>, optOuts: Map<String, String>): List<String> {
    data class M(val path: String, val name: String, val wasm: Boolean, val deps: List<String>)
    val modules = rows.map { r ->
        val p = r.split("|")
        M(p[0], p[1], p[2].toBoolean(), p[3].split(",").filter { it.isNotEmpty() })
    }
    val byPath = modules.associateBy { it.path }
    val errors = mutableListOf<String>()
    for ((name, reason) in optOuts) {
        val m = modules.firstOrNull { it.name == name }
        when {
            m == null -> errors += "'$name' is listed but no Kotlin multiplatform module of that name exists; remove the line"
            reason.isBlank() -> errors += "'$name' is opted out without a reason; write `$name=<why the web cannot have it yet>`"
            m.wasm -> errors += "'$name' is listed but has a wasmJs target; remove the line"
        }
    }
    for (m in modules) {
        if (!m.wasm && m.name !in optOuts) {
            errors += "${m.path} has no wasmJs target and no line in $WASM_OPT_OUT; add the target or `${m.name}=<reason>`"
        }
        if (m.wasm) {
            m.deps.mapNotNull { byPath[it] }.filter { !it.wasm }.forEach { d ->
                errors += "${m.path} has a wasmJs target but depends on ${d.path}, which has none " +
                    "(${optOuts[d.name]?.ifBlank { null } ?: "no reason given"}); opt ${m.name} out too or give ${d.name} the target"
            }
        }
    }
    return errors
}

internal fun Project.registerWasmTargetsCheck() {
    val check = tasks.register("checkWasmTargets", CheckWasmTargets::class.java) {
        group = STAPEL_GATES
        description = "Every KMP module has a wasmJs target or an opt-out line with a reason ($WASM_OPT_OUT)."
        rows.set(provider { wasmRows() })
        optOut.from(file(WASM_OPT_OUT))
        stamp.set(layout.buildDirectory.file("stapel-gates/checkWasmTargets"))
    }
    tasks.named("check").configure { dependsOn(check) }
    tasks.named("stapelCheckFast").configure { dependsOn(check) }
}
