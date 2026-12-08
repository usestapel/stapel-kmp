@file:OptIn(InternalStapelApi::class)

package stapel.permissions.notifications

import stapel.permissions.PermissionKind
import stapel.permissions.platform.DesktopPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

internal actual fun notificationsHandler(context: PlatformContext, kind: PermissionKind, provisional: Boolean): PermissionHandler = DesktopPermissionHandlers.unsupported(kind)
