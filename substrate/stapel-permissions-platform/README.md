# stapel-permissions-platform

The systems behind `stapel-permissions`: Android runtime permissions (a transparent prompt activity
merged from this artifact's manifest, which declares no permission), iOS framework authorizations
(only classes that exist on iOS 15; a missing `Info.plist` usage string is a named
`Misconfigured` result, never a prompt that would terminate the app), and the desktop JVM (no runtime
permission API: `Unsupported` with the reason). The predefined kinds are per-kind artifacts
(`stapel-permissions-microphone`, `-notifications`, `-camera`, `-photos`, `-location`, `-contacts`,
`-calendar`, `-bluetooth`, `-motion`, `-tracking`) that carry their handler: an app names a kind only
through its artifact, and on iOS links only the frameworks of the kinds it depends on. Also
`PermissionKind.PhotosPick` (no permission), the persisted prompt state store and the Koin factory.

Coordinates: `io.github.usestapel:stapel-permissions-platform` (all targets).

```kotlin
// build.gradle.kts: stapel-permissions-platform + one artifact per kind the app asks for, e.g.
//   implementation("io.github.usestapel:stapel-permissions-microphone:<version>")

// Koin: nothing to list, each kind answers through its own artifact.
modules(permissionsModule())
// The app's own kind (or an override of a predefined one) by its handler:
modules(permissionsModule { listOf(NfcHandler(it)) })

// By hand:
val platform = platformPermissions(context)   // at app start
val permissions = Permissions(platform, platformPermissionStore(context, dispatchers), clock)
```

Per kind, what the app must declare (Android manifest / iOS `Info.plist`) is listed in
[MODULE.md](MODULE.md).
