// The gallery as a web app (unpublished), Kotlin/Wasm + Compose in a <canvas>:
//   ./gradlew :showcase:web:wasmJsBrowserDevelopmentRun        a dev server with the development build
//   ./gradlew :showcase:web:wasmJsBrowserDistribution          the production build (binaryen-optimised)
//   ./gradlew :showcase:web:checkWebSize                       the production build against web-size-budget.properties
//   ./gradlew :showcase:web:webSmoke                           headless Chromium over the production build (CHROME_BIN)
// The page is templates/web-app (browser check + loader); see MODULE.md.
import stapel.conventions.showcaseBricks

plugins {
    id("stapel.showcase")
    id("stapel.web-app")
}

kotlin {
    wasmJs {
        browser {
            commonWebpackConfig { outputFileName = "app.js" }
        }
    }
    sourceSets {
        wasmJsMain.dependencies {
            implementation(projects.showcase.gallery)
            implementation(projects.stapelShowcase)
            implementation(projects.stapelNavigationCompose)
            implementation(libs.kotlinx.browser)
        }
        // The smoke drives the Chrome in CHROME_BIN; playwright-core downloads no browser.
        wasmJsTest.dependencies {
            implementation(devNpm("playwright-core", libs.versions.playwright.core.get()))
        }
    }
}

tasks.named<ProcessResources>("wasmJsProcessResources") {
    from(rootProject.file("templates/web-app")) {
        filesMatching("index.html") { filter { it.replace("<title>Stapel app</title>", "<title>Stapel showcase</title>") } }
    }
}

// The gallery installs as a web app too (stapelPwa: manifest, worker with a versioned precache, offline page).
stapelPwa {
    enabled = true
    name = "Stapel showcase"
    shortName = "Showcase"
    themeColor = "#0F63A3"
    backgroundColor = "#FFFFFF"
}

stapelWebApp {
    sizeBudget = file("web-size-budget.properties")
    bricks = showcaseBricks(project)
    smokeScript = file("scripts/smoke.mjs")
}
