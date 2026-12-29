package stapel.conventions

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.ProjectDependency
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.jetbrains.kotlin.gradle.dsl.KotlinMultiplatformExtension
import org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType
import java.util.Properties

/** One row of the layer table (docs/gates.md). */
data class LayerRule(val from: StapelFamily, val mayDependOn: Set<StapelFamily>)

private val FEATURE_FAMILIES: Set<StapelFamily> = StapelFamily.entries.filter { it.role == FamilyRole.FEATURE }.toSet()
private val CONSUMER_FAMILIES: Set<StapelFamily> = StapelFamily.entries.filter { it.role == FamilyRole.CONSUMER }.toSet()

/**
 * Families each family may depend on through main (non-test) project edges; same-brick/rank refinements
 * below. Feature families follow the layer table and never reach a consumer; a consumer family (an end
 * product: showcase, demo, e2e) may depend on every feature family of any brick and on other consumers.
 */
val LAYERS: List<LayerRule> = listOf(
    LayerRule(StapelFamily.SUBSTRATE, setOf(StapelFamily.SUBSTRATE)),
    LayerRule(StapelFamily.SUBSTRATE_UI, setOf(StapelFamily.SUBSTRATE, StapelFamily.SUBSTRATE_UI)),
    LayerRule(StapelFamily.CAPABILITY, setOf(StapelFamily.SUBSTRATE)),
    LayerRule(StapelFamily.CAPABILITY_UI, setOf(StapelFamily.SUBSTRATE, StapelFamily.SUBSTRATE_UI, StapelFamily.CAPABILITY)),
    LayerRule(StapelFamily.BRICK_DOMAIN, setOf(StapelFamily.SUBSTRATE)),
    LayerRule(StapelFamily.BRICK_UI, setOf(StapelFamily.SUBSTRATE, StapelFamily.SUBSTRATE_UI, StapelFamily.BRICK_DOMAIN)),
    LayerRule(StapelFamily.BRICK_ADAPTER, setOf(StapelFamily.SUBSTRATE, StapelFamily.BRICK_DOMAIN)),
    LayerRule(
        StapelFamily.BRICK_TESTING,
        setOf(StapelFamily.SUBSTRATE, StapelFamily.SUBSTRATE_UI, StapelFamily.BRICK_DOMAIN, StapelFamily.BRICK_UI),
    ),
    LayerRule(StapelFamily.TOOL, setOf(StapelFamily.TOOL)),
    LayerRule(StapelFamily.GRADLE_PLUGIN, setOf(StapelFamily.TOOL)),
    LayerRule(StapelFamily.LINT_RULES, emptySet()),
    LayerRule(StapelFamily.BOM, FEATURE_FAMILIES),
    LayerRule(StapelFamily.CATALOG, FEATURE_FAMILIES),
) + CONSUMER_FAMILIES.map { LayerRule(it, FEATURE_FAMILIES + CONSUMER_FAMILIES) }

/** One end of a project edge: module name, family, brick key and part key ("" when none). */
data class EdgeEnd(val name: String, val family: StapelFamily, val brick: String = "", val part: String = "")

/** Families of its own brick's main modules a part module may depend on, by the part module's family. */
private val PART_MAY_USE_OF_MAIN: Map<StapelFamily, Set<StapelFamily>> = mapOf(
    StapelFamily.BRICK_DOMAIN to setOf(StapelFamily.BRICK_DOMAIN),
    StapelFamily.BRICK_UI to setOf(StapelFamily.BRICK_DOMAIN, StapelFamily.BRICK_UI),
)

/**
 * Why the declared edge [from] -> [to] is forbidden, null when it is allowed: the layer table, the role
 * rule, the same-brick rule with a brick's parts, and a capability UI's own-capability rule. Substrate
 * ranks are checked by the task (they need the ranks file).
 */
fun projectEdgeError(from: EdgeEnd, to: EdgeEnd, conf: String): String? {
    val (me, family, brick, part) = from
    val (target, tFamily, tBrick, tPart) = to
    val feature = family.role == FamilyRole.FEATURE
    if (feature && tFamily.role == FamilyRole.CONSUMER) {
        return "$me ($family, feature) -> $target ($tFamily, consumer) via $conf: a feature module never " +
            "depends on a consumer module (showcase, demo, e2e, samples are end products). " +
            "Fix: move the shared code into a feature module both can use."
    }
    if (feature && brick.isNotEmpty() && tBrick == brick) {
        if (tPart.isNotEmpty() && part.isEmpty()) {
            return "$me -> $target via $conf: a brick's main modules never depend on its part '$tPart' (an app without the " +
                "part would carry it). Fix: move the shared code into the main module, or the code that needs the part into the part."
        }
        if (tPart.isNotEmpty() && part != tPart) {
            return "$me -> $target via $conf: the part '$part' never depends on another part ('$tPart') of its brick. " +
                "Fix: put the shared code into the brick's main domain or UI."
        }
        if (part.isNotEmpty() && tPart.isEmpty() && tFamily in PART_MAY_USE_OF_MAIN[family].orEmpty()) return null
    }
    if (feature && part.isNotEmpty() && tBrick.isNotEmpty() && tBrick != brick) {
        return "$me -> $target via $conf: a brick never depends on another brick, and neither does its part '$part' (D6). " +
            "Fix: put the shared interface in the substrate; the app wires both bricks."
    }
    val allowed = LAYERS.first { it.from == family }.mayDependOn
    if (tFamily !in allowed) {
        return "$me ($family) -> $target ($tFamily) via $conf: forbidden by the layer table " +
            "($family may depend on ${allowed.joinToString()}). " +
            "Fix: declare the interface in the substrate and wire the two in the app."
    }
    val sameBrickNeeded = feature && tFamily in setOf(StapelFamily.BRICK_DOMAIN, StapelFamily.BRICK_UI, StapelFamily.BRICK_ADAPTER)
    if (sameBrickNeeded && tBrick != brick) {
        return "$me -> $target via $conf: a brick never depends on another brick (D6). " +
            "Fix: put the shared interface in the substrate; the app wires both bricks."
    }
    if (family == StapelFamily.CAPABILITY_UI && tFamily == StapelFamily.CAPABILITY && "$target-ui" != me) {
        return "$me -> $target via $conf: a capability UI depends only on its own capability."
    }
    return null
}

/** Coordinates forbidden on a family's main classpaths, transitively. */
data class ForbiddenCoordinate(
    val families: Set<StapelFamily>,
    val groupRegex: Regex,
    val nameRegex: Regex,
    val why: String,
    val compileOnly: Boolean = false,
    val unless: (artifactId: String) -> Boolean = { false },
)

private val ANY = Regex(".*")

/** The provider artifacts that may link a vendor analytics/push SDK (ARCH-PUSH-ANALYTICS §1, gate G-X2). */
internal val VENDOR_PROVIDER = Regex("""stapel-(analytics|push)-(firebase|appmetrica)""")

internal fun forbiddenCoordinates(materialAllowed: Set<String>): List<ForbiddenCoordinate> = listOf(
    ForbiddenCoordinate(
        PURE_FAMILIES,
        Regex("""(org\.jetbrains\.compose(\.(runtime|ui|foundation|animation|material.*|components|desktop))?|androidx\.compose\..*)"""),
        ANY,
        "D6: domain and pure substrate libraries have no Compose",
    ),
    ForbiddenCoordinate(PURE_FAMILIES, Regex("""io\.insert-koin"""), Regex("""koin-(compose|android).*"""), "D6/R6: koin-compose only in UI artifacts"),
    ForbiddenCoordinate(
        PURE_FAMILIES,
        Regex("""(org\.jetbrains\.)?androidx\.navigation3?"""),
        ANY,
        "D6: no navigation in domain/pure libraries",
    ),
    ForbiddenCoordinate(
        StapelFamily.entries.toSet() - StapelFamily.SHOWCASE,
        Regex("""androidx\.(room3?|sqlite)"""),
        ANY,
        "D6/D9: Room/SQLite only in `*-room` artifacts",
        unless = { it.endsWith("-room") },
    ),
    ForbiddenCoordinate(
        setOf(StapelFamily.BRICK_UI, StapelFamily.CAPABILITY_UI, StapelFamily.SUBSTRATE_UI, StapelFamily.BRICK_TESTING),
        Regex("""(org\.jetbrains\.compose\.material3?|androidx\.compose\.material3?|com\.google\.android\.material)"""),
        ANY,
        "R9: Material lives only in the default skin (gradle/material-allowed.txt)",
        unless = { it in materialAllowed },
    ),
    ForbiddenCoordinate(
        FEATURE_FAMILIES,
        Regex("""com\.google\.firebase|io\.appmetrica(\..*)?"""),
        ANY,
        "G-X2: vendor analytics/push SDKs only in their provider artifacts (stapel-{analytics,push}-{firebase,appmetrica})",
        unless = { VENDOR_PROVIDER.matches(it) },
    ),
    ForbiddenCoordinate(
        FEATURE_FAMILIES,
        Regex("""com\.google\.android\.gms"""),
        Regex("""play-services-(measurement|ads).*"""),
        "G-X2: vendor analytics/push SDKs only in their provider artifacts (stapel-{analytics,push}-{firebase,appmetrica})",
        unless = { VENDOR_PROVIDER.matches(it) },
    ),
    ForbiddenCoordinate(
        setOf(StapelFamily.BRICK_UI, StapelFamily.CAPABILITY_UI),
        Regex("""io\.coil-kt.*"""),
        ANY,
        "UI-TOKENS §2: brick UI never sees Coil types (use stapel-image-compose)",
        compileOnly = true,
    ),
)

private val PRERELEASE =
    Regex("""(?i)[-.+](snapshot|dev|eap|alpha|beta|rc|cr|m|milestone|preview|pre)[-.]?\d*([-.+]|$)""")

/**
 * One line of `gradle/prerelease-allowlist.txt`: `group:name:version` (allowed anywhere, for
 * development), or `group:name:version via <group:name> in <module>` — a pre-release that a STABLE
 * vendor artifact brings transitively, allowed only in that one module and only when every artifact
 * that depends on it is that parent (declared directly, in another module, or reached through another
 * parent it still fails). A dependent that is itself a scoped entry for the same parent and module
 * (one pre-release of the vendor's depending on another) counts as that parent.
 */
data class PreReleaseAllowance(val coordinate: String, val via: String?, val module: String?)

/** Parses the allow-list (comments after `#`, blank lines ignored); a malformed scoped line is an error. */
fun parsePreReleaseAllowList(lines: List<String>): List<PreReleaseAllowance> = lines
    .map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }
    .map { line ->
        val t = line.split(Regex("\\s+"))
        when {
            t.size == 1 -> PreReleaseAllowance(t[0], null, null)
            t.size == 5 && t[1] == "via" && t[3] == "in" && t[2].count { it == ':' } == 1 ->
                PreReleaseAllowance(t[0], t[2], t[4])
            else -> throw GradleException(
                "gradle/prerelease-allowlist.txt: '$line' is neither 'group:name:version' nor " +
                    "'group:name:version via <group:name> in <module>'",
            )
        }
    }

/**
 * Whether pre-release [coordinate], resolved in [module] with direct dependents [parents]
 * (`group:name:version`, or `project` for a declared edge), is allowed by [entries].
 */
fun preReleaseAllowed(entries: List<PreReleaseAllowance>, module: String, coordinate: String, parents: Set<String>): Boolean =
    entries.any { e ->
        e.coordinate == coordinate && when (e.via) {
            null -> true
            else -> e.module == module && parents.isNotEmpty() && parents.all { p ->
                (p.substringBeforeLast(':') == e.via && !isPreRelease(p.substringAfterLast(':'))) ||
                    // a sibling the same stable parent brings, itself allowed for this module and parent
                    entries.any { o -> o.coordinate == p && o.via == e.via && o.module == module }
            }
        }
    }

/** True for a version string that is not a final release. */
fun isPreRelease(version: String): Boolean = PRERELEASE.containsMatchIn(version)

/**
 * `checkDependencyDirection` (D6). Two independent sensors:
 * 1. declared project edges of main configurations against the layer table, brick and rank rules;
 * 2. resolved external coordinates of every main compilation (all targets) against the forbidden table.
 */
abstract class CheckDependencyDirection : DefaultTask() {
    /** This module. */
    @get:Input abstract val self: Property<String>

    /** Family name of this module. */
    @get:Input abstract val selfFamily: Property<String>

    /** Brick key ("" when none). */
    @get:Input abstract val selfBrick: Property<String>

    /** Part key ("" for a main module and outside bricks). */
    @get:Input abstract val selfPart: Property<String>

    /** Project edges: "configuration|target|targetFamily|targetBrick|targetPart". */
    @get:Input abstract val edges: ListProperty<String>

    /** Resolved roots of main classpaths, by configuration name (compile ones end with "#compile"). */
    @get:Input abstract val resolved: MapProperty<String, ResolvedComponentResult>

    /** gradle/substrate-ranks.properties and gradle/material-allowed.txt and the pre-release allow-list. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val dataFiles: ConfigurableFileCollection

    /** Stamp. */
    @get:OutputFile abstract val stamp: RegularFileProperty

    @TaskAction
    fun run() {
        val files = dataFiles.files.associateBy { it.name }
        val ranks = Properties().apply { files["substrate-ranks.properties"]?.reader()?.use { load(it) } }
        val materialAllowed = files["material-allowed.txt"]?.readLines().orEmpty()
            .map { it.substringBefore('#').trim() }.filter { it.isNotEmpty() }.toSet()
        val preAllowed = parsePreReleaseAllowList(files["prerelease-allowlist.txt"]?.readLines().orEmpty())

        val me = self.get()
        val family = StapelFamily.valueOf(selfFamily.get())
        val from = EdgeEnd(me, family, selfBrick.get(), selfPart.get())
        val errors = mutableListOf<String>()

        // Sensor 1: project edges.
        for (edge in edges.get().distinct()) {
            val (conf, target, tFamilyName, tBrick, tPart) = edge.split("|")
            if (tFamilyName.isEmpty()) {
                errors += "$me -> $target ($conf): target is not a stapel module (no family plugin)."
                continue
            }
            val tFamily = StapelFamily.valueOf(tFamilyName)
            val problem = projectEdgeError(from, EdgeEnd(target, tFamily, tBrick, tPart), conf)
            if (problem != null) {
                errors += problem
                continue
            }
            val sameKind = (family == StapelFamily.SUBSTRATE && tFamily == StapelFamily.SUBSTRATE) ||
                (family == StapelFamily.SUBSTRATE_UI && tFamily == StapelFamily.SUBSTRATE_UI)
            if (sameKind) {
                val mine = ranks.getProperty(me)?.toIntOrNull()
                val theirs = ranks.getProperty(target)?.toIntOrNull()
                when {
                    mine == null -> errors += "$me has no rank in gradle/substrate-ranks.properties (ask the build owner)."
                    theirs == null -> errors += "$target has no rank in gradle/substrate-ranks.properties (ask the build owner)."
                    theirs >= mine -> errors += "$me (rank $mine) -> $target (rank $theirs) via $conf: substrate edges " +
                        "go strictly downward (gradle/substrate-ranks.properties)."
                }
            }
        }

        // Sensor 2: resolved external coordinates.
        val rules = forbiddenCoordinates(materialAllowed).filter { family in it.families && !it.unless(me) }
        val seen = mutableSetOf<String>()
        for ((confKey, root) in resolved.get()) {
            val compile = confKey.endsWith("#compile")
            val conf = confKey.substringBefore('#')
            walk(root) { component, via ->
                val id = component.id as? ModuleComponentIdentifier ?: return@walk
                for (r in rules) {
                    if (r.compileOnly && !compile) continue
                    if (r.groupRegex.matches(id.group) && r.nameRegex.matches(id.module)) {
                        val key = "${r.why}|${id.group}:${id.module}"
                        if (seen.add(key)) {
                            errors += "$me: ${id.group}:${id.module}:${id.version} on $conf (via $via) — ${r.why}."
                        }
                    }
                }
                val parents = component.dependents.mapNotNull { d ->
                    (d.from.id as? ModuleComponentIdentifier)?.let { "${it.group}:${it.module}:${it.version}" } ?: "project"
                }.toSet()
                if (family.published && isPreRelease(id.version) &&
                    !preReleaseAllowed(preAllowed, me, "${id.group}:${id.module}:${id.version}", parents)
                ) {
                    val key = "pre|${id.group}:${id.module}:${id.version}"
                    if (seen.add(key)) {
                        errors += "$me: pre-release ${id.group}:${id.module}:${id.version} on $conf (via $via; " +
                            "dependents ${parents.sorted().joinToString()}) — R1: only coordinates on " +
                            "gradle/prerelease-allowlist.txt, and never in a published POM."
                    }
                }
            }
        }

        if (errors.isNotEmpty()) {
            throw GradleException("checkDependencyDirection failed:\n" + errors.joinToString("\n") { "  - $it" })
        }
        stamp.get().asFile.apply { parentFile.mkdirs() }.writeText("ok\n")
    }

    private fun walk(root: ResolvedComponentResult, visit: (ResolvedComponentResult, String) -> Unit) {
        val seen = HashSet<Any>()
        val queue = ArrayDeque<Pair<ResolvedComponentResult, String>>()
        queue.add(root to "direct")
        while (queue.isNotEmpty()) {
            val (c, via) = queue.removeFirst()
            if (!seen.add(c.id)) continue
            if (c != root) visit(c, via)
            val label = if (c == root) "direct" else c.id.displayName
            c.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach {
                queue.add(it.selected to (if (c == root) "direct" else label))
            }
        }
    }
}

private val EDGE_CONFIG = Regex("""(.*)(Api|Implementation|CompileOnly|RuntimeOnly|api|implementation|compileOnly|runtimeOnly)""")

/** Registers `checkDependencyDirection` (stapel.depcheck). */
internal fun Project.applyStapelDepcheck(ext: StapelExtension) {
    val root = rootProject
    val task = tasks.register("checkDependencyDirection", CheckDependencyDirection::class.java) {
        group = STAPEL_GATES
        description = "D6 dependency direction: declared project edges + resolved external coordinates."
        self.set(this@applyStapelDepcheck.name)
        selfFamily.set(ext.family.map { it.name })
        selfBrick.set(ext.brick.orElse(""))
        selfPart.set(stapelNames().part ?: "")
        dataFiles.from(
            root.file("gradle/substrate-ranks.properties"),
            root.file("gradle/material-allowed.txt"),
            root.file("gradle/prerelease-allowlist.txt"),
        )
        edges.set(
            provider {
                configurations.filter { c ->
                    EDGE_CONFIG.matches(c.name) && !c.name.contains("test", ignoreCase = true) &&
                        !c.name.startsWith("ksp")
                }.flatMap { c ->
                    c.dependencies.withType(ProjectDependency::class.java).map { d ->
                        val target = root.project(d.path)
                        fun property(name: String): String = target.extensions.extraProperties.let {
                            if (it.has(name)) it.get(name).toString() else ""
                        }
                        "${c.name}|${target.name}|${property(FAMILY_PROPERTY)}|${property(BRICK_PROPERTY)}|${property(PART_PROPERTY)}"
                    }
                }.sorted()
            },
        )
        stamp.set(layout.buildDirectory.file("stapel-gates/checkDependencyDirection"))
    }
    pluginManager.withPlugin("org.jetbrains.kotlin.multiplatform") {
        val kmp = extensions.getByType(KotlinMultiplatformExtension::class.java)
        kmp.targets.configureEach {
            if (platformType == KotlinPlatformType.common) return@configureEach
            compilations.matching { it.name == "main" }.configureEach {
                val compileName = compileDependencyConfigurationName
                val runtimeName = runtimeDependencyConfigurationName
                task.configure {
                    resolved.put(
                        "$compileName#compile",
                        configurations.named(compileName).flatMap { it.incoming.resolutionResult.rootComponent },
                    )
                    if (runtimeName != null) {
                        resolved.put(
                            "$runtimeName#runtime",
                            configurations.named(runtimeName).flatMap { it.incoming.resolutionResult.rootComponent },
                        )
                    }
                }
            }
        }
    }
    pluginManager.withPlugin("org.jetbrains.kotlin.jvm") {
        task.configure {
            resolved.put("compileClasspath#compile", configurations.named("compileClasspath").flatMap { it.incoming.resolutionResult.rootComponent })
            resolved.put("runtimeClasspath#runtime", configurations.named("runtimeClasspath").flatMap { it.incoming.resolutionResult.rootComponent })
        }
    }
    pluginManager.withPlugin("lifecycle-base") {
        tasks.named("check").configure { dependsOn(task) }
    }
    tasks.named("stapelCheckFast").configure { dependsOn(task) }
}

/**
 * `checkReleaseCoordinates` (R1): the generated POM and Gradle module metadata of a published module carry
 * no pre-release coordinate — the allow-list does not apply here. Part of the release path.
 */
abstract class CheckReleaseCoordinates : DefaultTask() {
    /** Generated POM and .module files. */
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val metadata: ConfigurableFileCollection

    /** Project path. */
    @get:Input abstract val projectPath: Property<String>

    /** Stamp. */
    @get:OutputFile abstract val stamp: RegularFileProperty

    @TaskAction
    fun run() {
        val versionRe = Regex(""""(?:requires|strictly|prefers)"\s*:\s*"([^"]+)"|<version>([^<]+)</version>""")
        val bad = metadata.files.filter { it.isFile }.flatMap { f ->
            versionRe.findAll(f.readText()).map { m -> m.groupValues[1].ifEmpty { m.groupValues[2] } }
                .filter { isPreRelease(it) }.map { "${f.name}: $it" }.toList()
        }
        if (bad.isNotEmpty()) {
            throw GradleException(
                "checkReleaseCoordinates (${projectPath.get()}): a published POM/module may not carry a " +
                    "pre-release coordinate (R1):\n" + bad.distinct().joinToString("\n") { "  $it" },
            )
        }
        stamp.get().asFile.apply { parentFile.mkdirs() }.writeText("ok\n")
    }
}

internal fun Project.registerCheckReleaseCoordinates() {
    val task = tasks.register("checkReleaseCoordinates", CheckReleaseCoordinates::class.java) {
        group = "stapel release"
        description = "No pre-release coordinate in a published POM or module file (R1)."
        projectPath.set(path)
        metadata.from(tasks.matching { it.name.startsWith("generatePomFileFor") || it.name.startsWith("generateMetadataFileFor") })
        stamp.set(layout.buildDirectory.file("stapel-gates/checkReleaseCoordinates"))
    }
    tasks.matching { it.name.endsWith("ToMavenCentralRepository") }.configureEach { dependsOn(task) }
}
