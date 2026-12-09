// The web app plugin: `plugins { id("io.github.usestapel.web") }` on an app's Kotlin multiplatform modules with a
// wasmJs target. Browser tests fail up front, naming the fix, when CHROME_BIN does not name a Chrome (the
// library conventions' rule); Gradle's "did not discover any tests" never stands in for a missing browser.
// `stapelPwa { }` makes the production build an installable web app (manifest, worker, offline page).
plugins {
    id("stapel.gradle-plugin")
}

stapel {
    description = "Gradle plugin for an app's Kotlin/Wasm web build: a browser-test guard that names a missing Chrome, and the installable web app (manifest, icons, service worker with a versioned precache, offline page, install and update script)."
    pluginImplementationClass.set("stapel.tools.web.gradle.StapelWebPlugin")
}

val kotlinGradlePlugin = configurations.create("stapelKotlinGradlePluginForTest") {
    isCanBeConsumed = false
    isCanBeResolved = true
}

// The PWA generator is shared with build-logic's `stapel.web-app` (it compiles the same directory).
sourceSets.main { kotlin.srcDir("src/pwa/kotlin") }

dependencies {
    compileOnly(libs.kotlin.gradle.plugin)
    kotlinGradlePlugin(libs.kotlin.gradle.plugin)
    testImplementation(gradleTestKit())
}

// TestKit fixtures apply the Kotlin multiplatform plugin from the injected classpath, next to this plugin.
tasks.named<PluginUnderTestMetadata>("pluginUnderTestMetadata") { pluginClasspath.from(kotlinGradlePlugin) }

tasks.withType<Test>().configureEach {
    systemProperty("stapel.testkitHome", providers.systemProperty("user.home").map { "$it/.gradle/stapel-testkit" }.get())
}
