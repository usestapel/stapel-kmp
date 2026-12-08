package stapel.permissions.motion

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object MotionKind : PlatformPermissionKind("motion") {
    override fun handler(context: PlatformContext): PermissionHandler = motionHandler(context, this)
}

/**
 * Motion and fitness activity. Android 10+ `ACTIVITY_RECOGNITION`; iOS `CMMotionActivityManager`.
 */
public val PermissionKind.Companion.Motion: PlatformPermissionKind get() = MotionKind

internal expect fun motionHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler
