// stapel-push-ui: the install-then-push flow on screen. StapelPushOfferHost, placed once near the app root,
// draws what stapel-push's PushOffers has due: the install sheet (Chromium's install dialog from its tap, or
// iOS Safari's Share → Add to Home Screen steps) through the skin's Dialog slot, and the push step through
// PushController.enable() (its rationale is the permissions layer's sheet). No Material.
plugins {
    id("stapel.substrate-ui")
}

stapel {
    description = "Install-then-push flow for Stapel clients: the one host an app mounts to offer installing the web app and then notifications, through the skin's dialog slot, with en and ru copy."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelUi)
            api(projects.stapelPush)
            implementation(libs.kotlinx.coroutines.core)
        }
    }
}
