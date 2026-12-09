@file:OptIn(InternalStapelApi::class)

package stapel.permissions.location

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// While in use: the Geolocation API. Always: a page has no background location.
internal actual fun locationHandler(context: PlatformContext, kind: PermissionKind, always: Boolean): PermissionHandler =
    if (always) BrowserPermissionHandlers.unsupported(kind) else BrowserPermissionHandlers.geolocation(kind)
