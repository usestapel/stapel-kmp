// stapel-listings-seller-ui: the form a listing is written in and the seller's own listings, with the default skin.
// Material-free: screens draw through the StapelSkin slots of stapel-ui only. ListingsSellerScreens is the override table;
// listingsSellerNavContribution() registers the destinations with the web ids and paths.
plugins {
    id("stapel.brick-ui")
    id("stapel.serialization")
}

stapel {
    description = "The form a listing is written in and the seller's own listings for Stapel clients, over the StapelSkin seam."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelNavigationCompose)
            api(projects.stapelMviCompose)
            // Photos, prices and texts are drawn as the listing's own page draws them.
            implementation(projects.stapelListingsUi)
            implementation(projects.stapelImageEditor)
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
