// The iOS usage-description check for apps: `plugins { id("io.github.usestapel.ios-permissions") }` fails
// the build when a stapel-permissions-<kind> artifact on an iOS target's dependency graph needs an
// Info.plist key the app does not declare. The keys come from each kind artifact's POM; the table in
// gradle/ios-usage-keys.properties is bundled only as the fallback for artifacts published before that.
plugins {
    id("stapel.gradle-plugin")
}

stapel {
    description = "Gradle plugin failing an iOS app's build when a Stapel permission-kind artifact's Info.plist usage-description key is missing."
    pluginImplementationClass.set("stapel.tools.iospermissions.gradle.StapelIosPermissionsPlugin")
}

dependencies {
    testImplementation(gradleTestKit())
}

tasks.named<ProcessResources>("processResources") {
    from(rootProject.layout.projectDirectory.file("gradle/ios-usage-keys.properties")) {
        into("stapel/ios-permissions")
    }
}

tasks.withType<Test>().configureEach {
    systemProperty("stapel.testkitHome", providers.systemProperty("user.home").map { "$it/.gradle/stapel-testkit" }.get())
    systemProperty("stapel.repoRoot", rootDir.absolutePath)
}
