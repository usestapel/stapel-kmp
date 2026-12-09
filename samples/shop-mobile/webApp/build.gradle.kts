// The web app: Kotlin/Wasm + Compose in the page of templates/web-app (browser check + loader).
//   ./gradlew :webApp:wasmJsBrowserDevelopmentRun     a dev server with the development build
//   ./gradlew :webApp:wasmJsBrowserDistribution       the production build (binaryen-optimised)
//   ./gradlew :webApp:webSmoke                        headless Chrome over the production build (CHROME_BIN)
import org.jetbrains.kotlin.gradle.ExperimentalWasmDsl
import org.jetbrains.kotlin.gradle.targets.wasm.nodejs.WasmNodeJsEnvSpec

plugins {
    alias(libs.plugins.kotlin.multiplatform)
    alias(libs.plugins.compose.multiplatform)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.stapel.web)
}

kotlin {
    @OptIn(ExperimentalWasmDsl::class)
    wasmJs {
        browser { commonWebpackConfig { outputFileName = "app.js" } }
        binaries.executable()
        compilerOptions { optIn.add("kotlin.js.ExperimentalWasmJsInterop") }
    }
    sourceSets {
        wasmJsMain.dependencies {
            implementation(project(":shared"))
        }
        // The smoke drives the Chrome in CHROME_BIN; playwright-core downloads no browser.
        wasmJsTest.dependencies {
            implementation(devNpm("playwright-core", libs.versions.playwright.core.get()))
        }
    }
}

// The page: the stapel-kmp web-app template (a generated app carries its own copy).
tasks.named<ProcessResources>("wasmJsProcessResources") {
    from(rootProject.file("../../templates/web-app")) {
        filesMatching("index.html") { filter { it.replace("<title>Stapel app</title>", "<title>Shop</title>") } }
    }
}

// The installable web app: manifest, icons, a worker precaching this build (versioned by its hash), the offline
// page and the install/update script (stapel-pwa reads it). The theme colour is brand 500 of stapel.theme.json.
stapelPwa {
    enabled = true
    name = "Shop"
    themeColor = "#0F63A3"
    backgroundColor = "#FFFFFF"
}

// node scripts/smoke.mjs <distribution> <reports>, skipped without CHROME_BIN (pwa-check.mjs: the PWA half).
tasks.register<Exec>("webSmoke") {
    group = "verification"
    description = "Opens the production web build in headless Chrome: the app starts, draws and keeps its address."
    dependsOn("wasmJsBrowserDistribution", ":kotlinWasmNpmInstall", "kotlinWasmNodeJsSetup")
    val node = project.extensions.getByType(WasmNodeJsEnvSpec::class.java).executable
    val dist = layout.buildDirectory.dir("dist/wasmJs/productionExecutable")
    val reports = layout.buildDirectory.dir("reports/web-smoke")
    val modules = rootProject.layout.buildDirectory.dir("wasm/node_modules")
    val script = file("scripts/smoke.mjs")
    val chromeBin = providers.environmentVariable("CHROME_BIN").orElse("")
    inputs.dir(dist)
    inputs.file(script)
    inputs.file(file("scripts/pwa-check.mjs"))
    outputs.upToDateWhen { false }
    onlyIf("CHROME_BIN points at a Chrome") { chromeBin.get().isNotBlank() }
    val reportDir = reports.get().asFile
    doFirst { reportDir.deleteRecursively(); reportDir.mkdirs() }
    executable(node.get())
    args(script.absolutePath, dist.get().asFile.absolutePath, reportDir.absolutePath)
    environment("CHROME_BIN", chromeBin.get())
    environment("NODE_PATH", modules.get().asFile.absolutePath)
}
