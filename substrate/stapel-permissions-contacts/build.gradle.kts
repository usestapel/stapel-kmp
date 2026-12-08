// stapel-permissions-contacts: `PermissionKind.Contacts` and its handler on every platform — iOS through Contacts (the
// only framework this artifact imports, so only an app that names the kind links it), Android through
// stapel-permissions-platform's runtime permissions, the desktop JVM as unsupported. Naming the kind
// without this artifact does not compile.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Permission kind for Stapel: PermissionKind.Contacts with its platform handler (iOS Contacts, Android runtime permissions, desktop answer) for stapel-permissions-platform."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelPermissionsPlatform)
        }
    }
}
