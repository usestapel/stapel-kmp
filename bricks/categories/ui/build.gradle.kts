// stapel-categories-ui: the catalogue screens with the default skin. Material-free: screens draw through
// the StapelSkin slots of stapel-ui only; the app picks the skin. CategoriesScreens is the override table;
// categoriesNavContribution() registers the destinations with the web ids and paths.
plugins {
    id("stapel.brick-ui")
    id("stapel.serialization")
}

stapel {
    description = "Category catalogue screens for Stapel clients: tiles of the top level, a category page with a feed slot, and a tile grid, over the StapelSkin seam."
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
        }
        jvmTest.dependencies {
            implementation(libs.kotlinx.coroutines.swing)
        }
    }
}
