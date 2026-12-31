// stapel-audio-platform: the platform media work behind stapel-audio's engine SPI — Android MediaRecorder
// (AAC/.m4a) + MediaPlayer + audio focus; iOS AVAudioRecorder (AAC/.m4a) +
// AVAudioPlayer + AVAudioSession categories and interruptions; desktop JVM javax.sound.sampled (WAV only);
// the browser MediaRecorder + a Web Audio AnalyserNode + an <audio> element, stored in the origin-private file system.
// URLs are downloaded through stapel-network's HttpTransport with the session's bearer for the app's own
// hosts. Framework APIs only: no media library, no Compose.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Platform audio for Stapel: voice recording and playback behind stapel-audio on Android (MediaRecorder, MediaPlayer), iOS (AVAudioRecorder, AVAudioPlayer), the desktop JVM (javax.sound.sampled, WAV) and the browser (MediaRecorder, Web Audio, OPFS)."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelAudio)
            api(projects.stapelNetwork)
            api(projects.stapelPermissions)
            implementation(projects.stapelPermissionsPlatform)
            // The kind it asks for: on iOS this links AVFAudio and no other kind's framework.
            implementation(projects.stapelPermissionsMicrophone)
            implementation(projects.stapelConfig)
            implementation(projects.stapelRuntime)
            implementation(projects.stapelSession)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
        }
        wasmJsMain.dependencies {
            implementation(libs.kotlinx.browser)
        }
        // Android: MediaRecorder / MediaPlayer / AudioManager are Robolectric shadows on the host.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
        }
    }
}

// The browser tests record: Chrome's synthetic microphone and an answered prompt (gradle/karma.config.d).
tasks.withType<org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest>().configureEach {
    environment("STAPEL_FAKE_MEDIA", "1")
}
