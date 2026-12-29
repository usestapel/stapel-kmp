package stapel.conventions

import org.gradle.api.GradleException
import org.gradle.api.Project
import java.io.File

/**
 * Names derived from a module's directory: nothing is typed twice.
 *
 * @property artifactId Maven artifact id and Gradle project name.
 * @property packageName Kotlin package every source file must live in (or below);
 *   also the Android namespace.
 * @property brick brick key for `bricks/<brick>/…`, null otherwise.
 * @property part part key for `bricks/<brick>/parts/<part>/…`, null for the brick's main modules.
 */
data class StapelNames(val artifactId: String, val packageName: String, val brick: String?, val part: String? = null)

/**
 * Where a brick module lives: `bricks/<brick>/<kind>`, or `bricks/<brick>/parts/<part>/<kind>`.
 *
 * @property key `<brick>` or `<brick>-<part>`: the artifact id without `stapel-` and without the kind's suffix.
 * @property home the directory holding the module directories.
 */
internal data class BrickDir(val brick: String, val part: String?, val kind: String) {
    val key: String get() = if (part == null) brick else "$brick-$part"
    val home: String get() = if (part == null) "bricks/$brick" else "bricks/$brick/parts/$part"
}

/** The [BrickDir] of a directory relative to the root, null for anything else (adapters included). */
internal fun brickDir(rel: String): BrickDir? {
    val p = rel.split('/')
    return when {
        p[0] != "bricks" -> null
        p.size == 3 -> BrickDir(p[1], null, p[2])
        p.size == 5 && p[2] == "parts" -> BrickDir(p[1], p[3], p[4])
        else -> null
    }
}

/**
 * Words no dash-separated segment of a part's name may be. They name the brick's own modules (`stapel-<brick>-ui`),
 * packages (`stapel.<brick>.api`) or published platform artifacts (`stapel-<brick>-jvm`), which the part would collide
 * with, or a kind of artifact that checks treat by its suffix (`*-room`, `*-gradle-plugin`).
 */
internal val RESERVED_PART_WORDS =
    setOf("domain", "ui", "demo", "e2e", "testing", "adapters", "parts", "api", "di", "generated") +
        setOf("jvm", "android", "iosarm64", "iossimulatorarm64", "wasm", "room", "gradle")

private fun checkPartName(brick: String, part: String) {
    if (!Regex("[a-z][a-z0-9]*(-[a-z0-9]+)*").matches(part)) {
        throw GradleException("bricks/$brick/parts/$part: name a part in lower-case kebab-case.")
    }
    val reserved = part.split('-').filter { it in RESERVED_PART_WORDS }
    if (reserved.isNotEmpty()) {
        throw GradleException(
            "bricks/$brick/parts/$part: a part's name may not contain '${reserved.first()}': stapel-$brick-$part would " +
                "take the name of the brick's own modules, packages or artifacts, or of a kind of artifact with its own rules. Rename the part (reserved: ${RESERVED_PART_WORDS.joinToString()}).",
        )
    }
}

internal fun packageRoot(project: Project): String =
    project.providers.gradleProperty("stapel.packageRoot").orElse("stapel").get()

internal fun mavenGroup(project: Project): String =
    project.providers.gradleProperty("stapel.group").orElse("io.github.usestapel").get()

internal fun versionName(project: Project): String =
    project.providers.gradleProperty("VERSION_NAME").orElse("0.0.0").get()

private fun dotted(s: String) = s.replace('-', '.')

/** Derives [StapelNames] from the module's path relative to the root project. */
fun deriveNames(rootDir: File, projectDir: File, projectName: String, root: String): StapelNames {
    val rel = projectDir.relativeTo(rootDir).invariantSeparatorsPath.split('/')
    fun fail(): Nothing = throw GradleException(
        "Module directory '${rel.joinToString("/")}' is outside the layout of docs/adding-a-module.md",
    )
    return when (rel.first()) {
        "substrate", "capabilities" -> {
            if (rel.size != 2 || !rel[1].startsWith("stapel-")) fail()
            StapelNames(rel[1], "$root.${dotted(rel[1].removePrefix("stapel-"))}", null)
        }
        "bricks" -> {
            if (rel.size < 3) fail()
            val brick = rel[1]
            val b = dotted(brick)
            if (brick.endsWith("-room")) {
                throw GradleException("bricks/$brick: a brick's name may not end in '-room': the Room rules exempt `*-room` artifacts. Rename the brick.")
            }
            when {
                rel.size == 3 && rel[2] == "domain" -> StapelNames("stapel-$brick", "$root.$b", brick)
                rel.size == 3 && rel[2] == "ui" -> StapelNames("stapel-$brick-ui", "$root.$b.ui", brick)
                rel.size == 3 && rel[2] == "demo" -> StapelNames("stapel-$brick-ui-demo", "$root.$b.ui.demo", brick)
                rel.size == 3 && rel[2] == "e2e" -> StapelNames("stapel-$brick-e2e", "$root.$b.e2e", brick)
                rel.size == 3 && rel[2] == "testing" -> StapelNames("stapel-$brick-testing", "$root.$b.testing", brick)
                rel.size == 4 && rel[2] == "adapters" ->
                    StapelNames("stapel-$brick-${rel[3]}", "$root.$b.${dotted(rel[3])}", brick)
                rel.size == 5 && rel[2] == "parts" -> {
                    val part = rel[3]
                    checkPartName(brick, part)
                    val artifact = "stapel-$brick-$part"
                    val pkg = "$root.$b.${dotted(part)}"
                    when (rel[4]) {
                        "domain" -> StapelNames(artifact, pkg, brick, part)
                        "ui" -> StapelNames("$artifact-ui", "$pkg.ui", brick, part)
                        "demo" -> StapelNames("$artifact-ui-demo", "$pkg.ui.demo", brick, part)
                        else -> fail()
                    }
                }
                else -> fail()
            }
        }
        "bom" -> StapelNames("stapel-bom", "$root.bom", null)
        "catalog" -> StapelNames("stapel-catalog", "$root.catalog", null)
        "tools" -> StapelNames(projectName, "$root.tools", null)
        "showcase" -> StapelNames(projectName, "$root.showcase", null)
        else -> fail()
    }
}

internal fun Project.stapelNames(): StapelNames =
    deriveNames(rootDir, projectDir, name, packageRoot(this))
