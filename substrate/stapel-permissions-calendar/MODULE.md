# stapel-permissions-calendar — module map

## Provides
- `PermissionKind.Calendar` (id `calendar`, package `stapel.permissions.calendar`): a `PlatformPermissionKind` that carries its handler.

## What an app declares
- Android manifest: `READ_CALENDAR` and/or `WRITE_CALENDAR` (write only → `WriteOnly`).
- iOS `Info.plist`: iOS 17+: `NSCalendarsFullAccessUsageDescription`; 15–16: `NSCalendarsUsageDescription` (declare both). A missing key reads `Misconfigured([...])`, never a prompt.

## Per platform
- iOS: EventKit — the only framework this artifact imports (`iosMain`); every class it references
  exists on iOS 15.
- Android: stapel-permissions-platform's runtime permission handler (`AndroidPermissionHandlers`).
- Desktop JVM: `Unsupported(NoSuchPermission)`.

## Proven where
- Desktop: the kind answers without a handler list (`jvmTest`).
- iOS simulator (the bare test executable): the named `Misconfigured` (the key of the running iOS version)
  for status and request, without a prompt.
- Android: the runtime permission behaviour is proven in stapel-permissions-platform (Robolectric).

## What not to do
- Do not import another kind's framework here: one framework family per kind artifact.
- Do not reference an Objective-C class newer than iOS 15.
