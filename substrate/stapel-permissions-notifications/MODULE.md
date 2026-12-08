# stapel-permissions-notifications — module map

## Provides
- `PermissionKind.Notifications` (id `notifications`, package `stapel.permissions.notifications`): a `PlatformPermissionKind` that carries its handler.
- `PermissionKind.NotificationsProvisional` (id `notifications.provisional`, package `stapel.permissions.notifications`): a `PlatformPermissionKind` that carries its handler.

## What an app declares
- Android manifest: `android.permission.POST_NOTIFICATIONS` (13+; below: the app's notification switch, no prompt).
- iOS `Info.plist`: none (needs an app bundle: `CFBundleIdentifier`). A missing key reads `Misconfigured([...])`, never a prompt.

## Per platform
- iOS: UserNotifications — the only framework this artifact imports (`iosMain`); every class it references
  exists on iOS 15.
- Android: stapel-permissions-platform's runtime permission handler (`AndroidPermissionHandlers`).
- Desktop JVM: `Unsupported(NoSuchPermission)`.

## Proven where
- Desktop: the kind answers without a handler list (`jvmTest`).
- iOS simulator (the bare test executable, no usage strings, no bundle id): the named `Misconfigured` for
  status and request, without a prompt.
- Android: the runtime permission behaviour is proven in stapel-permissions-platform (Robolectric).

## What not to do
- Do not import another kind's framework here: one framework family per kind artifact.
- Do not reference an Objective-C class newer than iOS 15.
