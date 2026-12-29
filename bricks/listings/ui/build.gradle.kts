// stapel-listings-ui: the listing card, the listing page with its photo gallery, and the favourites, with the
// default skin. Material-free: screens draw through the StapelSkin slots of stapel-ui only; the app picks the
// skin. ListingsScreens is the override table; listingsNavContribution() registers the destinations with the
// web ids and paths.
plugins {
    id("stapel.brick-ui")
    id("stapel.serialization")
}

stapel {
    description = "Listing card, listing page with a photo gallery, and favourites for Stapel clients, over the StapelSkin seam."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelNavigationCompose)
            api(projects.stapelMviCompose)
            api(projects.stapelImage)
            implementation(projects.stapelImageEditor)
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
