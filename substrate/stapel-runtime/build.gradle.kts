// stapel-runtime: the platform seams every other substrate artifact injects instead of reading
// ambient state — dispatchers, clock, ids, locale, time zone, lifecycle, connectivity, logging,
// telemetry and the analytics type seam.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Platform seams for Stapel clients: dispatchers, clock, locale, lifecycle, connectivity, logging."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelResult)
            api(projects.stapelDi)
            api(libs.kotlinx.coroutines.core)
        }
        // The browser has no IANA rules of its own for kotlinx-datetime (it reads them through js-joda):
        // the platform time zone this module reports is only usable with the rules loaded.
        wasmJsMain.dependencies {
            implementation(npm("@js-joda/timezone", libs.versions.js.joda.timezone.get()))
        }
        wasmJsTest.dependencies {
            implementation(libs.kotlinx.datetime)
        }
        // Android: the device-only directory over a Context, under Robolectric.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
        }
    }
}
