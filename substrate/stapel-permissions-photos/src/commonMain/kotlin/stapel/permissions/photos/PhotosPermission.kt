package stapel.permissions.photos

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object PhotosReadKind : PlatformPermissionKind("photos.read") {
    override fun handler(context: PlatformContext): PermissionHandler = photosHandler(context, this, false)
}

private object PhotosAddKind : PlatformPermissionKind("photos.add") {
    override fun handler(context: PlatformContext): PermissionHandler = photosHandler(context, this, true)
}

/**
 * Reading the photo library. Android 13+ `READ_MEDIA_IMAGES` / `_VIDEO` (14+: a partial selection
 * is granted with `GrantLimit.LimitedSelection`), below `READ_EXTERNAL_STORAGE`; iOS
 * `PHPhotoLibrary` read-write (limited access → `GrantLimit.LimitedSelection`). Picking through the
 * system picker needs no permission: `PermissionKind.PhotosPick` (stapel-permissions-platform).
 */
public val PermissionKind.Companion.PhotosRead: PlatformPermissionKind get() = PhotosReadKind

/**
 * Adding to the photo library only. Android 10+ needs nothing (≤9 `WRITE_EXTERNAL_STORAGE`); iOS
 * add-only access.
 */
public val PermissionKind.Companion.PhotosAdd: PlatformPermissionKind get() = PhotosAddKind

internal expect fun photosHandler(context: PlatformContext, kind: PermissionKind, addOnly: Boolean): PermissionHandler
