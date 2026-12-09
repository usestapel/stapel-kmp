@file:OptIn(InternalStapelApi::class)

package stapel.permissions.tracking

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// App Tracking Transparency is iOS-only.
internal actual fun trackingHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler =
    BrowserPermissionHandlers.unsupported(kind)
