package stapel.tools.iospermissions.gradle

import org.gradle.testkit.runner.GradleRunner
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import kotlin.test.assertContains
import kotlin.test.assertFalse

/**
 * TestKit against a local Maven repository holding kind artifacts the way stapel-kmp publishes them (the
 * keys in a POM property): a declared key passes; removing it fails the build with the key named; an
 * either-or key is satisfied by one of its options; an artifact without the property falls back to the
 * bundled table.
 */
class StapelIosPermissionsPluginTest {
    private val dir: File = Files.createTempDirectory("stapel-ios-permissions").toFile()
    private val repo = File(dir, "repo")

    private fun publish(name: String, keys: String?) {
        val d = File(repo, "io/github/usestapel/$name/1.0.0").apply { mkdirs() }
        val props = keys?.let { "<properties><stapel.ios.usageDescriptionKeys>$it</stapel.ios.usageDescriptionKeys></properties>" }.orEmpty()
        File(d, "$name-1.0.0.pom").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <project xmlns="http://maven.apache.org/POM/4.0.0">
              <modelVersion>4.0.0</modelVersion>
              <groupId>io.github.usestapel</groupId><artifactId>$name</artifactId><version>1.0.0</version>
              <packaging>pom</packaging>
              $props
            </project>
            """.trimIndent(),
        )
    }

    private fun plist(vararg keys: String) {
        val entries = keys.joinToString("") { "<key>$it</key><string>Needed for the demo.</string>" }
        File(dir, "iosApp/iosApp").mkdirs()
        File(dir, "iosApp/iosApp/Info.plist").writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <!DOCTYPE plist PUBLIC "-//Apple//DTD PLIST 1.0//EN" "http://www.apple.com/DTDs/PropertyList-1.0.dtd">
            <plist version="1.0">
            <dict>
              <key>CFBundleName</key>
              <string>Shop</string>
              $entries
            </dict>
            </plist>
            """.trimIndent(),
        )
    }

    private fun project(vararg artifacts: String) {
        File(dir, "settings.gradle.kts").writeText(
            "rootProject.name = \"app\"\ndependencyResolutionManagement { repositories { maven { url = uri(\"${repo.toURI()}\") } } }\n",
        )
        File(dir, "build.gradle.kts").writeText(
            """
            plugins { base; id("io.github.usestapel.ios-permissions") }
            configurations.create("iosArm64CompileKlibraries")
            dependencies {
            ${artifacts.joinToString("; ") { "\"iosArm64CompileKlibraries\"(\"io.github.usestapel:$it:1.0.0\")" }}
            }
            """.trimIndent(),
        )
    }

    private fun runner(vararg args: String) = GradleRunner.create()
        .withProjectDir(dir)
        .withTestKitDir(File(System.getProperty("stapel.testkitHome")))
        .withPluginClasspath()
        // A test rewrites an input right after a build: file watching may miss it and call the task up to date.
        .withArguments(*args, "--stacktrace", "--no-watch-fs")

    @Test
    fun `declared keys pass, a removed key fails the build naming it`() {
        publish("stapel-permissions-microphone", "NSMicrophoneUsageDescription")
        publish("stapel-permissions-photos", "NSPhotoLibraryUsageDescription|NSPhotoLibraryAddUsageDescription")
        publish("stapel-permissions-notifications", "")
        project("stapel-permissions-microphone", "stapel-permissions-photos", "stapel-permissions-notifications")
        plist("NSMicrophoneUsageDescription", "NSPhotoLibraryAddUsageDescription")
        runner("check").build()

        plist("NSPhotoLibraryAddUsageDescription")
        val red = runner("check").buildAndFail()
        assertContains(red.output, "stapel-permissions-microphone needs NSMicrophoneUsageDescription")
        assertFalse("stapel-permissions-photos needs" in red.output)
    }

    @Test
    fun `an artifact without the POM property falls back to the bundled table`() {
        publish("stapel-permissions-camera", null)
        project("stapel-permissions-camera")
        plist()
        assertContains(runner("checkIosPermissionKeys").buildAndFail().output, "stapel-permissions-camera needs NSCameraUsageDescription")
    }
}
