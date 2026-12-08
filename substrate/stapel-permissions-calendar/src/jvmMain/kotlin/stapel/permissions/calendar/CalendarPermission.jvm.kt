@file:OptIn(InternalStapelApi::class)

package stapel.permissions.calendar

import stapel.permissions.PermissionKind
import stapel.permissions.platform.DesktopPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

internal actual fun calendarHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler = DesktopPermissionHandlers.unsupported(kind)
