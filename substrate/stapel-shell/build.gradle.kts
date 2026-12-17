plugins {
    id("stapel.substrate-ui")
    id("stapel.serialization")
}

stapel {
    description = "Stapel app shell: adaptive chrome (bar, rail, drawer) by token breakpoints, slots, section and placeholder screens. Material-free; drawn through the StapelSkin."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelNavigationCompose)
            api(projects.stapelUi)
            implementation(libs.kotlinx.coroutines.core)
        }
        jvmTest.dependencies {
            implementation(libs.kotlinx.coroutines.swing)
        }
        getByName("skikoTest").dependencies {
            // Tests turn test tags on and find elements by interaction identity.
            implementation(projects.stapelUiTesting)
            implementation(libs.androidx.navigationevent.compose)
        }
    }
}
