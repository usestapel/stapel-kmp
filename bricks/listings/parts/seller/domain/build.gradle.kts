// stapel-listings-seller: the seller's side of the listings, over the generated client of stapel-listings: a listing
// being written, publishing, the seller's own listings, and the form engine of a category.
plugins {
    id("stapel.brick-domain")
}

stapel {
    description = "Seller's side of the listings for Stapel clients: writing and publishing a listing, the seller's own listings, the form of a category."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelImage)
            api(projects.stapelRuntime)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
            implementation(projects.stapelNetwork)
            implementation(projects.stapelConfig)
            // The form of a category as the categories library hands it over, for the test that reads it.
            implementation(projects.stapelCategories)
        }
    }
}
