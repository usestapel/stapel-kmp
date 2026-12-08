@file:OptIn(InternalStapelApi::class)

package stapel.permissions.notifications

import stapel.permissions.PermissionKind
import stapel.permissions.platform.AndroidPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

internal actual fun notificationsHandler(context: PlatformContext, kind: PermissionKind, provisional: Boolean): PermissionHandler =
    AndroidPermissionHandlers.notifications(context, kind)
