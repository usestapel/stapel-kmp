@file:OptIn(InternalStapelApi::class)

package stapel.permissions.calendar

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// A page has no access to the device calendar.
internal actual fun calendarHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler =
    BrowserPermissionHandlers.unsupported(kind)
