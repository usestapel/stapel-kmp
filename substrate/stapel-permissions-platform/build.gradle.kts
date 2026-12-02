// stapel-permissions-platform: the systems behind stapel-permissions' PermissionPlatform — Android runtime
// permissions through a transparent activity merged from this artifact's manifest (which declares no
// permission: an app declares the ones it uses), iOS framework calls per kind (only classes that exist on
// iOS 15; a missing Info.plist usage string is a named result, never a prompt), the desktop JVM as
// unsupported. One handler per kind, so an app links only the kinds it names. Framework APIs only.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Platform permissions for Stapel: Android runtime permissions, iOS framework authorizations and desktop answers behind stapel-permissions, one handler per kind, with the persisted prompt state store."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelPermissions)
            api(projects.stapelRuntime)
            implementation(projects.stapelDi)
            implementation(libs.kotlinx.coroutines.core)
        }
        // Android: the prompt activity, the manifest check and the settings intents under Robolectric.
        getByName("androidHostTest").dependencies {
            implementation(libs.robolectric)
            implementation(libs.androidx.test.core)
        }
    }
}
