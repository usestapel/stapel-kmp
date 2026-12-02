// Stories of stapel-image-editor (unpublished): draw mode with marks and text, the text dialog, crop mode
// with the outside-the-crop warning, the avatar's square crop with its circle guide, and the confirm
// overlay. Exports `val storyCatalog`; the gallery discovers this module by its directory.
plugins {
    id("stapel.showcase")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelShowcase)
            api(projects.stapelImageEditor)
        }
    }
}
