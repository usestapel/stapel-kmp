// Stories of stapel-shell (unpublished): the app shell's chrome around tab roots and drilled screens,
// at a phone width and in two panes at a tablet width. Exports `val storyCatalog`; the gallery
// discovers this module by its directory.
plugins {
    id("stapel.showcase")
    id("stapel.serialization")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelShowcase)
            api(projects.stapelShell)
        }
    }
}
