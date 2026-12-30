// stapel-search-ui: the search screen with the default skin. Material-free: screens draw through
// the StapelSkin slots of stapel-ui only; the app picks the skin. SearchScreens is the override table;
// searchNavContribution() registers the destinations with the web ids and paths.
plugins {
    id("stapel.brick-ui")
    id("stapel.serialization")
}

stapel {
    description = "Search screens for Stapel clients: a field with suggestions, removable filters, a filters sheet, sorting and a result grid with a card slot, over the StapelSkin seam."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelNavigationCompose)
            api(projects.stapelMviCompose)
            api(projects.stapelImage)
        }
        getByName("skikoTest").dependencies {
            // Tests render every screen with both shipped skins; test classpaths are not dependency edges.
            implementation(projects.stapelUiMaterial3)
            implementation(projects.stapelTesting)
            // The platform's Back, as a test presses it.
            implementation(libs.androidx.navigationevent.compose)
        }
        jvmTest.dependencies {
            implementation(libs.kotlinx.coroutines.swing)
        }
    }
}
