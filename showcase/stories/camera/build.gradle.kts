// Stories of stapel-camera (unpublished): the capture screen in each state — the rationale before the
// browser's prompt, starting, live with several cameras or one, the front camera, the photo under review,
// the camera picker, the refusal and a failure — over the scripted FakeCameraPort, so screenshots are the
// same on every run. Exports `val storyCatalog`; the gallery discovers this module by its directory.
plugins {
    id("stapel.showcase")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelShowcase)
            api(projects.stapelCamera)
            implementation(projects.stapelPermissionsUi)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
