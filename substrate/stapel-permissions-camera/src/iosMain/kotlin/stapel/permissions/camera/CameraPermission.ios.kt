@file:OptIn(InternalStapelApi::class)

package stapel.permissions.camera

import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusDenied
import platform.AVFoundation.AVAuthorizationStatusRestricted
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// AVFoundation: AVCaptureDevice video access (iOS 7).
internal actual fun cameraHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler = IosPermissionHandler(
    kind,
    usageKeys = { listOf("NSCameraUsageDescription") },
    read = { _ ->
        when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
            AVAuthorizationStatusAuthorized -> PermissionStatus.Granted()
            AVAuthorizationStatusDenied -> PermissionStatus.Denied
            AVAuthorizationStatusRestricted -> PermissionStatus.Restricted
            else -> PermissionStatus.CanAsk
        }
    },
    ask = { awaitSystemCallback { done -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { _ -> done() } } },
)
