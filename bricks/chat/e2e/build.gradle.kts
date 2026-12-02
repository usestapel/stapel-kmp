// stapel-chat-e2e: the chat domain and the realtime transport against a REAL backend (auth + chat scaffolded
// locally, served by daphne), on the JVM (Ktor OkHttp) and on the iOS simulator (Ktor Darwin). Never published.
// Stand: bricks/chat/e2e/stand/stand.sh up. Run:
//   ./gradlew :stapel-chat-e2e:jvmTest :stapel-chat-e2e:iosSimulatorArm64Test \
//       -Pstapel.e2e.baseUrl=http://127.0.0.1:18781/ -Pstapel.e2e.shortBaseUrl=http://127.0.0.1:18782/
// Without -Pstapel.e2e.baseUrl the test tasks are skipped, so `check` stays hermetic.
//
// Kotlin multiplatform rather than `stapel.brick-e2e`: that family is JVM-only, and the Darwin engine's
// WebSocket behaviour is half of what this suite proves. The base URLs reach both targets as a generated
// constant (the simulator test runner passes no JVM system properties).
plugins {
    id("org.jetbrains.kotlin.multiplatform")
}

val baseUrl = providers.gradleProperty("stapel.e2e.baseUrl")
val shortBaseUrl = providers.gradleProperty("stapel.e2e.shortBaseUrl")

val generateE2eConfig = tasks.register("generateE2eConfig") {
    val main = baseUrl.orElse("")
    val short = shortBaseUrl.orElse("")
    val out = layout.buildDirectory.dir("generated/e2eConfig")
    inputs.property("baseUrl", main)
    inputs.property("shortBaseUrl", short)
    outputs.dir(out)
    doLast {
        val f = out.get().asFile.resolve("stapel/chat/e2e/E2eConfig.kt")
        f.parentFile.mkdirs()
        f.writeText(
            "package stapel.chat.e2e\n\n" +
                "internal const val E2E_BASE_URL: String = \"${main.get()}\"\n" +
                "internal const val E2E_SHORT_BASE_URL: String = \"${short.get()}\"\n",
        )
    }
}

kotlin {
    jvm {
        compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.fromTarget(libs.versions.jvm.target.get())) }
    }
    iosSimulatorArm64 {
        // The repository's iOS floor (docs/gates.md), pinned on every binary like the convention plugins do.
        binaries.configureEach {
            freeCompilerArgs += "-Xoverride-konan-properties=osVersionMin.ios_arm64=15.0;osVersionMin.ios_simulator_arm64=15.0"
        }
    }
    compilerOptions {
        allWarningsAsErrors.set(true)
        optIn.add("kotlin.uuid.ExperimentalUuidApi")
    }
    sourceSets {
        commonTest {
            kotlin.srcDir(generateE2eConfig)
            dependencies {
                implementation(projects.stapelChat)
                implementation(projects.stapelRealtime)
                implementation(projects.stapelAuth)
                implementation(projects.stapelNetwork)
                implementation(projects.stapelSession)
                implementation(projects.stapelCache)
                implementation(projects.stapelCacheSession)
                implementation(projects.stapelConfig)
                implementation(projects.stapelRuntime)
                implementation(projects.stapelMvi)
                implementation(projects.stapelWire)
                implementation(projects.stapelResult)
                implementation(libs.kotlinx.coroutines.core)
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.kotlin.test)
            }
        }
    }
}

tasks.withType<org.gradle.api.tasks.testing.AbstractTestTask>().configureEach {
    val stand = providers.gradleProperty("stapel.e2e.baseUrl")
    onlyIf("needs -Pstapel.e2e.baseUrl") { stand.isPresent }
    testLogging {
        events("passed", "failed", "skipped")
        showStandardStreams = true
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
}
tasks.withType<Test>().configureEach { maxParallelForks = 1 }
