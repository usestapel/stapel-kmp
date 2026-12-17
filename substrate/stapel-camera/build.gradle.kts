// stapel-camera: the in-app camera. A capture session state machine in common code (rationale, system
// prompt, start, live preview with a camera picker, shot, review, use / retake, typed failures) over a small
// platform port, and the full-screen capture screen drawn through the skin's slots. The browser port is
// getUserMedia + an HTML <video> + a canvas frame grab (JPEG, unmirrored, no EXIF); other targets report
// the camera as unavailable, so a caller uses its system camera there.
plugins {
    id("stapel.substrate-ui")
}

stapel {
    description = "In-app camera for Stapel clients: a capture session (rationale, prompt, live preview, camera picker, shot, review) with typed failures for a system-camera fallback, and its full-screen screen; the browser implementation over getUserMedia."
    platformSubject("the browser captures through getUserMedia and an HTML video element; the other targets report the camera as unavailable")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelImage)
            api(projects.stapelPermissions)
            implementation(projects.stapelPermissionsUi)
            // The kind the rationale names (on iOS it links AVFoundation and no other kind's framework).
            implementation(projects.stapelPermissionsCamera)
            implementation(libs.kotlinx.coroutines.core)
            // Platform back (NavigationBackHandler) closes the screen; used directly, so declared.
            implementation(libs.androidx.navigationevent.compose)
        }
        wasmJsMain.dependencies {
            implementation(libs.kotlinx.browser)
            // The permissions layer's browser store, where the camera's answer is recorded.
            implementation(projects.stapelPermissionsPlatform)
        }
    }
}

// The browser tests open the camera: Chrome's synthetic cameras and an answered prompt (gradle/karma.config.d).
tasks.withType<org.jetbrains.kotlin.gradle.targets.js.testing.KotlinJsTest>().configureEach {
    environment("STAPEL_FAKE_MEDIA", "1")
    // Two synthetic cameras, so switching between devices is exercised.
    environment("STAPEL_FAKE_MEDIA_DEVICES", "2")
}
