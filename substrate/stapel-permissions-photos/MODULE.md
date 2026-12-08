# stapel-permissions-photos — module map

## Provides
- `PermissionKind.PhotosRead` (id `photos.read`, package `stapel.permissions.photos`): a `PlatformPermissionKind` that carries its handler.
- `PermissionKind.PhotosAdd` (id `photos.add`, package `stapel.permissions.photos`): a `PlatformPermissionKind` that carries its handler.

## What an app declares
- Android manifest: read: 13+ `READ_MEDIA_IMAGES` and/or `READ_MEDIA_VIDEO` (14+: optionally `READ_MEDIA_VISUAL_USER_SELECTED` → limited); ≤12 `READ_EXTERNAL_STORAGE` (`maxSdkVersion="32"`). add: ≤9 `WRITE_EXTERNAL_STORAGE` (`maxSdkVersion="28"`), 10+ none.
- iOS `Info.plist`: read: `NSPhotoLibraryUsageDescription`; add: `NSPhotoLibraryAddUsageDescription`. A missing key reads `Misconfigured([...])`, never a prompt.

## Per platform
- iOS: Photos — the only framework this artifact imports (`iosMain`); every class it references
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
