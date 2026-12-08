// Stories of stapel-permissions-ui (unpublished): the three prompt steps for a few kinds, on a phone (the
// sheet) and in a wide window (the modal), in English, Russian and right to left. Exports `val storyCatalog`;
// the gallery discovers this module by its directory.
plugins {
    id("stapel.showcase")
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelShowcase)
            api(projects.stapelPermissionsUi)
            // The kinds the playground switches between: a kind is named only through its artifact.
            implementation(projects.stapelPermissionsNotifications)
            implementation(projects.stapelPermissionsMicrophone)
            implementation(projects.stapelPermissionsCamera)
            implementation(projects.stapelPermissionsPhotos)
            implementation(projects.stapelPermissionsLocation)
            implementation(projects.stapelPermissionsContacts)
            implementation(projects.stapelPermissionsCalendar)
            implementation(projects.stapelPermissionsBluetooth)
            implementation(projects.stapelPermissionsMotion)
            implementation(projects.stapelPermissionsTracking)
        }
    }
}
