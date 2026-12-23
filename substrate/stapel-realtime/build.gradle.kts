// stapel-realtime: the client of the backend realtime substrate (wire envelope v1): one WebSocket per
// stream (Ktor over OkHttp on Android and desktop, NSURLSessionWebSocketTask on iOS), the bearer from the session's
// RequestAuthenticator on the handshake, resume by envelope seq, heartbeat, reconnect with full-jitter
// backoff and the close-code dispositions. Pure substrate: no Compose.
plugins {
    id("stapel.substrate")
    id("stapel.serialization")
}

stapel {
    description = "Realtime client for Stapel: wire envelope v1 over WebSocket, resumable and ephemeral streams, heartbeat, reconnect with backoff, close-code dispositions."
}

@OptIn(org.jetbrains.kotlin.gradle.ExperimentalKotlinGradlePluginApi::class)
kotlin {
    // One OkHttp transport for both JVM-family targets (android and desktop): an `okhttp` group.
    applyDefaultHierarchyTemplate {
        common {
            group("okhttp") {
                withJvm()
                // The AGP multiplatform-library target is not matched by withAndroidTarget().
                withCompilations { it.target.platformType == org.jetbrains.kotlin.gradle.plugin.KotlinPlatformType.androidJvm }
            }
        }
    }
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelResult)
            api(projects.stapelRuntime)
            api(projects.stapelNetwork)
            implementation(projects.stapelDi)
            implementation(libs.ktor.client.core)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelRealtimeTesting)
            implementation(projects.stapelTesting)
        }
        named("okhttpMain") {
            dependencies {
                implementation(libs.ktor.client.okhttp)
            }
        }
        // Per-engine handshake tests: a real in-process server on a loopback socket (jvm + iOS simulator).
        jvmTest {
            kotlin.srcDir("src/engineTest/kotlin")
            dependencies {
                implementation(libs.ktor.server.core)
                implementation(libs.ktor.server.cio)
            }
        }
        iosTest {
            kotlin.srcDir("src/engineTest/kotlin")
            dependencies {
                implementation(libs.ktor.server.core)
                implementation(libs.ktor.server.cio)
            }
        }
    }
}
