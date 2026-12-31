// stapel-recorder: the seam of long, multi-source recordings: spec and capabilities, the session state machine,
// the segment journal and the durable outbox of finished files. It captures no sound, has no network and knows
// nothing of uploads; format, levels and interruptions are stapel-audio's.
plugins {
    id("stapel.substrate")
    id("stapel.serialization")
}

stapel {
    description = "Long-recording seam for Stapel clients: sources and capabilities, a session state machine, a segment journal and a durable per-account outbox of finished recordings."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelAudio)
            api(projects.stapelPermissions)
            api(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelRecorderTesting)
        }
    }
}
