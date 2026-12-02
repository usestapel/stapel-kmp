package stapel.permissions.platform

import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionPromptStore
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.UnsupportedReason
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

/**
 * One kind on this platform: how its status is read and how the system is asked. The predefined ones
 * come from [PermissionHandlers]; an app adds its own kinds by implementing this.
 */
public interface PermissionHandler {
    /** The kind it answers. */
    public val kind: PermissionKind

    /** The status now, without prompting ([PermissionPlatform.status]). */
    public suspend fun status(previous: SystemAnswer?): PermissionStatus

    /** Asks the system when it will show a prompt ([PermissionPlatform.request]). */
    public suspend fun request(previous: SystemAnswer?): PermissionRequestResult
}

/**
 * The platform's handler of each predefined kind. Each is a separate function, so an app links only
 * the kinds it names: on iOS an unused handler and its framework classes are dropped from the binary
 * (what keeps, for example, `CBCentralManager` out of an app that never asks for Bluetooth — see
 * MODULE.md for what the linker can and cannot drop).
 */
public object PermissionHandlers {
    /** [PermissionKind.Notifications]. */
    public fun notifications(context: PlatformContext): PermissionHandler = platformNotifications(context, provisional = false)

    /** [PermissionKind.NotificationsProvisional]. */
    public fun notificationsProvisional(context: PlatformContext): PermissionHandler = platformNotifications(context, provisional = true)

    /** [PermissionKind.Microphone]. */
    public fun microphone(context: PlatformContext): PermissionHandler = platformMicrophone(context)

    /** [PermissionKind.Camera]. */
    public fun camera(context: PlatformContext): PermissionHandler = platformCamera(context)

    /** [PermissionKind.PhotosRead]. */
    public fun photosRead(context: PlatformContext): PermissionHandler = platformPhotos(context, addOnly = false)

    /** [PermissionKind.PhotosAdd]. */
    public fun photosAdd(context: PlatformContext): PermissionHandler = platformPhotos(context, addOnly = true)

    /** [PermissionKind.PhotosPick]: no permission anywhere. */
    public fun photosPick(): PermissionHandler = FixedHandler(PermissionKind.PhotosPick, PermissionStatus.Unsupported(UnsupportedReason.NotNeeded))

    /** [PermissionKind.LocationWhenInUse]. */
    public fun locationWhenInUse(context: PlatformContext): PermissionHandler = platformLocation(context, always = false)

    /** [PermissionKind.LocationAlways]. */
    public fun locationAlways(context: PlatformContext): PermissionHandler = platformLocation(context, always = true)

    /** [PermissionKind.Contacts]. */
    public fun contacts(context: PlatformContext): PermissionHandler = platformContacts(context)

    /** [PermissionKind.Calendar]. */
    public fun calendar(context: PlatformContext): PermissionHandler = platformCalendar(context)

    /** [PermissionKind.Bluetooth]. */
    public fun bluetooth(context: PlatformContext): PermissionHandler = platformBluetooth(context)

    /** [PermissionKind.Motion]. */
    public fun motion(context: PlatformContext): PermissionHandler = platformMotion(context)

    /** [PermissionKind.Tracking]. */
    public fun tracking(context: PlatformContext): PermissionHandler = platformTracking(context)

    /**
     * Every predefined kind. Convenient, but on iOS it links every framework of every kind (Contacts,
     * EventKit, CoreBluetooth, CoreMotion, App Tracking Transparency, …): an app should list the kinds
     * it uses instead.
     */
    public fun all(context: PlatformContext): List<PermissionHandler> = listOf(
        notifications(context), notificationsProvisional(context), microphone(context), camera(context),
        photosRead(context), photosAdd(context), photosPick(), locationWhenInUse(context), locationAlways(context),
        contacts(context), calendar(context), bluetooth(context), motion(context), tracking(context),
    )
}

/**
 * The [PermissionPlatform] of this platform over [handlers]; a kind without a handler is
 * [UnsupportedReason.NoSuchPermission]. Create it once, at app start (on Android it watches the
 * application's activities to show the system prompt over the one on screen).
 */
public fun platformPermissions(context: PlatformContext, handlers: List<PermissionHandler>): PermissionPlatform =
    HandlerPermissionPlatform(handlers, platformSettingsOpener(context))

/**
 * The platform's [PermissionPromptStore]: Android `SharedPreferences` (`stapel.permissions`), iOS
 * `NSUserDefaults`, desktop memory (nothing on a desktop JVM needs the refusal memory; cooldowns there
 * last for the process).
 */
public expect fun platformPermissionStore(context: PlatformContext, dispatchers: StapelDispatchers): PermissionPromptStore

internal fun interface SettingsOpener {
    suspend fun open(kind: PermissionKind): Boolean
}

internal class HandlerPermissionPlatform(
    handlers: List<PermissionHandler>,
    private val settings: SettingsOpener,
) : PermissionPlatform {
    private val byKind: Map<PermissionKind, PermissionHandler> = handlers.associateBy { it.kind }

    init {
        require(byKind.size == handlers.size) { "two handlers for one kind: ${handlers.groupBy { it.kind }.filterValues { it.size > 1 }.keys}" }
    }

    override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus =
        byKind[kind]?.status(previous) ?: NO_SUCH

    override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult =
        byKind[kind]?.request(previous) ?: PermissionRequestResult(NO_SUCH, prompted = false)

    override suspend fun openSettings(kind: PermissionKind): Boolean = settings.open(kind)

    private companion object {
        val NO_SUCH = PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission)
    }
}

/** A kind whose answer never changes on this platform. */
internal class FixedHandler(override val kind: PermissionKind, private val fixed: PermissionStatus) : PermissionHandler {
    override suspend fun status(previous: SystemAnswer?): PermissionStatus = fixed

    override suspend fun request(previous: SystemAnswer?): PermissionRequestResult = PermissionRequestResult(fixed, prompted = false)
}

internal expect fun platformNotifications(context: PlatformContext, provisional: Boolean): PermissionHandler

internal expect fun platformMicrophone(context: PlatformContext): PermissionHandler

internal expect fun platformCamera(context: PlatformContext): PermissionHandler

internal expect fun platformPhotos(context: PlatformContext, addOnly: Boolean): PermissionHandler

internal expect fun platformLocation(context: PlatformContext, always: Boolean): PermissionHandler

internal expect fun platformContacts(context: PlatformContext): PermissionHandler

internal expect fun platformCalendar(context: PlatformContext): PermissionHandler

internal expect fun platformBluetooth(context: PlatformContext): PermissionHandler

internal expect fun platformMotion(context: PlatformContext): PermissionHandler

internal expect fun platformTracking(context: PlatformContext): PermissionHandler

internal expect fun platformSettingsOpener(context: PlatformContext): SettingsOpener

/**
 * Android's status of a runtime permission that is not granted. Android tells "the system will ask"
 * from "only the settings help" only through `shouldShowRequestPermissionRationale`, which is false
 * both before the first request and after a refusal for good — so the layer records the system's last
 * answer ([previous]) and only a recorded [SystemAnswer.Final] reads as denied. [rationale] true (the
 * system would ask again, e.g. after the person reset it) wins; null = no activity to ask.
 */
internal fun androidStatus(rationale: Boolean?, previous: SystemAnswer?): PermissionStatus =
    if (previous == SystemAnswer.Final && rationale != true) PermissionStatus.Denied else PermissionStatus.CanAsk

/**
 * Android's answer right after its prompt was shown and the permission is still not granted:
 * [rationaleAfter] true is a first refusal (the system will ask again); false after an earlier
 * refusal is final; false on the very first prompt is the prompt dismissed without a choice (the
 * system will ask again), because a real first refusal sets the rationale flag.
 */
internal fun androidAnswer(rationaleAfter: Boolean, previous: SystemAnswer?): PermissionStatus =
    if (rationaleAfter || previous == null) PermissionStatus.CanAsk else PermissionStatus.Denied
