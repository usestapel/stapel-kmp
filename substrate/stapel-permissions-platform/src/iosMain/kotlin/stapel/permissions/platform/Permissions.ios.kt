@file:OptIn(InternalStapelApi::class)

package stapel.permissions.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.Foundation.NSBundle
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptState
import stapel.permissions.PermissionPromptStore
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.withinStatusLimit
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import kotlin.coroutines.resume

// The machinery every iOS kind shares. Only Foundation, UIKit and darwin are imported here: each kind's
// framework is imported by its own artifact (stapel-permissions-<kind>), because Kotlin/Native links every
// platform framework a linked klib imports, used or not. Every class referenced by a kind exists on iOS 15
// (the floor): Kotlin/Native imports an Objective-C class as a strong symbol, so a newer class would stop
// the app from loading on older systems even behind a version check.

public actual fun platformPermissionStore(context: PlatformContext, dispatchers: StapelDispatchers): PermissionPromptStore {
    val defaults = NSUserDefaults.standardUserDefaults
    return object : PermissionPromptStore {
        override suspend fun load(): PermissionPromptState = PermissionPromptState.decode(defaults.stringForKey(KEY_STATE))

        override suspend fun save(state: PermissionPromptState) {
            defaults.setObject(state.encode(), KEY_STATE)
        }
    }
}

private const val KEY_STATE = "stapel.permissions.state"

/** The `Info.plist` usage keys of [keys] that the running app's bundle lacks. */
internal fun missingUsageKeys(keys: List<String>): List<String> =
    keys.filter { NSBundle.mainBundle.objectForInfoDictionaryKey(it) == null }

/** True inside an app bundle; a bare test executable has no bundle id (and some frameworks abort without one). */
@InternalStapelApi
public fun isInAppBundle(): Boolean = NSBundle.mainBundle.bundleIdentifier != null

/** The running iOS major version. */
@InternalStapelApi
@OptIn(ExperimentalForeignApi::class)
public fun iosMajorVersion(): Int = NSProcessInfo.processInfo.operatingSystemVersion.useContents { majorVersion.toInt() }

/**
 * An iOS kind: the usage keys iOS requires before it may ask ([usageKeys], all of them; checked
 * before every read and request — iOS terminates an app that asks without its usage string), how the
 * status is read and how the system is asked (once per install).
 */
@InternalStapelApi
public class IosPermissionHandler(
    override val kind: PermissionKind,
    private val usageKeys: () -> List<String>,
    private val read: suspend (previous: SystemAnswer?) -> PermissionStatus,
    private val ask: suspend () -> Unit,
) : PermissionHandler {
    private fun misconfigured(): PermissionStatus.Misconfigured? =
        missingUsageKeys(usageKeys()).takeIf { it.isNotEmpty() }?.let { PermissionStatus.Misconfigured(it) }

    override suspend fun status(previous: SystemAnswer?): PermissionStatus = misconfigured() ?: read(previous)

    private suspend fun readInTime(previous: SystemAnswer?): PermissionStatus = withinStatusLimit { read(previous) }

    override suspend fun request(previous: SystemAnswer?): PermissionRequestResult {
        misconfigured()?.let { return PermissionRequestResult(it, prompted = false) }
        val before = readInTime(previous)
        if (before != PermissionStatus.CanAsk) return PermissionRequestResult(before, prompted = false)
        ask()
        return PermissionRequestResult(readInTime(previous), prompted = true)
    }
}

/** Suspends until the system's completion handler calls `done`. */
@InternalStapelApi
public suspend fun awaitSystemCallback(start: (done: () -> Unit) -> Unit): Unit =
    awaitSystemAnswer { answer -> start { answer(Unit) } }

/**
 * Suspends until the system's completion handler passes its answer, on any thread. Only the first call
 * counts; one after the caller is gone does nothing. No limit of its own: bound a status read with the
 * layer's ([PermissionPlatform][stapel.permissions.PermissionPlatform] does), never a prompt.
 */
@InternalStapelApi
public suspend fun <T> awaitSystemAnswer(start: (answer: (T) -> Unit) -> Unit): T {
    val answered = CompletableDeferred<T>()
    start { answered.complete(it) }
    return answered.await()
}

/** Runs [block] on the main queue. */
@InternalStapelApi
public fun runOnMainQueue(block: () -> Unit) {
    dispatch_async(dispatch_get_main_queue(), block)
}

/**
 * Delegates the system holds weakly, kept until their answer arrives. Touched on the main queue only
 * ([runOnMainQueue]).
 */
@InternalStapelApi
public object IosDelegates {
    private val alive = mutableSetOf<NSObject>()

    /** Keeps [delegate] alive. */
    public fun hold(delegate: NSObject) {
        alive.add(delegate)
    }

    /** Lets [delegate] go. */
    public fun release(delegate: NSObject) {
        alive.remove(delegate)
    }
}

/**
 * The app's page in the Settings app (`UIApplicationOpenSettingsURLString`, iOS 8). The notification
 * page's own URL constant is iOS 16 API — a strongly linked symbol — so it is not used.
 */
internal actual fun platformSettingsOpener(context: PlatformContext): SettingsOpener = SettingsOpener { _ ->
    if (!isInAppBundle()) return@SettingsOpener false
    val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return@SettingsOpener false
    suspendCancellableCoroutine { continuation ->
        runOnMainQueue {
            UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any?>()) { opened -> if (continuation.isActive) continuation.resume(opened) }
        }
    }
}
