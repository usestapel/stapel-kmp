// stapel-gdpr-ui: the privacy page and the closure panel of the sign-in screen, with the default skin.
// Material-free: screens draw through the StapelSkin slots of stapel-ui only; the app picks the skin. GdprScreens
// is the override table; gdprNavContribution() registers the page with the web id and path.
plugins {
    id("stapel.brick-ui")
    id("stapel.serialization")
}

stapel {
    description = "Privacy page for Stapel clients: closing the account behind a confirmation, and cancelling the closure from the sign-in screen, over the StapelSkin seam."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelNavigationCompose)
            api(projects.stapelMviCompose)
            implementation(projects.stapelRuntime)
            implementation(projects.stapelSession)
            implementation(libs.kotlinx.datetime)
        }
        getByName("skikoTest").dependencies {
            // Tests render every screen with both shipped skins; test classpaths are not dependency edges.
            implementation(projects.stapelUiMaterial3)
            implementation(projects.stapelTesting)
        }
        jvmTest.dependencies {
            implementation(libs.kotlinx.coroutines.swing)
        }
    }
}
