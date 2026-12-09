package stapel.conventions

import com.vanniktech.maven.publish.MavenPublishBaseExtension
import org.gradle.api.GradleException
import org.gradle.api.Project
import java.util.Properties

/** The table of usage-description keys per permission-kind artifact (owned by the build). */
internal const val IOS_USAGE_KEYS = "gradle/ios-usage-keys.properties"

/** POM property carrying an artifact's keys; read by the app plugin io.github.usestapel.ios-permissions. */
internal const val IOS_USAGE_KEYS_POM_PROPERTY = "stapel.ios.usageDescriptionKeys"

/** `stapel-permissions-<kind>` modules that declare kinds (the base, the platform layer and the UI do not). */
internal fun isPermissionKindModule(name: String): Boolean =
    name.startsWith("stapel-permissions-") && name !in setOf("stapel-permissions-platform", "stapel-permissions-ui")

/**
 * A permission-kind artifact publishes its iOS usage-description keys in its POM
 * (`<properties><stapel.ios.usageDescriptionKeys>`), so an app's build reads them from the artifact it
 * depends on; `checkIosUsageKeys` fails a kind module missing from [IOS_USAGE_KEYS].
 */
internal fun Project.applyIosUsageKeys() {
    if (!isPermissionKindModule(name)) return
    val table = rootProject.file(IOS_USAGE_KEYS)
    val props = Properties().apply { if (table.isFile) table.reader().use { load(it) } }
    val keys: String? = props.getProperty(name)
    val moduleName = name
    val check = tasks.register("checkIosUsageKeys") {
        group = STAPEL_GATES
        description = "A permission-kind artifact has its iOS usage-description keys in $IOS_USAGE_KEYS."
        inputs.file(table)
        doLast {
            if (keys == null) {
                throw GradleException(
                    "checkIosUsageKeys: $moduleName has no line in $IOS_USAGE_KEYS. Add '$moduleName=<Info.plist key>,…' " +
                        "(empty after '=' when the kind needs none); apps read it from the published POM.",
                )
            }
        }
    }
    tasks.named("stapelCheckFast").configure { dependsOn(check) }
    if (keys != null) {
        extensions.configure(MavenPublishBaseExtension::class.java) {
            pom { properties.put(IOS_USAGE_KEYS_POM_PROPERTY, keys) }
        }
    }
}
