// stapel-workspaces-ui: the workspace switcher and its screens with the default skin. Material-free: screens
// draw through the StapelSkin slots of stapel-ui only; the app picks the skin. WorkspacesScreens is the
// override table; workspacesNavContribution() registers the page and the embed with the web ids and paths.
plugins {
    id("stapel.brick-ui")
    id("stapel.serialization")
}

stapel {
    description = "Workspace switcher for Stapel clients: the current workspace in the top bar, the list to pick from, creating one, and the states without one, over the StapelSkin seam."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelNavigationCompose)
            api(projects.stapelMviCompose)
            implementation(projects.stapelNetwork)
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
