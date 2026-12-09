package stapel.tools.lint.gradle

import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.PathSensitivity
import java.io.File
import java.util.Properties

/**
 * `stapelLint { }`: where the baseline and the project's overlay live, and which detekt runs the rules.
 *
 * @property baseline the ratchet file (default `lint-baseline.txt` next to the build file).
 * @property config an optional overlay on the rule set's defaults (default `stapel-lint.yml` at the root
 *   project, used when present): extra exempt paths, extra symbols, extra handlers.
 * @property detektVersion detekt's version (default: the one stapel-kmp tested the rules with).
 * @property rulesClasspath when not empty, the rule set from these files instead of the Maven coordinate.
 */
abstract class StapelLintExtension {
    /** The ratchet baseline. */
    abstract val baseline: RegularFileProperty

    /** The project's configuration overlay. */
    abstract val config: RegularFileProperty

    /** detekt version. */
    abstract val detektVersion: Property<String>

    /** Local rule set files (tests, a checkout); empty = `stapel-lint-rules` at the plugin's version. */
    abstract val rulesClasspath: ConfigurableFileCollection
}

/**
 * Runs the Stapel rule set (`stapel-lint-rules`) over every `src/<sourceSet>/kotlin` directory of the
 * project: `stapelLint` (group verification, part of `check`) fails on a finding the baseline does not
 * hold and on a baseline entry that no longer occurs; `stapelLintBaseline` rewrites the baseline.
 * The same runner and the same rules gate every module of stapel-kmp.
 */
class StapelLintPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val props = Properties().apply {
            StapelLintPlugin::class.java.getResourceAsStream("/stapel/lint/plugin.properties")!!.use { load(it) }
        }
        val ext = project.extensions.create("stapelLint", StapelLintExtension::class.java)
        ext.baseline.convention(project.layout.projectDirectory.file("lint-baseline.txt"))
        val rootOverlay = project.rootProject.layout.projectDirectory.file("stapel-lint.yml")
        ext.config.convention(project.provider { rootOverlay.takeIf { it.asFile.isFile } })
        ext.detektVersion.convention(props.getProperty("detekt"))

        val runtime = project.configurations.create("stapelLintRuntime") { c ->
            c.isCanBeConsumed = false
            c.isCanBeResolved = true
            c.description = "detekt and the Stapel rule set, for stapelLint."
        }
        runtime.defaultDependencies { deps ->
            deps.add(project.dependencies.create("dev.detekt:detekt-cli:${ext.detektVersion.get()}"))
            if (ext.rulesClasspath.isEmpty) {
                deps.add(project.dependencies.create("${props.getProperty("group")}:stapel-lint-rules:${props.getProperty("version")}"))
            }
        }
        val classpath = project.files(runtime, ext.rulesClasspath)
        val srcDir = project.file("src")
        val sourceRoots = project.provider {
            srcDir.listFiles().orEmpty().map { File(it, "kotlin") }.filter { it.isDirectory }.sortedBy { it.path }
        }
        val report = project.layout.buildDirectory.file("stapel-lint/findings.txt")
        val label = project.path
        fun JavaExec.common(update: Boolean) {
            this.classpath = classpath
            mainClass.set(MAIN)
            maxHeapSize = "1g"
            inputs.files(sourceRoots).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("sources")
            inputs.files(ext.config.map { listOf(it.asFile) }.orElse(emptyList())).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("overlay")
            onlyIf("has Kotlin sources") { sourceRoots.get().isNotEmpty() }
            val moduleDir = project.projectDir
            argumentProviders.add {
                buildList {
                    add("--module-dir"); add(moduleDir.absolutePath)
                    add("--label"); add(label)
                    add("--input"); add(sourceRoots.get().joinToString(",") { it.absolutePath })
                    ext.config.orNull?.let { add("--config"); add(it.asFile.absolutePath) }
                    add("--baseline"); add(ext.baseline.get().asFile.absolutePath)
                    add("--report"); add(report.get().asFile.absolutePath)
                    if (update) add("--update-baseline")
                }
            }
        }
        val check = project.tasks.register("stapelLint", JavaExec::class.java) { t ->
            t.group = "verification"
            t.description = "Stapel rules over every Kotlin source set; new findings and stale baseline entries fail."
            t.common(update = false)
            t.inputs.files(ext.baseline).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("baseline")
            t.outputs.file(report)
        }
        project.tasks.register("stapelLintBaseline", JavaExec::class.java) { t ->
            t.group = "verification"
            t.description = "Rewrites the Stapel lint baseline from the current findings."
            t.common(update = true)
            t.outputs.upToDateWhen { false }
        }
        project.pluginManager.withPlugin("lifecycle-base") {
            project.tasks.named("check").configure { it.dependsOn(check) }
        }
    }

    private companion object {
        const val MAIN = "stapel.tools.lint.cli.StapelLint"
    }
}
