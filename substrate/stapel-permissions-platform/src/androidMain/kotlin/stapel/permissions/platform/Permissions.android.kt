@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import android.Manifest
import android.app.NotificationManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import kotlinx.coroutines.withContext
import stapel.permissions.GrantLimit
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptState
import stapel.permissions.PermissionPromptStore
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.UnsupportedReason
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import stapel.runtime.application

public actual fun platformPermissionStore(context: PlatformContext, dispatchers: StapelDispatchers): PermissionPromptStore {
    val prefs = context.application.getSharedPreferences("stapel.permissions", Context.MODE_PRIVATE)
    return object : PermissionPromptStore {
        override suspend fun load(): PermissionPromptState = withContext(dispatchers.io) {
            PermissionPromptState.decode(prefs.getString(KEY_STATE, null))
        }

        override suspend fun save(state: PermissionPromptState) {
            withContext(dispatchers.io) { prefs.edit().putString(KEY_STATE, state.encode()).commit() }
        }
    }
}

private const val KEY_STATE = "state"

private fun requests(context: PlatformContext) = AndroidPermissionRequests.forApplication(context.application)

/**
 * A runtime permission group: [candidates] (for the running API level) are asked when the manifest
 * declares them; at least one of [required] must be declared or the kind is misconfigured; [grant]
 * turns the granted subset into a grant (null = not granted). No candidate on this API level = no
 * permission needed.
 */
internal class RuntimeHandler(
    override val kind: PermissionKind,
    private val requests: AndroidPermissionRequests,
    private val candidates: (sdk: Int) -> List<String>,
    private val required: (sdk: Int) -> List<String>,
    private val grant: (granted: Set<String>, declared: Set<String>) -> PermissionStatus.Granted?,
) : PermissionHandler {
    private sealed interface Reading {
        data class Final(val status: PermissionStatus) : Reading

        data class Ask(val declared: List<String>) : Reading
    }

    private fun read(): Reading {
        val sdk = requests.sdk
        val all = candidates(sdk)
        if (all.isEmpty()) return Reading.Final(PermissionStatus.Unsupported(UnsupportedReason.NotNeeded))
        val manifest = requests.declared()
        val need = required(sdk)
        if (need.none { it in manifest }) return Reading.Final(PermissionStatus.Misconfigured(need))
        val declared = all.filter { it in manifest }
        grant(declared.filter { requests.granted(it) }.toSet(), declared.toSet())?.let { return Reading.Final(it) }
        return Reading.Ask(declared)
    }

    override suspend fun status(previous: SystemAnswer?): PermissionStatus = when (val r = read()) {
        is Reading.Final -> r.status
        is Reading.Ask -> androidStatus(requests.rationale(r.declared), previous)
    }

    override suspend fun request(previous: SystemAnswer?): PermissionRequestResult {
        val reading = read()
        if (reading !is Reading.Ask) return PermissionRequestResult((reading as Reading.Final).status, prompted = false)
        val before = androidStatus(requests.rationale(reading.declared), previous)
        if (before != PermissionStatus.CanAsk) return PermissionRequestResult(before, prompted = false)
        val answer = requests.request(reading.declared) ?: return PermissionRequestResult(before, prompted = false)
        val after = read()
        if (after is Reading.Final) return PermissionRequestResult(after.status, prompted = true)
        return PermissionRequestResult(androidAnswer(answer.values.any { it }, previous), prompted = true)
    }
}

private fun single(permission: String): (Set<String>, Set<String>) -> PermissionStatus.Granted? =
    { granted, _ -> if (permission in granted) PermissionStatus.Granted() else null }

/**
 * Notifications. Android 13+: `POST_NOTIFICATIONS`, and the app's notification switch must be on
 * (granted but switched off in the settings reads denied: only the settings help). Below 13 there is
 * no prompt: the switch alone answers granted or denied.
 */
internal class NotificationsHandler(
    override val kind: PermissionKind,
    private val requests: AndroidPermissionRequests,
) : PermissionHandler {
    private val manager get() = requests.app.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private val runtime = RuntimeHandler(
        kind, requests,
        candidates = { sdk -> if (sdk >= 33) listOf(POST_NOTIFICATIONS) else emptyList() },
        required = { listOf(POST_NOTIFICATIONS) },
        grant = single(POST_NOTIFICATIONS),
    )

    private fun switchedOff(status: PermissionStatus): PermissionStatus =
        if (status is PermissionStatus.Granted && !manager.areNotificationsEnabled()) PermissionStatus.Denied else status

    override suspend fun status(previous: SystemAnswer?): PermissionStatus {
        if (requests.sdk < 33) return if (manager.areNotificationsEnabled()) PermissionStatus.Granted() else PermissionStatus.Denied
        return switchedOff(runtime.status(previous))
    }

    override suspend fun request(previous: SystemAnswer?): PermissionRequestResult {
        if (requests.sdk < 33) return PermissionRequestResult(status(previous), prompted = false)
        val result = runtime.request(previous)
        return result.copy(status = switchedOff(result.status))
    }

    private companion object {
        const val POST_NOTIFICATIONS = "android.permission.POST_NOTIFICATIONS"
    }
}

/**
 * Location in the background: Android 10+ asks `ACCESS_BACKGROUND_LOCATION` only after a foreground
 * grant (Android 11+ sends the person to the settings page for "allow all the time"); below 10 it is
 * the foreground grant.
 */
internal class BackgroundLocationHandler(
    override val kind: PermissionKind,
    private val requests: AndroidPermissionRequests,
    private val foreground: RuntimeHandler,
) : PermissionHandler {
    private val background = RuntimeHandler(
        kind, requests,
        candidates = { sdk -> if (sdk >= 29) listOf(BACKGROUND) else emptyList() },
        required = { listOf(BACKGROUND) },
        grant = single(BACKGROUND),
    )

    private suspend fun combine(fg: PermissionStatus, bg: PermissionStatus): PermissionStatus = when {
        fg !is PermissionStatus.Granted -> fg
        bg is PermissionStatus.Unsupported -> fg
        bg is PermissionStatus.Granted -> fg
        else -> bg
    }

    override suspend fun status(previous: SystemAnswer?): PermissionStatus {
        val bg = background.status(previous)
        if (bg is PermissionStatus.Misconfigured) return bg
        // The foreground half is asked through this kind too, so its refusal is this kind's [previous].
        return combine(foreground.status(previous), bg)
    }

    override suspend fun request(previous: SystemAnswer?): PermissionRequestResult {
        val bg = background.status(previous)
        if (bg is PermissionStatus.Misconfigured) return PermissionRequestResult(bg, prompted = false)
        val fg = foreground.status(previous)
        if (fg !is PermissionStatus.Granted) {
            val first = foreground.request(previous)
            if (first.status !is PermissionStatus.Granted) return first
        }
        if (bg is PermissionStatus.Unsupported) return PermissionRequestResult(foreground.status(null), prompted = true)
        val second = background.request(previous)
        return second.copy(status = combine(foreground.status(null), second.status))
    }

    private companion object {
        const val BACKGROUND = "android.permission.ACCESS_BACKGROUND_LOCATION"
    }
}

private const val FINE = Manifest.permission.ACCESS_FINE_LOCATION
private const val COARSE = Manifest.permission.ACCESS_COARSE_LOCATION

private fun foregroundLocation(kind: PermissionKind, requests: AndroidPermissionRequests) = RuntimeHandler(
    kind, requests,
    candidates = { listOf(FINE, COARSE) },
    required = { listOf(FINE, COARSE) },
    grant = { granted, _ ->
        when {
            FINE in granted -> PermissionStatus.Granted()
            COARSE in granted -> PermissionStatus.Granted(setOf(GrantLimit.Approximate))
            else -> null
        }
    },
)

/**
 * The Android handler of each predefined kind, for the per-kind artifacts (whose `androidMain` delegates
 * here). The `kind` argument is the artifact's kind object; the handler answers it.
 */
@InternalStapelApi
public object AndroidPermissionHandlers {
    /** Notifications (`POST_NOTIFICATIONS` on 13+, the app's notification switch); provisional reads the same. */
    public fun notifications(context: PlatformContext, kind: PermissionKind): PermissionHandler = NotificationsHandler(kind, requests(context))

    /** `RECORD_AUDIO`. */
    public fun microphone(context: PlatformContext, kind: PermissionKind): PermissionHandler = RuntimeHandler(
        kind, requests(context),
        candidates = { listOf(Manifest.permission.RECORD_AUDIO) },
        required = { listOf(Manifest.permission.RECORD_AUDIO) },
        grant = single(Manifest.permission.RECORD_AUDIO),
    )

    /** `CAMERA`. */
    public fun camera(context: PlatformContext, kind: PermissionKind): PermissionHandler = RuntimeHandler(
        kind, requests(context),
        candidates = { listOf(Manifest.permission.CAMERA) },
        required = { listOf(Manifest.permission.CAMERA) },
        grant = single(Manifest.permission.CAMERA),
    )

    /** Reading photos and videos: 13+ `READ_MEDIA_*` (14+ partial selection), below `READ_EXTERNAL_STORAGE`. */
    public fun photosRead(context: PlatformContext, kind: PermissionKind): PermissionHandler = RuntimeHandler(
        kind, requests(context),
        candidates = { sdk ->
            when {
                sdk >= 34 -> listOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO, READ_MEDIA_VISUAL_USER_SELECTED)
                sdk >= 33 -> listOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO)
                else -> listOf(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
        },
        required = { sdk -> if (sdk >= 33) listOf(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO) else listOf(Manifest.permission.READ_EXTERNAL_STORAGE) },
        grant = { granted, _ ->
            when {
                READ_MEDIA_IMAGES in granted || READ_MEDIA_VIDEO in granted || Manifest.permission.READ_EXTERNAL_STORAGE in granted ->
                    PermissionStatus.Granted()
                READ_MEDIA_VISUAL_USER_SELECTED in granted -> PermissionStatus.Granted(setOf(GrantLimit.LimitedSelection))
                else -> null
            }
        },
    )

    /** Adding photos: ≤9 `WRITE_EXTERNAL_STORAGE`, 10+ nothing. */
    public fun photosAdd(context: PlatformContext, kind: PermissionKind): PermissionHandler = RuntimeHandler(
        kind, requests(context),
        // Android 10+ adds to MediaStore without a permission.
        candidates = { sdk -> if (sdk >= 29) emptyList() else listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE) },
        required = { listOf(Manifest.permission.WRITE_EXTERNAL_STORAGE) },
        grant = single(Manifest.permission.WRITE_EXTERNAL_STORAGE),
    )

    /** Location while in use: fine and/or coarse (coarse only → approximate). */
    public fun locationWhenInUse(context: PlatformContext, kind: PermissionKind): PermissionHandler = foregroundLocation(kind, requests(context))

    /** Location in the background: the foreground grant first, then `ACCESS_BACKGROUND_LOCATION` (10+). */
    public fun locationAlways(context: PlatformContext, kind: PermissionKind): PermissionHandler {
        val requests = requests(context)
        return BackgroundLocationHandler(kind, requests, foregroundLocation(kind, requests))
    }

    /** `READ_CONTACTS` (+ `WRITE_CONTACTS` when declared). */
    public fun contacts(context: PlatformContext, kind: PermissionKind): PermissionHandler = RuntimeHandler(
        kind, requests(context),
        candidates = { listOf(Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS) },
        required = { listOf(Manifest.permission.READ_CONTACTS) },
        grant = single(Manifest.permission.READ_CONTACTS),
    )

    /** `READ_CALENDAR` and/or `WRITE_CALENDAR` (write only → write-only grant). */
    public fun calendar(context: PlatformContext, kind: PermissionKind): PermissionHandler = RuntimeHandler(
        kind, requests(context),
        candidates = { listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR) },
        required = { listOf(Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR) },
        grant = { granted, _ ->
            when {
                Manifest.permission.READ_CALENDAR in granted -> PermissionStatus.Granted()
                Manifest.permission.WRITE_CALENDAR in granted -> PermissionStatus.Granted(setOf(GrantLimit.WriteOnly))
                else -> null
            }
        },
    )

    /** 12+ the declared `BLUETOOTH_CONNECT` / `_SCAN` / `_ADVERTISE`; below install-time. */
    public fun bluetooth(context: PlatformContext, kind: PermissionKind): PermissionHandler = RuntimeHandler(
        kind, requests(context),
        // Below Android 12 Bluetooth is an install-time permission (scanning also needs location: ask that kind).
        candidates = { sdk -> if (sdk >= 31) listOf(BLUETOOTH_CONNECT, BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE) else emptyList() },
        required = { listOf(BLUETOOTH_CONNECT, BLUETOOTH_SCAN, BLUETOOTH_ADVERTISE) },
        grant = { granted, declared -> if (declared.isNotEmpty() && granted.containsAll(declared)) PermissionStatus.Granted() else null },
    )

    /** 10+ `ACTIVITY_RECOGNITION`; below none. */
    public fun motion(context: PlatformContext, kind: PermissionKind): PermissionHandler = RuntimeHandler(
        kind, requests(context),
        candidates = { sdk -> if (sdk >= 29) listOf(ACTIVITY_RECOGNITION) else emptyList() },
        required = { listOf(ACTIVITY_RECOGNITION) },
        grant = single(ACTIVITY_RECOGNITION),
    )

    /** No runtime permission on Android. */
    public fun tracking(kind: PermissionKind): PermissionHandler =
        FixedPermissionHandler(kind, PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission))
}

private const val READ_MEDIA_IMAGES = "android.permission.READ_MEDIA_IMAGES"
private const val READ_MEDIA_VIDEO = "android.permission.READ_MEDIA_VIDEO"
private const val READ_MEDIA_VISUAL_USER_SELECTED = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED"
private const val BLUETOOTH_CONNECT = "android.permission.BLUETOOTH_CONNECT"
private const val BLUETOOTH_SCAN = "android.permission.BLUETOOTH_SCAN"
private const val BLUETOOTH_ADVERTISE = "android.permission.BLUETOOTH_ADVERTISE"
private const val ACTIVITY_RECOGNITION = "android.permission.ACTIVITY_RECOGNITION"

/**
 * The app's page in the system settings (`ACTION_APPLICATION_DETAILS_SETTINGS`); for notifications on
 * Android 8+ the app's notification page (`ACTION_APP_NOTIFICATION_SETTINGS`).
 */
internal actual fun platformSettingsOpener(context: PlatformContext): SettingsOpener {
    // Created with the platform, before the first activity resumes: the prompt is started from the resumed one.
    // A context made without an application (a common test's) has no activities to watch.
    try {
        requests(context)
    } catch (e: IllegalStateException) {
        return SettingsOpener { false }
    }
    return SettingsOpener { kind -> openSettings(context, kind) }
}

private fun openSettings(context: PlatformContext, kind: PermissionKind): Boolean {
    val app = context.application
    val notifications = isNotifications(kind)
    val intent = if (notifications && android.os.Build.VERSION.SDK_INT >= 26) {
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, app.packageName)
    } else {
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", app.packageName, null))
    }
    return try {
        app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (e: ActivityNotFoundException) {
        false
    }
}
