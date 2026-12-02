package stapel.permissions.platform

import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptStore
import stapel.permissions.PermissionStatus
import stapel.permissions.UnsupportedReason
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

// The desktop JVM has no runtime permission API. macOS (and Windows) gate the microphone and the
// camera per hosting application: the OS asks on first use and, until allowed, delivers silence or
// black frames; the JDK can neither read nor request that state, so those two are Undetectable. Every
// other kind has no counterpart a JVM app could use.

public actual fun platformPermissionStore(context: PlatformContext, dispatchers: StapelDispatchers): PermissionPromptStore =
    InMemoryPermissionPromptStore()

private fun none(kind: PermissionKind) = FixedHandler(kind, PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission))

private fun gated(kind: PermissionKind) = FixedHandler(kind, desktopCaptureStatus(System.getProperty("os.name").orEmpty()))

/** macOS and Windows gate capture devices without a JVM API: undetectable; elsewhere no permission exists. */
internal fun desktopCaptureStatus(osName: String): PermissionStatus = PermissionStatus.Unsupported(
    if (osFamily(osName) == null) UnsupportedReason.NotNeeded else UnsupportedReason.Undetectable,
)

internal actual fun platformNotifications(context: PlatformContext, provisional: Boolean): PermissionHandler =
    none(if (provisional) PermissionKind.NotificationsProvisional else PermissionKind.Notifications)

internal actual fun platformMicrophone(context: PlatformContext): PermissionHandler = gated(PermissionKind.Microphone)

internal actual fun platformCamera(context: PlatformContext): PermissionHandler = gated(PermissionKind.Camera)

internal actual fun platformPhotos(context: PlatformContext, addOnly: Boolean): PermissionHandler =
    none(if (addOnly) PermissionKind.PhotosAdd else PermissionKind.PhotosRead)

internal actual fun platformLocation(context: PlatformContext, always: Boolean): PermissionHandler =
    none(if (always) PermissionKind.LocationAlways else PermissionKind.LocationWhenInUse)

internal actual fun platformContacts(context: PlatformContext): PermissionHandler = none(PermissionKind.Contacts)

internal actual fun platformCalendar(context: PlatformContext): PermissionHandler = none(PermissionKind.Calendar)

internal actual fun platformBluetooth(context: PlatformContext): PermissionHandler = none(PermissionKind.Bluetooth)

internal actual fun platformMotion(context: PlatformContext): PermissionHandler = none(PermissionKind.Motion)

internal actual fun platformTracking(context: PlatformContext): PermissionHandler = none(PermissionKind.Tracking)

internal actual fun platformSettingsOpener(context: PlatformContext): SettingsOpener = SettingsOpener { kind ->
    val command = desktopSettingsCommand(System.getProperty("os.name").orEmpty(), kind) ?: return@SettingsOpener false
    try {
        ProcessBuilder(command).inheritIO().start()
        true
    } catch (e: java.io.IOException) {
        false
    }
}

private enum class OsFamily { Mac, Windows }

private fun osFamily(osName: String): OsFamily? = when {
    osName.startsWith("Mac", ignoreCase = true) -> OsFamily.Mac
    osName.startsWith("Windows", ignoreCase = true) -> OsFamily.Windows
    else -> null
}

/**
 * The documented settings URL of [kind] on the desktop OS named [osName], as the command that opens
 * it: macOS `x-apple.systempreferences:` privacy panes through `open`, Windows `ms-settings:` pages
 * through `cmd /c start`. Null where none exists (Linux desktops have no common settings URL).
 */
internal fun desktopSettingsCommand(osName: String, kind: PermissionKind): List<String>? {
    val family = osFamily(osName) ?: return null
    val url = when (family) {
        OsFamily.Mac -> when (kind) {
            PermissionKind.Microphone -> "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone"
            PermissionKind.Camera -> "x-apple.systempreferences:com.apple.preference.security?Privacy_Camera"
            PermissionKind.LocationWhenInUse, PermissionKind.LocationAlways -> "x-apple.systempreferences:com.apple.preference.security?Privacy_LocationServices"
            PermissionKind.Notifications, PermissionKind.NotificationsProvisional -> "x-apple.systempreferences:com.apple.preference.notifications"
            else -> "x-apple.systempreferences:com.apple.preference.security?Privacy"
        }
        OsFamily.Windows -> when (kind) {
            PermissionKind.Microphone -> "ms-settings:privacy-microphone"
            PermissionKind.Camera -> "ms-settings:privacy-webcam"
            PermissionKind.LocationWhenInUse, PermissionKind.LocationAlways -> "ms-settings:privacy-location"
            PermissionKind.Notifications, PermissionKind.NotificationsProvisional -> "ms-settings:notifications"
            else -> "ms-settings:privacy"
        }
    }
    return when (family) {
        OsFamily.Mac -> listOf("open", url)
        OsFamily.Windows -> listOf("cmd", "/c", "start", "", url)
    }
}
