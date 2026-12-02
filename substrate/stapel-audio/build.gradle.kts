// stapel-audio: the pure audio seam a voice-message UI compiles against — AudioRecorder (permission as
// data, a running recording with elapsed time and a 100 ms level stream, too-short / cancel / interruption
// rules, a bounded level trace), AudioPlayers (one sounding player at a time, states, seek, speed), the
// waveform bucketing helper, and the engine SPI the platform module implements. No Compose, no platform
// media code (stapel-audio-platform records and plays).
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Audio seam for Stapel clients: voice recording and playback contracts, permission as data, one sounding player at a time, waveform buckets, and the engine SPI behind them."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelRuntime)
            api(projects.stapelWire)
            api(libs.kotlinx.io.core)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
        }
    }
}
