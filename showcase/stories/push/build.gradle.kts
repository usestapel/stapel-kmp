// Stories of stapel-push-ui (unpublished): the install sheet, iOS Safari's "Add to Home Screen" steps and the
// turn-on sheet, on a phone (the sheet) and in a wide window (the modal), in English and Russian. Exports
// `val storyCatalog`; the gallery discovers this module by its directory.
plugins {
    id("stapel.showcase")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelShowcase)
            api(projects.stapelPushUi)
        }
    }
}
