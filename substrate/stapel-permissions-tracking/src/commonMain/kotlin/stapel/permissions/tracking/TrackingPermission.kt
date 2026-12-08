package stapel.permissions.tracking

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object TrackingKind : PlatformPermissionKind("tracking") {
    override fun handler(context: PlatformContext): PermissionHandler = trackingHandler(context, this)
}

/**
 * Cross-app tracking. iOS App Tracking Transparency; no runtime permission elsewhere
 * (`NoSuchPermission`).
 */
public val PermissionKind.Companion.Tracking: PlatformPermissionKind get() = TrackingKind

internal expect fun trackingHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler
