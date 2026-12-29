// stapel-push-ui: the install-then-push flow. PushOffers decides which offer is due; StapelPushOfferHost,
// placed once near the app root, draws it: the install sheet (Chromium's install dialog from its tap, or iOS
// Safari's Share → Add to Home Screen steps) and the turn-on sheet through the skin's Dialog slot, and the
// push step through PushController.enable() (its rationale is the permissions layer's sheet). No Material.
plugins {
    id("stapel.substrate-ui")
}

stapel {
    platformSubject("whether installing the web app comes first depends on the browser (an Android one); the other platforms have no web app to install")
    description = "Install-then-push flow for Stapel clients: the one host an app mounts to offer installing the web app and then notifications, through the skin's dialog slot, with en and ru copy."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelPush)
            // The install step of the offers (PushOffers): the page's install state and dialog.
            api(projects.stapelPwa)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
            implementation(projects.stapelPushTesting)
            // The whole assembly of an app: both hosts and the permissions layer.
            implementation(projects.stapelPermissionsUi)
            implementation(projects.stapelPermissionsNotifications)
        }
    }
}
