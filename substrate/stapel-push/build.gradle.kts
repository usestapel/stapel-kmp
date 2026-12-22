// stapel-push: the push facade. Vendor SDKs live only in provider artifacts (stapel-push-firebase);
// the backend seam is PushDeviceRegistry (stapel-notifications-push). No vendor coordinate here.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Push notifications for Stapel clients: a provider-neutral facade, permission flow, token lifecycle bound to the session, tap routing into deep links."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelResult)
            api(projects.stapelRuntime)
            api(projects.stapelSession)
            api(projects.stapelPermissions)
            // The kinds it asks for: on iOS this links UserNotifications and no other kind's framework.
            implementation(projects.stapelPermissionsNotifications)
            implementation(projects.stapelDi)
            // The app version of the device report: the bound StapelEnvironment's client info.
            implementation(projects.stapelConfig)
            implementation(libs.kotlinx.coroutines.core)
        }
        commonTest.dependencies {
            implementation(projects.stapelTesting)
            implementation(projects.stapelPushTesting)
        }
        // Android: the SharedPreferences store (the earlier format's opt-out) under Robolectric.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
        }
    }
}
