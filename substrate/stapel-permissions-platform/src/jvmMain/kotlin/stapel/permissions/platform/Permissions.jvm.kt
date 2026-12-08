@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import stapel.permissions.InMemoryPermissionPromptStore
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptStore
import stapel.permissions.PermissionStatus
import stapel.permissions.UnsupportedReason
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

// The desktop JVM has no runtime permission API. macOS (and Windows) gate the microphone and the
// camera per hosting application: the OS asks on first use and, until allowed, delivers silence or
// black frames; the JDK can neither read nor request that state, so those two are Undetectable. Every
// other kind has no counterpart a JVM app could use.

public actual fun platformPermissionStore(context: PlatformContext, dispatchers: StapelDispatchers): PermissionPromptStore =
    InMemoryPermissionPromptStore()

/** The desktop JVM's handlers, for the per-kind artifacts (whose `jvmMain` delegates here). */
@InternalStapelApi
public object DesktopPermissionHandlers {
    /** A kind with no counterpart a JVM app could use: [UnsupportedReason.NoSuchPermission]. */
    public fun unsupported(kind: PermissionKind): PermissionHandler =
        FixedPermissionHandler(kind, PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission))

    /** A capture device (microphone, camera): undetectable where the OS gates it, else not needed. */
    public fun captureDevice(kind: PermissionKind): PermissionHandler =
        FixedPermissionHandler(kind, desktopCaptureStatus(System.getProperty("os.name").orEmpty()))
}

/** macOS and Windows gate capture devices without a JVM API: undetectable; elsewhere no permission exists. */
internal fun desktopCaptureStatus(osName: String): PermissionStatus = PermissionStatus.Unsupported(
    if (osFamily(osName) == null) UnsupportedReason.NotNeeded else UnsupportedReason.Undetectable,
)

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
        OsFamily.Mac -> when (kind.id) {
            "microphone" -> "x-apple.systempreferences:com.apple.preference.security?Privacy_Microphone"
            "camera" -> "x-apple.systempreferences:com.apple.preference.security?Privacy_Camera"
            "location.when_in_use", "location.always" -> "x-apple.systempreferences:com.apple.preference.security?Privacy_LocationServices"
            "notifications", "notifications.provisional" -> "x-apple.systempreferences:com.apple.preference.notifications"
            else -> "x-apple.systempreferences:com.apple.preference.security?Privacy"
        }
        OsFamily.Windows -> when (kind.id) {
            "microphone" -> "ms-settings:privacy-microphone"
            "camera" -> "ms-settings:privacy-webcam"
            "location.when_in_use", "location.always" -> "ms-settings:privacy-location"
            "notifications", "notifications.provisional" -> "ms-settings:notifications"
            else -> "ms-settings:privacy"
        }
    }
    return when (family) {
        OsFamily.Mac -> listOf("open", url)
        OsFamily.Windows -> listOf("cmd", "/c", "start", "", url)
    }
}
