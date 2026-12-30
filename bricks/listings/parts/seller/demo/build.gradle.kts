// stapel-listings-seller-ui-demo (unpublished): the stories of the seller's screens for the showcase gallery
// (`./gradlew :showcase:desktop:run`), its screenshot baselines (snapshots/) and the docs export.
plugins {
    id("stapel.brick-demo")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            // The texts both sides share; the part's UI does not export them.
            implementation(projects.stapelListingsUi)
        }
        getByName("skikoTest").dependencies {
            implementation(projects.stapelUiMaterial3)
        }
    }
}
