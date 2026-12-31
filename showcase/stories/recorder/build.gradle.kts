// Stories of stapel-recorder-ui (unpublished): the recording screen without a recorder and in every state of a
// session, at phone and wide widths. Exports `val storyCatalog`; the gallery discovers this module by its directory.
plugins {
    id("stapel.showcase")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelShowcase)
            api(projects.stapelRecorderUi)
            implementation(projects.stapelPermissionsMicrophone)
        }
    }
}
