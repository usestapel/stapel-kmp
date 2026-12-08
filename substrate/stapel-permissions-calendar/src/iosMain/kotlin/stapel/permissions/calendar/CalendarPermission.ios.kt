@file:OptIn(InternalStapelApi::class)

package stapel.permissions.calendar

import platform.EventKit.EKAuthorizationStatusDenied
import platform.EventKit.EKAuthorizationStatusFullAccess
import platform.EventKit.EKAuthorizationStatusRestricted
import platform.EventKit.EKAuthorizationStatusWriteOnly
import platform.EventKit.EKEntityType
import platform.EventKit.EKEventStore
import stapel.permissions.GrantLimit
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.permissions.platform.iosMajorVersion
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// EventKit: EKEventStore (iOS 4). iOS 17's requestFullAccessToEventsWithCompletion: is a method, dispatched
// by selector, called only behind the OS version check; the write-only status is a plain enum value.
internal actual fun calendarHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler = IosPermissionHandler(
    kind,
    // iOS 17 asks with the full-access string; older systems with the original one.
    usageKeys = { listOf(if (iosMajorVersion() >= 17) "NSCalendarsFullAccessUsageDescription" else "NSCalendarsUsageDescription") },
    read = { _ ->
        when (EKEventStore.authorizationStatusForEntityType(EKEntityType.EKEntityTypeEvent)) {
            EKAuthorizationStatusFullAccess -> PermissionStatus.Granted()
            EKAuthorizationStatusWriteOnly -> PermissionStatus.Granted(setOf(GrantLimit.WriteOnly))
            EKAuthorizationStatusDenied -> PermissionStatus.Denied
            EKAuthorizationStatusRestricted -> PermissionStatus.Restricted
            else -> PermissionStatus.CanAsk
        }
    },
    ask = {
        val store = EKEventStore()
        awaitSystemCallback { done ->
            if (iosMajorVersion() >= 17) {
                store.requestFullAccessToEventsWithCompletion { _, _ -> done() }
            } else {
                @Suppress("DEPRECATION")
                store.requestAccessToEntityType(EKEntityType.EKEntityTypeEvent) { _, _ -> done() }
            }
        }
    },
)
