// stapel-permissions-camera: `PermissionKind.Camera` and its handler on every platform — iOS through AVFoundation (the
// only framework this artifact imports, so only an app that names the kind links it), Android through
// stapel-permissions-platform's runtime permissions, the desktop JVM as unsupported. Naming the kind
// without this artifact does not compile.
plugins {
    id("stapel.substrate")
}

stapel {
    description = "Permission kind for Stapel: PermissionKind.Camera with its platform handler (iOS AVFoundation, Android runtime permissions, desktop answer) for stapel-permissions-platform."
}

kotlin {
    sourceSets {
        commonMain.dependencies {
            api(projects.stapelPermissionsPlatform)
        }
    }
}
