// stapel-ui-glass: the glass skin. Chrome (the navigation island, round icon buttons) is backdrop
// glass from stapel-glass; every other slot is the Material-free foundation body. No Material here.
plugins {
    id("stapel.substrate-ui")
}

stapel {
    description = "Glass skin for Stapel UI: a floating navigation island with a magnifier and round glass buttons over the foundation slots."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelGlass)
            implementation(libs.kotlinx.coroutines.core)
        }
        getByName("skikoTest").dependencies {
            // Tests turn test tags on and find elements by interaction identity.
            implementation(projects.stapelUiTesting)
            implementation(projects.showcase.skinContract)
        }
    }
}
