@file:OptIn(InternalStapelApi::class)

package stapel.permissions.photos

import platform.Photos.PHAccessLevelAddOnly
import platform.Photos.PHAccessLevelReadWrite
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusDenied
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHAuthorizationStatusRestricted
import platform.Photos.PHPhotoLibrary
import stapel.permissions.GrantLimit
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// Photos: PHPhotoLibrary access levels (iOS 14).
internal actual fun photosHandler(context: PlatformContext, kind: PermissionKind, addOnly: Boolean): PermissionHandler {
    val level = if (addOnly) PHAccessLevelAddOnly else PHAccessLevelReadWrite
    return IosPermissionHandler(
        kind,
        usageKeys = { listOf(if (addOnly) "NSPhotoLibraryAddUsageDescription" else "NSPhotoLibraryUsageDescription") },
        read = { _ ->
            when (PHPhotoLibrary.authorizationStatusForAccessLevel(level)) {
                PHAuthorizationStatusAuthorized -> PermissionStatus.Granted()
                PHAuthorizationStatusLimited -> PermissionStatus.Granted(setOf(GrantLimit.LimitedSelection))
                PHAuthorizationStatusDenied -> PermissionStatus.Denied
                PHAuthorizationStatusRestricted -> PermissionStatus.Restricted
                else -> PermissionStatus.CanAsk
            }
        },
        ask = { awaitSystemCallback { done -> PHPhotoLibrary.requestAuthorizationForAccessLevel(level) { _ -> done() } } },
    )
}
