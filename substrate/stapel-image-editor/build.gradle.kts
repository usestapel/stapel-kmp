// stapel-image-editor: the picture editor UI — draw (pencil, arrow, line, rectangle, text), crop, turn and
// flip, pinch-zoom while editing, bounded undo / redo — and the confirm overlay that hosts it before a
// picture is sent. Draws through stapel-ui's skin slots; the model and the shared edit format are
// stapel-image's (stapel.image.edit), the export is the platform codec's (stapel-image-codec), wired by
// the app through ImageEditRenderer. No Material.
plugins {
    id("stapel.substrate-ui")
}

stapel {
    description = "Image editor for Stapel clients: annotate, crop, rotate and flip a picture with undo / redo and pinch-zoom, plus the confirm overlay before sending; skin-drawn, over stapel-image's shared edit format."
}

kotlin {
    sourceSets {
        getByName("skikoTest").dependencies {
            // Tests turn test tags on and find elements by interaction identity.
            implementation(projects.stapelUiTesting)
        }
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelImage)
            implementation(libs.kotlinx.coroutines.core)
            // Platform back (NavigationBackHandler) is used directly, so it is declared, not inherited.
            implementation(libs.androidx.navigationevent.compose)
        }
        // Preview-versus-export agreement runs the real codec on the JVM.
        jvmTest.dependencies {
            implementation(projects.stapelImageCodec)
        }
    }
}
