plugins {
    id("stapel.substrate")
    id("stapel.serialization")
}

stapel {
    description = "Ktor-based ApiTransport for Stapel clients: one recover-once pipeline, bearer auth, no cookies."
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
            api(projects.stapelConfig)
            api(projects.stapelWire)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.io.core)
            api(libs.ktor.client.core)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
        }
        named("okhttpMain") {
            dependencies {
                implementation(libs.ktor.client.okhttp)
            }
        }
        iosMain.dependencies {
            implementation(libs.ktor.client.darwin)
        }
        wasmJsMain.dependencies {
            implementation(libs.ktor.client.js)
            implementation(libs.kotlinx.browser)
        }
        // Per-engine wire tests: a real in-process server on a loopback socket (jvm + iOS simulator).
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

// No target compiles `okhttpMain` on its own, so Dokka gets no classpath for it and reads every OkHttp, Ktor and
// kotlin type in it as unresolved. The desktop target compiles the same files: its classpath is the right one.
dokka {
    dokkaSourceSets.matching { it.name == "okhttpMain" }.configureEach {
        classpath.from(configurations.named("jvmCompileClasspath"))
    }
}

// Known401CodesTest reads the error codes of the pinned contracts: a re-pin reruns it.
tasks.named<Test>("jvmTest") {
    inputs.files(rootProject.fileTree("contracts") { include("*/errors.json") }).withPathSensitivity(PathSensitivity.RELATIVE)
}
