@file:OptIn(InternalStapelApi::class)

package stapel.permissions.notifications

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// `Notification.permission` / `requestPermission()`; provisional delivery is iOS-only, so it is the same as notifications.
internal actual fun notificationsHandler(context: PlatformContext, kind: PermissionKind, provisional: Boolean): PermissionHandler =
    BrowserPermissionHandlers.notifications(kind)
