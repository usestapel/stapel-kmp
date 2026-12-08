package stapel.permissions.notifications

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object NotificationsKind : PlatformPermissionKind("notifications") {
    override fun handler(context: PlatformContext): PermissionHandler = notificationsHandler(context, this, false)
}

private object NotificationsProvisionalKind : PlatformPermissionKind("notifications.provisional") {
    override fun handler(context: PlatformContext): PermissionHandler = notificationsHandler(context, this, true)
}

/**
 * Notifications with an alert. Android 13+ `POST_NOTIFICATIONS` (below: only the app's notification
 * switch, read as granted or denied); iOS `UNUserNotificationCenter`; desktop none.
 */
public val PermissionKind.Companion.Notifications: PlatformPermissionKind get() = NotificationsKind

/**
 * iOS provisional notifications: delivered quietly, no system prompt is shown (so no own prompt
 * either). Elsewhere the same as `PermissionKind.Notifications`.
 */
public val PermissionKind.Companion.NotificationsProvisional: PlatformPermissionKind get() = NotificationsProvisionalKind

internal expect fun notificationsHandler(context: PlatformContext, kind: PermissionKind, provisional: Boolean): PermissionHandler
