// stapel-tasks-ui: the kanban screens with the default skin. Material-free: screens draw through the
// StapelSkin slots of stapel-ui only; the app picks the skin. TasksScreens is the override table;
// tasksNavContribution() registers the destinations with the web ids and paths.
plugins {
    id("stapel.brick-ui")
    id("stapel.serialization")
}

stapel {
    description = "Kanban board screens for Stapel clients: the boards list, a board with its columns and the card sheet, over the StapelSkin seam."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelNavigationCompose)
            api(projects.stapelMviCompose)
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
