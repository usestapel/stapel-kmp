# stapel-permissions-platform

The systems behind `stapel-permissions`: Android runtime permissions (a transparent prompt activity
merged from this artifact's manifest, which declares no permission), iOS framework authorizations
(only classes that exist on iOS 15; a missing `Info.plist` usage string is a named
`Misconfigured` result, never a prompt that would terminate the app), and the desktop JVM (no runtime
permission API: `Unsupported` with the reason). One handler per kind, so an app links only the kinds
it names. Also the persisted prompt state store and the Koin factory.

Coordinates: `io.github.usestapel:stapel-permissions-platform` (all targets).

```kotlin
// Koin: the kinds this app asks for (on iOS, unnamed kinds are not linked).
modules(permissionsModule { listOf(PermissionHandlers.microphone(it), PermissionHandlers.notifications(it)) })

// By hand:
val platform = platformPermissions(context, listOf(PermissionHandlers.camera(context)))   // at app start
val permissions = Permissions(platform, platformPermissionStore(context, dispatchers), clock)
```

Per kind, what the app must declare (Android manifest / iOS `Info.plist`) is listed in
[MODULE.md](MODULE.md).
