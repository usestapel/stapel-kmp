// stapel-workspaces-ui-demo (unpublished): the stories of the workspace screens for the showcase gallery
// (`./gradlew :showcase:desktop:run`), its screenshot baselines (snapshots/) and the docs export.
plugins {
    id("stapel.brick-demo")
}

kotlin {
    sourceSets {
        getByName("skikoTest").dependencies {
            implementation(projects.stapelUiMaterial3)
        }
    }
}
