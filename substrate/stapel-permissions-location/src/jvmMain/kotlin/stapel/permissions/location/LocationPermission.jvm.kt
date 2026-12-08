@file:OptIn(InternalStapelApi::class)

package stapel.permissions.location

import stapel.permissions.PermissionKind
import stapel.permissions.platform.DesktopPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

internal actual fun locationHandler(context: PlatformContext, kind: PermissionKind, always: Boolean): PermissionHandler = DesktopPermissionHandlers.unsupported(kind)
