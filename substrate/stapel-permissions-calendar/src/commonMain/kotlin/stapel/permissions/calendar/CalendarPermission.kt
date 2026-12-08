package stapel.permissions.calendar

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object CalendarKind : PlatformPermissionKind("calendar") {
    override fun handler(context: PlatformContext): PermissionHandler = calendarHandler(context, this)
}

/**
 * Calendar events. Android `READ_CALENDAR`; iOS `EKEventStore` (write-only →
 * `GrantLimit.WriteOnly`).
 */
public val PermissionKind.Companion.Calendar: PlatformPermissionKind get() = CalendarKind

internal expect fun calendarHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler
