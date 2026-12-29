@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPlatform
import stapel.permissions.PermissionPromptStore
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.UnsupportedReason
import stapel.permissions.withinStatusLimit
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers

/**
 * One kind on this platform: how its status is read and how the system is asked. A [PlatformPermissionKind]
 * brings its own; an app implements this for a kind of its own or to override a predefined one.
 */
public interface PermissionHandler {
    /** The kind it answers. */
    public val kind: PermissionKind

    /** The status now, without prompting ([PermissionPlatform.status]). It may simply wait: the platform bounds the wait. */
    public suspend fun status(previous: SystemAnswer?): PermissionStatus

    /** Asks the system when it will show a prompt ([PermissionPlatform.request]). */
    public suspend fun request(previous: SystemAnswer?): PermissionRequestResult
}

/**
 * A kind that carries its own platform handler. The predefined kinds are this, each declared by its
 * per-kind artifact (`stapel-permissions-camera` → `PermissionKind.Camera`, …): naming a kind links the
 * artifact that answers it, and on iOS only that artifact's framework. An app may declare its own the
 * same way. Equal to any [PermissionKind] with the same [id].
 */
public abstract class PlatformPermissionKind(id: String) : PermissionKind(id) {
    /** This kind's handler on the running platform; called once per [platformPermissions] instance. */
    public abstract fun handler(context: PlatformContext): PermissionHandler
}

/** The system photo picker: no permission on any platform (Android photo picker, iOS `PHPicker`). */
private object PhotosPickKind : PlatformPermissionKind("photos.pick") {
    override fun handler(context: PlatformContext): PermissionHandler =
        FixedPermissionHandler(this, PermissionStatus.Unsupported(UnsupportedReason.NotNeeded))
}

/**
 * Picking photos through the system picker: no permission on any platform (Android photo picker, iOS
 * `PHPicker`), so no framework either. Declared so a feature does not ask for `PhotosRead` by mistake.
 */
public val PermissionKind.Companion.PhotosPick: PlatformPermissionKind get() = PhotosPickKind

/**
 * The [PermissionPlatform] of this platform. A [PlatformPermissionKind] is answered by its own handler
 * (created on first use, then kept); [handlers] answer the app's own kinds and override a predefined
 * kind's handler. Any other kind is [UnsupportedReason.NoSuchPermission]. Create it once, at app start
 * (on Android it watches the application's activities to show the system prompt over the one on screen).
 */
public fun platformPermissions(context: PlatformContext, handlers: List<PermissionHandler> = emptyList()): PermissionPlatform =
    HandlerPermissionPlatform(context, handlers, platformSettingsOpener(context))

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
    private val context: PlatformContext,
    handlers: List<PermissionHandler>,
    private val settings: SettingsOpener,
) : PermissionPlatform {
    private val explicit: Map<PermissionKind, PermissionHandler> = handlers.associateBy { it.kind }
    private val lock = Mutex()
    private val own = mutableMapOf<String, PermissionHandler>()

    init {
        require(explicit.size == handlers.size) { "two handlers for one kind: ${handlers.groupBy { it.kind }.filterValues { it.size > 1 }.keys}" }
    }

    private suspend fun handler(kind: PermissionKind): PermissionHandler? {
        explicit[kind]?.let { return it }
        if (kind !is PlatformPermissionKind) return null
        return lock.withLock { own.getOrPut(kind.id) { kind.handler(context) } }
    }

    override suspend fun status(kind: PermissionKind, previous: SystemAnswer?): PermissionStatus =
        handler(kind)?.let { withinStatusLimit { it.status(previous) } } ?: NO_SUCH

    override suspend fun request(kind: PermissionKind, previous: SystemAnswer?): PermissionRequestResult =
        handler(kind)?.request(previous) ?: PermissionRequestResult(NO_SUCH, prompted = false)

    override suspend fun openSettings(kind: PermissionKind): Boolean = settings.open(kind)

    private companion object {
        val NO_SUCH = PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission)
    }
}

/** A kind whose answer never changes on this platform; for the kind artifacts. */
@InternalStapelApi
public class FixedPermissionHandler(override val kind: PermissionKind, private val fixed: PermissionStatus) : PermissionHandler {
    override suspend fun status(previous: SystemAnswer?): PermissionStatus = fixed

    override suspend fun request(previous: SystemAnswer?): PermissionRequestResult = PermissionRequestResult(fixed, prompted = false)
}

/** The ids of the notification kinds, whose settings page differs on Android and the desktop. */
internal fun isNotifications(kind: PermissionKind): Boolean = kind.id == "notifications" || kind.id == "notifications.provisional"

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
