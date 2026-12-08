@file:OptIn(InternalStapelApi::class)

package stapel.permissions.notifications

import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionProvisional
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusNotDetermined
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNUserNotificationCenter
import stapel.permissions.GrantLimit
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.permissions.platform.isInAppBundle
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// UserNotifications: UNUserNotificationCenter (iOS 10).
internal actual fun notificationsHandler(context: PlatformContext, kind: PermissionKind, provisional: Boolean): PermissionHandler =
    IosPermissionHandler(
        kind,
        // No usage string; the notification centre needs an app bundle (a bare process aborts in it).
        usageKeys = { if (isInAppBundle()) emptyList() else listOf("CFBundleIdentifier") },
        read = { _ ->
            var raw = UNAuthorizationStatusNotDetermined
            awaitSystemCallback { done ->
                UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
                    raw = settings?.authorizationStatus ?: UNAuthorizationStatusNotDetermined
                    done()
                }
            }
            when (raw) {
                UNAuthorizationStatusAuthorized, UNAuthorizationStatusEphemeral -> PermissionStatus.Granted()
                UNAuthorizationStatusDenied -> PermissionStatus.Denied
                // Provisional: delivered quietly; the full prompt can still be shown.
                UNAuthorizationStatusProvisional ->
                    if (provisional) PermissionStatus.Granted(setOf(GrantLimit.Provisional)) else PermissionStatus.CanAsk
                else -> PermissionStatus.CanAsk
            }
        },
        ask = {
            val options = UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge or
                (if (provisional) UNAuthorizationOptionProvisional else 0uL)
            awaitSystemCallback { done ->
                UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(options) { _, _ -> done() }
            }
        },
    )
