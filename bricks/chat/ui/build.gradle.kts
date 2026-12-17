// stapel-chat-ui: the chat screens (conversation list, thread) with the default skin. Material-free (R9):
// screens draw through the StapelSkin slots of stapel-ui and the chat skin extension (ChatSkinKey) only;
// the app picks the skin. Every screen is a stateless composable of its presenter's state plus an intent
// callback; ChatScreens is the override table; chatNavContribution() registers the web pair's destination.
plugins {
    id("stapel.brick-ui")
    id("stapel.serialization")
}

stapel {
    description = "Chat screens for Stapel clients: the conversation list and the text thread (bubbles, replies, outbox, live status) over the StapelSkin seam."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelNavigationCompose)
            api(projects.stapelMviCompose)
            // The picture preview before sending and the editor on a staged picture (optional at run time:
            // shown only when the app binds an ImageEditRenderer).
            api(projects.stapelImageEditor)
            // The voice button asks through the app's permissions layer when one is bound (optional at run time).
            api(projects.stapelPermissions)
            // The kind the voice button names (on iOS it links AVFAudio and no other kind's framework).
            implementation(projects.stapelPermissionsMicrophone)
            implementation(libs.kotlinx.datetime)
        }
        getByName("skikoTest").dependencies {
            // Tests turn test tags on and find elements by interaction identity.
            implementation(projects.stapelUiTesting)
            // Tests render every screen with both shipped skins; test classpaths are not dependency edges.
            implementation(projects.stapelUiMaterial3)
            // VoicePermissionsTest draws the layer's prompt with the chat's copy.
            implementation(projects.stapelPermissionsUi)
            // ChatBrickTest composes the descriptor through stapelApp over the test environment.
            implementation(projects.stapelTesting)
            // PanesTest runs the real presenters over a scripted REST transport and socket server.
            implementation(projects.stapelRealtimeTesting)
            implementation(projects.stapelNetwork)
            implementation(libs.androidx.navigationevent.compose)
        }
        jvmTest.dependencies {
            implementation(libs.kotlinx.coroutines.swing)
        }
    }
}
