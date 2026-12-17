// stapel-permissions-ui: draws stapel-permissions' prompt — StapelPermissionsHost, placed once near the
// app root, renders the prompt due now through the skin's Dialog slot (a bottom sheet on a phone, a
// modal otherwise): icon, title, rationale and the step's two buttons, with the default copy per kind in
// en and ru (an app overrides per scenario). No Material.
plugins {
    id("stapel.substrate-ui")
}

stapel {
    description = "Permission prompts for Stapel clients: the host that draws stapel-permissions' own prompt before the system dialog and after a refusal, through the skin's dialog slot, with default copy per kind."
}

kotlin {
    sourceSets {
        getByName("skikoTest").dependencies {
            // Tests turn test tags on and find elements by interaction identity.
            implementation(projects.stapelUiTesting)
        }
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelPermissions)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
