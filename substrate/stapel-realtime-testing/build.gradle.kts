// stapel-realtime-testing: a scriptable fake of the realtime transport (the server side of wire v1) for
// tests of the realtime client and of every brick built on it. Test source sets only.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Test kit for stapel-realtime: a scriptable fake server behind the RealtimeTransport seam, and server-frame builders for wire envelope v1."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelRealtime)
            api(libs.kotlinx.coroutines.core)
            api(libs.kotlinx.serialization.json)
        }
    }
}
