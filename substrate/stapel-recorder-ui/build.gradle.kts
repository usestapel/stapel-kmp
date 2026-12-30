// stapel-recorder-ui: the recording screen over stapel-recorder: the honest "not available yet" with the app's own
// action, and the states of a session. Drawn through the skin; no Material, no platform code.
plugins {
    id("stapel.substrate-ui")
}

stapel {
    description = "Recording screen for Stapel clients: not available yet (with the app's own action) and every state of a session, in en, ru and es."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelRecorder)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelRecorderTesting)
        }
    }
}
