# stapel-permissions-tracking — module map

## Provides
- `PermissionKind.Tracking` (id `tracking`, package `stapel.permissions.tracking`): a `PlatformPermissionKind` that carries its handler.

## What an app declares
- Android manifest: none (`NoSuchPermission`).
- iOS `Info.plist`: `NSUserTrackingUsageDescription`. A missing key reads `Misconfigured([...])`, never a prompt.

## Per platform
- iOS: AppTrackingTransparency — the only framework this artifact imports (`iosMain`); every class it references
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
