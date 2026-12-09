// stapel-pwa: the installable web app at run time — the install path (Chromium's prompt, iOS Safari's manual
// Add to Home Screen, installed), the waiting new build and its activation, and the Web Push subscription.
// The build side (manifest, worker, offline page, the page script this reads) is the web Gradle plugin's
// `stapelPwa { }`. Off the web, and on a page built without it, every answer is "not a web app".
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Installable web app for Stapel at run time: install prompt and iOS manual path, update of a waiting build, and the Web Push subscription; the build side is the web Gradle plugin's stapelPwa."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(libs.kotlinx.coroutines.core)
        }
    }
}
