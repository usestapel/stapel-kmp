import groovy.json.JsonSlurper
import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.android.kotlin.multiplatform.library)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.stapel.codegen)
    alias(libs.plugins.stapel.tokens)
    // The Stapel lint (stapelLint, part of check; ratchet in lint-baseline.txt) and the Info.plist
    // usage-description check for the permission kinds on the iOS graph (checkIosPermissionKeys).
    alias(libs.plugins.stapel.lint)
    alias(libs.plugins.stapel.ios.permissions)
    // The web build: wasmJsBrowserTest fails up front, naming the fix, without a Chrome in CHROME_BIN.
    alias(libs.plugins.stapel.web)
}

// The minimum iOS version of the app (Kotlin/Native binaries and iosApp's IPHONEOS_DEPLOYMENT_TARGET).
val IOS_FLOOR = "15.0"

// --- the app's environment: stapel.environments.json -> generated AppEnvironment.kt (-Pstapel.env=<name>) ---
// `posture` is required ("prototype" | "live"): a missing or unknown value fails the build instead of
// defaulting. `testTags` is false unless the environment sets it to true (a stand, a UI-test build).
fun environmentPosture(name: String, env: Map<String, Any?>): String = when (val p = env["posture"]) {
    "live" -> "Live"
    "prototype" -> "Prototype"
    null -> throw GradleException("stapel.environments.json: environment '$name' has no \"posture\" (\"prototype\" or \"live\")")
    else -> throw GradleException("stapel.environments.json: environment '$name' has an unknown posture '$p' (\"prototype\" or \"live\")")
}

fun environmentTestTags(name: String, env: Map<String, Any?>): Boolean = when (val t = env["testTags"]) {
    null -> false
    is Boolean -> t
    else -> throw GradleException("stapel.environments.json: environment '$name' has a non-boolean \"testTags\" '$t'")
}

// The generator's own rules, run before it: a missing posture and an unknown one fail, a missing testTags is off.
val checkEnvironmentGenerator = tasks.register("checkEnvironmentGenerator") {
    doLast {
        fun fails(env: Map<String, Any?>): Boolean = runCatching { environmentPosture("probe", env) }.isFailure
        check(fails(emptyMap())) { "a missing posture must fail the generator" }
        check(fails(mapOf("posture" to "staging"))) { "an unknown posture must fail the generator" }
        check(environmentPosture("probe", mapOf("posture" to "live")) == "Live")
        check(!environmentTestTags("probe", mapOf("posture" to "live"))) { "a missing testTags must be off" }
        check(environmentTestTags("probe", mapOf("testTags" to true)))
        check(runCatching { environmentTestTags("probe", mapOf("testTags" to "yes")) }.isFailure)
    }
}

// The skin (the scaffold's choice): -Pstapel.skin=glass (default: stapel-ui-glass, the floating navigation
// island) | material (stapel-ui-material3, the docked bar); gradle.properties holds the default.
val generateAppEnvironment = tasks.register("generateAppEnvironment") {
    val environmentsFile = rootProject.layout.projectDirectory.file("stapel.environments.json")
    val envName = providers.gradleProperty("stapel.env")
    val skin = providers.gradleProperty("stapel.skin").orElse("glass")
    val out = layout.buildDirectory.dir("generated/appEnvironment")
    inputs.file(environmentsFile)
    inputs.property("env", envName.orElse(""))
    inputs.property("skin", skin)
    outputs.dir(out)
    dependsOn(checkEnvironmentGenerator)
    doLast {
        @Suppress("UNCHECKED_CAST")
        val doc = JsonSlurper().parse(environmentsFile.asFile) as Map<String, Any?>
        val name = envName.orNull ?: doc["default"] as String
        @Suppress("UNCHECKED_CAST")
        val env = (doc["environments"] as Map<String, Map<String, Any?>>)[name] ?: error("stapel.environments.json has no '$name'")
        val urls = when (val b = env["baseUrl"]) {
            is String -> mapOf("android" to b, "ios" to b, "desktop" to b, "web" to b)
            else -> @Suppress("UNCHECKED_CAST") (b as Map<String, String>)
        }
        val posture = environmentPosture(name, env)
        val testTags = environmentTestTags(name, env)
        val skinName = skin.get()
        require(skinName == "glass" || skinName == "material") { "stapel.skin must be glass or material, got '$skinName'" }
        val f = out.get().asFile.resolve("shop/generated/AppEnvironment.kt")
        f.parentFile.mkdirs()
        f.writeText(
            "// Generated from stapel.environments.json (environment '$name'). Do not edit.\npackage shop.generated\n\n" +
                "internal const val APP_ENVIRONMENT: String = \"$name\"\n" +
                "internal val APP_POSTURE: stapel.config.Posture = stapel.config.Posture.$posture\n" +
                "internal const val APP_SKIN: String = \"$skinName\"\n" +
                "internal const val APP_TEST_TAGS: Boolean = $testTags\n" +
                "internal val APP_BASE_URLS: Map<String, String> = mapOf(" +
                urls.entries.sortedBy { it.key }.joinToString(", ") { "\"${it.key}\" to \"${it.value}\"" } + ")\n",
        )
    }
}

// --- the profiles walk against a stand with auth + profiles + cdn: only with -Pstapel.walk.profilesBaseUrl=<url> ---
val profilesWalkBaseUrl = providers.gradleProperty("stapel.walk.profilesBaseUrl")
val generateProfilesWalkConfig = tasks.register("generateProfilesWalkConfig") {
    val url = providers.gradleProperty("stapel.walk.profilesBaseUrl")
    val out = layout.buildDirectory.dir("generated/profilesWalkConfig")
    inputs.property("baseUrl", url.orElse(""))
    outputs.dir(out)
    doLast {
        val f = out.get().asFile.resolve("shop/ProfilesWalkConfig.kt")
        f.parentFile.mkdirs()
        f.writeText("package shop\n\ninternal const val PROFILES_WALK_BASE_URL: String = \"${url.get()}\"\n")
    }
}

// --- the chat walk against the combined stand (samples/shop-mobile/stand/stand.sh: auth + profiles + cdn +
// chat): only with -Pstapel.walk.chatBaseUrl=<url>; screenshots go to build/walk-shots ---
val chatWalkBaseUrl = providers.gradleProperty("stapel.walk.chatBaseUrl")
val generateChatWalkConfig = tasks.register("generateChatWalkConfig") {
    val url = providers.gradleProperty("stapel.walk.chatBaseUrl")
    val shots = layout.buildDirectory.dir("walk-shots").get().asFile.absolutePath
    val out = layout.buildDirectory.dir("generated/chatWalkConfig")
    inputs.property("baseUrl", url.orElse(""))
    inputs.property("shots", shots)
    outputs.dir(out)
    doLast {
        val f = out.get().asFile.resolve("shop/ChatWalkConfig.kt")
        f.parentFile.mkdirs()
        f.writeText(
            "package shop\n\ninternal const val CHAT_WALK_BASE_URL: String = \"${url.get()}\"\n" +
                "internal const val WALK_SHOTS_DIR: String = \"$shots\"\n",
        )
    }
}

// --- the sign-in walk against a real backend: only with -Pstapel.walk.baseUrl=<url> ---
val walkBaseUrl = providers.gradleProperty("stapel.walk.baseUrl")
val generateWalkConfig = tasks.register("generateWalkConfig") {
    val walkBaseUrl = providers.gradleProperty("stapel.walk.baseUrl")
    val out = layout.buildDirectory.dir("generated/walkConfig")
    inputs.property("baseUrl", walkBaseUrl.orElse(""))
    outputs.dir(out)
    doLast {
        val f = out.get().asFile.resolve("shop/WalkConfig.kt")
        f.parentFile.mkdirs()
        f.writeText("package shop\n\ninternal const val WALK_BASE_URL: String = \"${walkBaseUrl.get()}\"\n")
    }
}

kotlin {
    jvm()
    android {
        namespace = "shop.shared"
        compileSdk = libs.versions.android.compileSdk.get().toInt()
        minSdk = libs.versions.android.minSdk.get().toInt()
        compilerOptions { jvmTarget = JvmTarget.JVM_17 }
        androidResources { enable = true }
    }
    listOf(iosArm64(), iosSimulatorArm64()).forEach { target ->
        target.binaries.framework {
            baseName = "Shared"
            isStatic = true
            // The Firebase push bridge protocol keeps its plain name in the header (the Swift half conforms to it).
            export(libs.stapel.push.firebase)
        }
        // The iOS floor (15.0): Kotlin/Native's minimum OS for every binary of this target, equal to the
        // Xcode project's IPHONEOS_DEPLOYMENT_TARGET. Kotlin has no DSL for it; the documented route is
        // the konan property override.
        target.binaries.configureEach {
            freeCompilerArgs += "-Xoverride-konan-properties=osVersionMin.ios_arm64=$IOS_FLOOR;osVersionMin.ios_simulator_arm64=$IOS_FLOOR"
        }
    }
    jvm { compilerOptions { jvmTarget = JvmTarget.JVM_17 } }
    // The web build (Kotlin/Wasm in the browser; webApp is its page). Push is a device feature here:
    // stapel-push has no browser target yet, so its wiring lives in src/deviceMain (compiled into the
    // Android, iOS and desktop source sets) and the web build has none.
    @OptIn(org.jetbrains.kotlin.gradle.ExperimentalWasmDsl::class)
    // Its tests run in headless Chrome (CHROME_BIN); an executable binary bundles Skiko for Compose UI tests.
    wasmJs {
        browser { testTask { useKarma { useChromeHeadless() } } }
        binaries.executable()
    }

    sourceSets {
        commonMain {
            kotlin.srcDir(generateAppEnvironment)
            dependencies {
                api(project.dependencies.platform(libs.stapel.bom))
                api(libs.stapel.app)
                implementation(libs.stapel.analytics)
                implementation(libs.stapel.auth.ui)
                implementation(libs.stapel.profiles.ui)
                implementation(libs.stapel.cdn)
                implementation(libs.stapel.image.compose)
                implementation(libs.stapel.ui.material3)
                implementation(libs.stapel.ui.glass)
                implementation(libs.stapel.chat.ui)
                implementation(libs.stapel.audio.platform)
                implementation(libs.stapel.pwa)
                implementation(libs.stapel.image.codec)
                implementation(libs.stapel.permissions.platform)
                // The kinds the app asks for; on iOS each links only its own framework.
                implementation(libs.stapel.permissions.notifications)
                implementation(libs.stapel.permissions.microphone)
                implementation(libs.stapel.permissions.ui)
                implementation(libs.stapel.wire)
                implementation(libs.koin.core)
            }
        }
        // Push: the device builds only (see wasmJs above).
        matching { it.name in setOf("androidMain", "iosMain", "jvmMain") }.configureEach {
            run {
                kotlin.srcDir("src/deviceMain/kotlin")
                dependencies {
                    implementation(libs.stapel.push)
                    implementation(libs.stapel.push.firebase)
                    implementation(libs.stapel.notifications.push)
                }
            }
        }
        iosMain.dependencies {
            api(libs.stapel.push.firebase)
        }
        androidMain.dependencies {
            // The platform picture picker (ShopImagePicker.android.kt): the system Photo Picker contract.
            implementation(libs.androidx.activity.compose)
        }
        commonTest {
            if (walkBaseUrl.isPresent) {
                kotlin.srcDir("src/walkTest/kotlin")
                kotlin.srcDir(generateWalkConfig)
            }
            if (chatWalkBaseUrl.isPresent) {
                kotlin.srcDir("src/chatWalkTest/kotlin")
                kotlin.srcDir(generateChatWalkConfig)
            }
            if (profilesWalkBaseUrl.isPresent) {
                kotlin.srcDir("src/profilesWalkTest/kotlin")
                kotlin.srcDir(generateProfilesWalkConfig)
            }
            dependencies {
                implementation(libs.kotlin.test)
                implementation(libs.kotlinx.coroutines.test)
                implementation(libs.stapel.auth.testing)
                implementation(libs.stapel.profiles.testing)
                implementation(libs.compose.ui.test)
            }
        }
        jvmTest.dependencies {
            implementation(compose.desktop.currentOs)
            implementation(libs.kotlinx.coroutines.swing)
        }
    }
}

stapelTokens {
    theme.set(rootProject.layout.projectDirectory.file("stapel.theme.json"))
    packageName.set("shop.theme")
    objectName.set("AppTokens")
}

stapelCodegen {
    module("orders") {
        contractDir.set(rootProject.layout.projectDirectory.dir("contracts/orders"))
        packageName.set("shop.orders.api")
    }
}

// -Pstapel.ios.simulator=<udid>: the simulator the iOS tests run on (the oldest-runtime CI job picks one).
providers.gradleProperty("stapel.ios.simulator").orNull?.let { udid ->
    tasks.withType<org.jetbrains.kotlin.gradle.targets.native.tasks.KotlinNativeSimulatorTest>().configureEach { device.set(udid) }
}

tasks.withType<Test>().configureEach {
    testLogging { events("passed", "failed", "skipped"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}

// Analytics vendor provider (README "Analytics and Firebase"): off by default (the log sink alone);
// -Pshop.firebase=true adds Google Analytics for Firebase on Android.
val shopFirebase = providers.gradleProperty("shop.firebase").orNull == "true"
kotlin.sourceSets.named("androidMain") {
    kotlin.srcDir(if (shopFirebase) "src/androidFirebase/kotlin" else "src/androidNoVendor/kotlin")
    if (shopFirebase) dependencies { implementation(libs.stapel.analytics.firebase) }
}
