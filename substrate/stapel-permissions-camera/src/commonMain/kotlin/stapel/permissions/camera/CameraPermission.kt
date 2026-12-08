package stapel.permissions.camera

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object CameraKind : PlatformPermissionKind("camera") {
    override fun handler(context: PlatformContext): PermissionHandler = cameraHandler(context, this)
}

/**
 * The camera. Android `CAMERA`; iOS `AVCaptureDevice` video access; desktop undetectable (macOS,
 * Windows) or not needed.
 */
public val PermissionKind.Companion.Camera: PlatformPermissionKind get() = CameraKind

internal expect fun cameraHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler
