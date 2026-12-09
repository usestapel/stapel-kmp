package stapel.tools.iospermissions.gradle

import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedArtifactResult
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.ListProperty
import org.gradle.api.provider.MapProperty
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.maven.MavenModule
import org.gradle.maven.MavenPomArtifact
import java.io.File
import java.util.Properties
import javax.xml.parsers.DocumentBuilderFactory

/**
 * `stapelIosPermissions { }`.
 *
 * @property infoPlist the app's Info.plist (default `iosApp/iosApp/Info.plist` under the root project,
 *   the scaffold's layout).
 * @property configurations names of the configurations whose graph is the app's iOS graph (default: every
 *   `ios…CompileKlibraries` configuration of the project).
 */
abstract class StapelIosPermissionsExtension {
    /** The app's Info.plist. */
    abstract val infoPlist: RegularFileProperty

    /** Configurations to read (empty = every iOS compile-klibraries configuration). */
    abstract val configurations: ListProperty<String>
}

/**
 * Registers `checkIosPermissionKeys`: every `stapel-permissions-<kind>` artifact on the project's iOS
 * dependency graph needs its usage-description keys in the app's Info.plist (iOS reads a missing key as
 * `Misconfigured` at run time, never a prompt). The keys are each artifact's POM property
 * `stapel.ios.usageDescriptionKeys` (`A,B` = both, `A|B` = at least one). Part of `check`, and a
 * dependency of every iOS link task and of `embedAndSignAppleFrameworkForXcode`, so the Xcode build stops
 * with the missing keys named.
 */
class StapelIosPermissionsPlugin : Plugin<Project> {
    override fun apply(project: Project) {
        val ext = project.extensions.create("stapelIosPermissions", StapelIosPermissionsExtension::class.java)
        ext.infoPlist.convention(project.rootProject.layout.projectDirectory.file("iosApp/iosApp/Info.plist"))
        ext.configurations.convention(emptyList())
        val fallback = Properties().apply {
            StapelIosPermissionsPlugin::class.java.getResourceAsStream("/stapel/ios-permissions/ios-usage-keys.properties")?.use { load(it) }
        }.let { p -> p.stringPropertyNames().associateWith { p.getProperty(it) } }

        val check = project.tasks.register("checkIosPermissionKeys", CheckIosPermissionKeys::class.java) { t ->
            t.group = "verification"
            t.description = "Every stapel-permissions-<kind> artifact on the iOS graph has its usage-description keys in Info.plist."
            t.infoPlist.set(ext.infoPlist)
            t.stamp.set(project.layout.buildDirectory.file("stapel-ios-permissions/ok"))
            t.requirements.set(project.provider { requirements(project, ext, fallback) })
        }
        project.pluginManager.withPlugin("lifecycle-base") { project.tasks.named("check").configure { it.dependsOn(check) } }
        project.tasks.matching { (it.name.startsWith("link") && it.name.contains("Ios")) || it.name == "embedAndSignAppleFrameworkForXcode" }
            .configureEach { it.dependsOn(check) }
    }

    /** `artifact -> keys` for every kind artifact on the iOS graph. */
    private fun requirements(project: Project, ext: StapelIosPermissionsExtension, fallback: Map<String, String>): Map<String, String> {
        val names = ext.configurations.get()
        val configs = project.configurations.filter { c ->
            c.isCanBeResolved && if (names.isEmpty()) IOS_KLIBS.matches(c.name) else c.name in names
        }
        val kinds = linkedMapOf<String, ModuleComponentIdentifier>()
        for (c in configs) {
            c.incoming.resolutionResult.allComponents.forEach { comp ->
                val id = comp.id as? ModuleComponentIdentifier ?: return@forEach
                val base = id.module.replace(PLATFORM_SUFFIX, "")
                if (KIND.matches(base) && base !in kinds) {
                    kinds[base] = id
                }
            }
        }
        if (kinds.isEmpty()) return emptyMap()
        val poms = project.dependencies.createArtifactResolutionQuery()
            .forModule(kinds.values.first().group, kinds.keys.first(), kinds.values.first().version)
            .let { q -> kinds.entries.drop(1).fold(q) { acc, (base, id) -> acc.forModule(id.group, base, id.version) } }
            .withArtifacts(MavenModule::class.java, MavenPomArtifact::class.java)
            .execute()
        val fromPom = poms.resolvedComponents.associate { comp ->
            val id = comp.id as ModuleComponentIdentifier
            val pom = comp.getArtifacts(MavenPomArtifact::class.java).filterIsInstance<ResolvedArtifactResult>().firstOrNull()?.file
            id.module to pom?.let(::pomProperty)
        }
        return kinds.keys.associateWith { base ->
            fromPom[base] ?: fallback[base]
                ?: throw GradleException("checkIosPermissionKeys: $base carries no usage-description metadata and is unknown to this plugin; update io.github.usestapel.ios-permissions.")
        }.toSortedMap()
    }

    internal companion object {
        val IOS_KLIBS = Regex("""ios[A-Za-z0-9]*CompileKlibraries""")
        val PLATFORM_SUFFIX = Regex("""-(iosarm64|iossimulatorarm64|iosx64|jvm|android|metadata)$""")
        val KIND = Regex("""stapel-permissions-(?!platform$|ui$)[a-z0-9-]+""")
        const val POM_PROPERTY = "stapel.ios.usageDescriptionKeys"

        /** The `stapel.ios.usageDescriptionKeys` property of a POM, or null. */
        fun pomProperty(pom: File): String? {
            val m = Regex("""<$POM_PROPERTY>([^<]*)</$POM_PROPERTY>|<$POM_PROPERTY\s*/>""").find(pom.readText()) ?: return null
            return m.groupValues[1].trim()
        }
    }
}

/** `checkIosPermissionKeys`: the Info.plist declares (non-empty) every key the kind artifacts need. */
abstract class CheckIosPermissionKeys : DefaultTask() {
    /** The app's Info.plist. */
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val infoPlist: RegularFileProperty

    /** `artifact -> keys` (`A,B` both, `A|B` either). */
    @get:Input
    abstract val requirements: MapProperty<String, String>

    /** Stamp. */
    @get:OutputFile
    abstract val stamp: RegularFileProperty

    @TaskAction
    fun run() {
        val plist = infoPlist.get().asFile
        val declared = declaredKeys(plist)
        val missing = requirements.get().flatMap { (artifact, spec) ->
            spec.split(',').map { it.trim() }.filter { it.isNotEmpty() }.mapNotNull { group ->
                val options = group.split('|').map { it.trim() }
                if (options.none { it in declared }) "$artifact needs ${options.joinToString(" or ")}" else null
            }
        }
        if (missing.isNotEmpty()) {
            throw GradleException(
                "checkIosPermissionKeys: ${plist.path} lacks usage-description keys (iOS answers Misconfigured, never a prompt):\n" +
                    missing.joinToString("\n") { "  - $it" } +
                    "\nAdd each key with the sentence iOS shows in the prompt (<key>…</key><string>Why the app needs it</string>).",
            )
        }
        stamp.get().asFile.apply { parentFile.mkdirs() }.writeText(requirements.get().keys.joinToString("\n") + "\n")
    }

    internal companion object {
        /** Top-level keys of an XML property list whose value is a non-empty string. */
        fun declaredKeys(plist: File): Set<String> {
            val factory = DocumentBuilderFactory.newInstance().apply {
                setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false)
                isNamespaceAware = false
            }
            val doc = factory.newDocumentBuilder().parse(plist)
            val dict = doc.documentElement.getElementsByTagName("dict").item(0) ?: return emptySet()
            val children = dict.childNodes
            val elements = (0 until children.length).map { children.item(it) }.filter { it.nodeType == org.w3c.dom.Node.ELEMENT_NODE }
            val keys = mutableSetOf<String>()
            elements.forEachIndexed { i, node ->
                if (node.nodeName == "key") {
                    val value = elements.getOrNull(i + 1)
                    if (value != null && value.nodeName == "string" && value.textContent.isNotBlank()) keys += node.textContent.trim()
                }
            }
            return keys
        }
    }
}
