@file:OptIn(InternalStapelApi::class)

package stapel.permissions.notifications

import platform.UserNotifications.UNAuthorizationOptionAlert
import platform.UserNotifications.UNAuthorizationOptionBadge
import platform.UserNotifications.UNAuthorizationOptionProvisional
import platform.UserNotifications.UNAuthorizationOptionSound
import platform.UserNotifications.UNAuthorizationStatus
import platform.UserNotifications.UNAuthorizationStatusAuthorized
import platform.UserNotifications.UNAuthorizationStatusDenied
import platform.UserNotifications.UNAuthorizationStatusEphemeral
import platform.UserNotifications.UNAuthorizationStatusProvisional
import platform.UserNotifications.UNUserNotificationCenter
import stapel.permissions.GrantLimit
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemAnswer
import stapel.permissions.platform.isInAppBundle
import stapel.permissions.withinStatusLimit
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// UserNotifications: UNUserNotificationCenter (iOS 10).
internal actual fun notificationsHandler(context: PlatformContext, kind: PermissionKind, provisional: Boolean): PermissionHandler =
    IosNotificationsHandler(kind, provisional, SystemNotificationCentre)

/** The notification centre's two calls: the seam a test replaces with a system that answers late, twice or never. */
internal interface NotificationCentre {
    /** The centre aborts a process without an app bundle. */
    val inApp: Boolean

    /** `getNotificationSettings`; null when it answered without settings. */
    fun status(answer: (UNAuthorizationStatus?) -> Unit)

    /** `requestAuthorization`: the prompt, when iOS shows one. Null = it failed. */
    fun ask(options: ULong, answer: (granted: Boolean?) -> Unit)
}

private object SystemNotificationCentre : NotificationCentre {
    override val inApp: Boolean get() = isInAppBundle()

    override fun status(answer: (UNAuthorizationStatus?) -> Unit) =
        UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { answer(it?.authorizationStatus) }

    override fun ask(options: ULong, answer: (granted: Boolean?) -> Unit) =
        UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(options) { granted, error ->
            answer(if (error == null) granted else null)
        }
}

/**
 * Notifications on iOS: the one kind whose status iOS answers through a callback, which may never come.
 * No usage string is needed, only an app bundle.
 */
internal class IosNotificationsHandler(
    override val kind: PermissionKind,
    private val provisional: Boolean,
    private val centre: NotificationCentre,
) : PermissionHandler {
    private val granted get() = PermissionStatus.Granted(if (provisional) setOf(GrantLimit.Provisional) else emptySet())

    override suspend fun status(previous: SystemAnswer?): PermissionStatus {
        if (!centre.inApp) return NO_BUNDLE
        return when (awaitSystemAnswer { centre.status(it) }) {
            null -> PermissionStatus.Unknown
            UNAuthorizationStatusAuthorized, UNAuthorizationStatusEphemeral -> PermissionStatus.Granted()
            UNAuthorizationStatusDenied -> PermissionStatus.Denied
            // Provisional: delivered quietly; the full prompt can still be shown.
            UNAuthorizationStatusProvisional -> if (provisional) granted else PermissionStatus.CanAsk
            else -> PermissionStatus.CanAsk
        }
    }

    override suspend fun request(previous: SystemAnswer?): PermissionRequestResult {
        val before = withinStatusLimit { status(previous) }
        // A silent centre is not asked for a prompt: that wait has no limit.
        if (before != PermissionStatus.CanAsk) return PermissionRequestResult(before, prompted = false)
        val options = UNAuthorizationOptionAlert or UNAuthorizationOptionSound or UNAuthorizationOptionBadge or
            (if (provisional) UNAuthorizationOptionProvisional else 0uL)
        val answer = awaitSystemAnswer { centre.ask(options, it) }
        val after = withinStatusLimit { status(previous) }
        // The person has answered: when the centre is silent now, that answer stands.
        val status = if (after != PermissionStatus.Unknown || answer == null) after else if (answer) granted else PermissionStatus.Denied
        return PermissionRequestResult(status, prompted = true)
    }

    private companion object {
        val NO_BUNDLE = PermissionStatus.Misconfigured(listOf("CFBundleIdentifier"))
    }
}
