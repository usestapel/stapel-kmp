# stapel-permissions-location — module map

## Provides
- `PermissionKind.LocationWhenInUse` (id `location.when_in_use`, package `stapel.permissions.location`): a `PlatformPermissionKind` that carries its handler.
- `PermissionKind.LocationAlways` (id `location.always`, package `stapel.permissions.location`): a `PlatformPermissionKind` that carries its handler.

## What an app declares
- Android manifest: `ACCESS_FINE_LOCATION` and/or `ACCESS_COARSE_LOCATION`; always: + `ACCESS_BACKGROUND_LOCATION` (10+).
- iOS `Info.plist`: `NSLocationWhenInUseUsageDescription`; always: + `NSLocationAlwaysAndWhenInUseUsageDescription`. A missing key reads `Misconfigured([...])`, never a prompt.

## Per platform
- iOS: CoreLocation — the only framework this artifact imports (`iosMain`); every class it references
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
