package stapel.permissions.location

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object LocationWhenInUseKind : PlatformPermissionKind("location.when_in_use") {
    override fun handler(context: PlatformContext): PermissionHandler = locationHandler(context, this, false)
}

private object LocationAlwaysKind : PlatformPermissionKind("location.always") {
    override fun handler(context: PlatformContext): PermissionHandler = locationHandler(context, this, true)
}

/**
 * Location while the app is in use. Android `ACCESS_FINE_LOCATION` and/or `ACCESS_COARSE_LOCATION`
 * (whichever the manifest declares; coarse only → `GrantLimit.Approximate`); iOS when-in-use
 * (reduced accuracy → `GrantLimit.Approximate`).
 */
public val PermissionKind.Companion.LocationWhenInUse: PlatformPermissionKind get() = LocationWhenInUseKind

/**
 * Location in the background too. Android 10+ `ACCESS_BACKGROUND_LOCATION` after the foreground
 * grant; iOS always (after when-in-use: one upgrade prompt).
 */
public val PermissionKind.Companion.LocationAlways: PlatformPermissionKind get() = LocationAlwaysKind

internal expect fun locationHandler(context: PlatformContext, kind: PermissionKind, always: Boolean): PermissionHandler
