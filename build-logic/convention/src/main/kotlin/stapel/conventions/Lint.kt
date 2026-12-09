package stapel.conventions

import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.KotlinJvm
import com.vanniktech.maven.publish.MavenPublishBaseExtension
import com.vanniktech.maven.publish.SourcesJar
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.tasks.JavaExec
import org.gradle.api.tasks.PathSensitivity
import org.jetbrains.kotlin.gradle.dsl.KotlinJvmProjectExtension
import org.jetbrains.kotlin.gradle.dsl.abi.ExperimentalAbiValidation
import java.io.File

/** Project path of the rule set; every other module's `checkStapelLint` runs it. */
internal const val LINT_RULES_PATH = ":tools:lint:rules"

/** Entry point of the rule set's runner (detekt in-process + the baseline ratchet). */
internal const val LINT_MAIN_CLASS = "stapel.tools.lint.cli.StapelLint"

/** The repository's overlay on the rule set's default configuration (module exemptions as data). */
internal const val LINT_OVERLAY = "gradle/stapel-lint.yml"

/** Per-module ratchet: findings the module carried when the gate landed; it may only shrink. */
internal const val LINT_BASELINE = "lint-baseline.txt"

/** `tools/lint/rules` → `stapel-lint-rules`. */
internal fun lintRulesArtifact(p: Project): String =
    "stapel-" + p.path.split(':').filter { it.isNotEmpty() }.drop(1).joinToString("-")

/**
 * `stapel.lint-rules`: the published detekt rule set (`tools/lint/rules` → `stapel-lint-rules`), a plain
 * JVM jar detekt loads as a plugin. detekt itself is `compileOnly`: the build that runs the lint brings
 * the runtime, so no POM of ours names a detekt pre-release.
 */
class LintRulesPlugin : Plugin<Project> {
    @OptIn(ExperimentalAbiValidation::class)
    override fun apply(target: Project) = with(target) {
        val ext = applyStapelBase(StapelFamily.LINT_RULES)
        applyJvmToolBasics()
        pluginManager.apply("java-library")
        applyStapelDepcheck(ext)
        extensions.configure(KotlinJvmProjectExtension::class.java) {
            explicitApi()
            abiValidation { }
        }
        tasks.named("stapelCheckFast").configure { dependsOn(tasks.matching { it.name == "checkKotlinAbi" }) }
        applyStapelDokka(ext)
        applyStapelPublish(ext, lintRulesArtifact(this))
        extensions.configure(MavenPublishBaseExtension::class.java) {
            configure(KotlinJvm(JavadocJar.Empty(), SourcesJar.Sources()))
        }
        Unit
    }
}

/**
 * `checkStapelLint` (every module with Kotlin sources, part of `stapelCheckFast`) runs the Stapel rule
 * set over `src/<sourceSet>/kotlin` and compares the findings with the module's `lint-baseline.txt`: a
 * finding the baseline does not hold fails, and so does a baseline entry that no longer occurs (the
 * baseline only shrinks). `stapelLintBaseline` rewrites the baseline from the current findings.
 */
internal fun Project.registerStapelLint() {
    if (path == LINT_RULES_PATH) return
    val rules = rootProject.findProject(LINT_RULES_PATH) ?: return
    val runtime = configurations.create("stapelLintRuntime") {
        isCanBeConsumed = false
        isCanBeResolved = true
        description = "detekt and the Stapel rule set, for checkStapelLint."
    }
    dependencies.add(runtime.name, lib("detekt-cli"))
    dependencies.add(runtime.name, dependencies.project(mapOf("path" to rules.path)))
    val srcDir = file("src")
    val moduleDir = projectDir
    val sourceRoots = provider {
        srcDir.listFiles().orEmpty().map { File(it, "kotlin") }.filter { it.isDirectory }.sortedBy { it.path }
    }
    val baseline = layout.projectDirectory.file(LINT_BASELINE)
    val overlay = rootProject.layout.projectDirectory.file(LINT_OVERLAY)
    val report = layout.buildDirectory.file("stapel-lint/findings.txt")
    val label = path
    fun JavaExec.common(update: Boolean) {
        classpath = runtime
        mainClass.set(LINT_MAIN_CLASS)
        maxHeapSize = "1g"
        inputs.files(sourceRoots).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("sources")
        inputs.file(overlay).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("overlay")
        onlyIf("has Kotlin sources") { sourceRoots.get().isNotEmpty() }
        argumentProviders.add {
            buildList {
                add("--module-dir"); add(moduleDir.absolutePath)
                add("--label"); add(label)
                add("--input"); add(sourceRoots.get().joinToString(",") { it.absolutePath })
                add("--config"); add(overlay.asFile.absolutePath)
                add("--baseline"); add(baseline.asFile.absolutePath)
                add("--report"); add(report.get().asFile.absolutePath)
                if (update) add("--update-baseline")
            }
        }
    }
    val check = tasks.register("checkStapelLint", JavaExec::class.java) {
        group = STAPEL_GATES
        description = "Stapel detekt rules over every source set; new findings and stale baseline entries fail ($LINT_BASELINE)."
        common(update = false)
        inputs.files(baseline).withPathSensitivity(PathSensitivity.RELATIVE).withPropertyName("baseline")
        outputs.file(report)
    }
    tasks.register("stapelLintBaseline", JavaExec::class.java) {
        group = "stapel lint"
        description = "Rewrites $LINT_BASELINE from the current findings (the foreman's step on a committed tree)."
        common(update = true)
        outputs.upToDateWhen { false }
    }
    pluginManager.withPlugin("lifecycle-base") { tasks.named("check").configure { dependsOn(check) } }
}
