package stapel.permissions.platform

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.useContents
import kotlinx.coroutines.suspendCancellableCoroutine
import platform.AVFAudio.AVAudioSession
import platform.AVFAudio.AVAudioSessionRecordPermissionDenied
import platform.AVFAudio.AVAudioSessionRecordPermissionGranted
import platform.AVFoundation.AVAuthorizationStatusAuthorized
import platform.AVFoundation.AVAuthorizationStatusDenied
import platform.AVFoundation.AVAuthorizationStatusRestricted
import platform.AVFoundation.AVCaptureDevice
import platform.AVFoundation.AVMediaTypeVideo
import platform.AVFoundation.authorizationStatusForMediaType
import platform.AVFoundation.requestAccessForMediaType
import platform.AppTrackingTransparency.ATTrackingManager
import platform.AppTrackingTransparency.ATTrackingManagerAuthorizationStatusAuthorized
import platform.AppTrackingTransparency.ATTrackingManagerAuthorizationStatusDenied
import platform.AppTrackingTransparency.ATTrackingManagerAuthorizationStatusRestricted
import platform.Contacts.CNAuthorizationStatusAuthorized
import platform.Contacts.CNAuthorizationStatusDenied
import platform.Contacts.CNAuthorizationStatusLimited
import platform.Contacts.CNAuthorizationStatusRestricted
import platform.Contacts.CNContactStore
import platform.Contacts.CNEntityType
import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerOptionShowPowerAlertKey
import platform.CoreBluetooth.CBManager
import platform.CoreBluetooth.CBManagerAuthorizationAllowedAlways
import platform.CoreBluetooth.CBManagerAuthorizationDenied
import platform.CoreBluetooth.CBManagerAuthorizationNotDetermined
import platform.CoreBluetooth.CBManagerAuthorizationRestricted
import platform.CoreLocation.CLAccuracyAuthorization
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusDenied
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLAuthorizationStatusRestricted
import platform.CoreMotion.CMAuthorizationStatusAuthorized
import platform.CoreMotion.CMAuthorizationStatusDenied
import platform.CoreMotion.CMAuthorizationStatusRestricted
import platform.CoreMotion.CMMotionActivityManager
import platform.EventKit.EKAuthorizationStatusDenied
import platform.EventKit.EKAuthorizationStatusFullAccess
import platform.EventKit.EKAuthorizationStatusRestricted
import platform.EventKit.EKAuthorizationStatusWriteOnly
import platform.EventKit.EKEntityType
import platform.EventKit.EKEventStore
import platform.Foundation.NSBundle
import platform.Foundation.NSDate
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSProcessInfo
import platform.Foundation.NSURL
import platform.Foundation.NSUserDefaults
import platform.Photos.PHAccessLevelAddOnly
import platform.Photos.PHAccessLevelReadWrite
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusDenied
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHAuthorizationStatusRestricted
import platform.Photos.PHPhotoLibrary
import platform.UIKit.UIApplication
import platform.UIKit.UIApplicationOpenSettingsURLString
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
import platform.darwin.NSObject
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue
import stapel.permissions.GrantLimit
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionPromptState
import stapel.permissions.PermissionPromptStore
import stapel.permissions.PermissionRequestResult
import stapel.permissions.PermissionStatus
import stapel.permissions.SystemAnswer
import stapel.permissions.UnsupportedReason
import stapel.runtime.PlatformContext
import stapel.runtime.StapelDispatchers
import kotlin.coroutines.resume

// Every class referenced here exists on iOS 15 (the floor): Kotlin/Native imports an Objective-C class
// as a strong symbol, so a newer class would stop the app from loading on older systems even behind a
// version check. Methods newer than the floor (EKEventStore's iOS 17 full-access request) are called
// only behind an OS version check: a method is dispatched by selector at run time.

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
private fun inAppBundle(): Boolean = NSBundle.mainBundle.bundleIdentifier != null

@OptIn(ExperimentalForeignApi::class)
private fun iosMajor(): Int = NSProcessInfo.processInfo.operatingSystemVersion.useContents { majorVersion.toInt() }

/**
 * An iOS kind: the usage keys iOS requires before it may ask ([usageKeys], all of them; checked
 * before every read and request — iOS terminates an app that asks without its usage string), how the
 * status is read and how the system is asked (once per install).
 */
internal class IosHandler(
    override val kind: PermissionKind,
    private val usageKeys: () -> List<String>,
    private val read: suspend (previous: SystemAnswer?) -> PermissionStatus,
    private val ask: suspend () -> Unit,
) : PermissionHandler {
    private fun misconfigured(): PermissionStatus.Misconfigured? =
        missingUsageKeys(usageKeys()).takeIf { it.isNotEmpty() }?.let { PermissionStatus.Misconfigured(it) }

    override suspend fun status(previous: SystemAnswer?): PermissionStatus = misconfigured() ?: read(previous)

    override suspend fun request(previous: SystemAnswer?): PermissionRequestResult {
        misconfigured()?.let { return PermissionRequestResult(it, prompted = false) }
        val before = read(previous)
        if (before != PermissionStatus.CanAsk) return PermissionRequestResult(before, prompted = false)
        ask()
        return PermissionRequestResult(read(previous), prompted = true)
    }
}

private suspend fun awaitCallback(start: (done: () -> Unit) -> Unit) {
    suspendCancellableCoroutine { continuation ->
        start { if (continuation.isActive) continuation.resume(Unit) }
    }
}

/** Delegates the system holds weakly, kept until their answer arrives (touched on the main queue only). */
private val alive = mutableSetOf<NSObject>()

private fun onMain(block: () -> Unit) {
    dispatch_async(dispatch_get_main_queue(), block)
}

internal actual fun platformNotifications(context: PlatformContext, provisional: Boolean): PermissionHandler {
    val kind = if (provisional) PermissionKind.NotificationsProvisional else PermissionKind.Notifications
    return IosHandler(
        kind,
        // No usage string; the notification centre needs an app bundle (a bare process aborts in it).
        usageKeys = { if (inAppBundle()) emptyList() else listOf("CFBundleIdentifier") },
        read = { _ ->
            var raw = UNAuthorizationStatusNotDetermined
            awaitCallback { done ->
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
            awaitCallback { done ->
                UNUserNotificationCenter.currentNotificationCenter().requestAuthorizationWithOptions(options) { _, _ -> done() }
            }
        },
    )
}

@Suppress("DEPRECATION")
internal actual fun platformMicrophone(context: PlatformContext): PermissionHandler = IosHandler(
    PermissionKind.Microphone,
    usageKeys = { listOf("NSMicrophoneUsageDescription") },
    // AVAudioSession's record permission: iOS 8 API, deprecated from 17 in favour of AVAudioApplication,
    // a class iOS 15 and 16 do not have (see the note at the top of the file).
    read = { _ ->
        when (AVAudioSession.sharedInstance().recordPermission) {
            AVAudioSessionRecordPermissionGranted -> PermissionStatus.Granted()
            AVAudioSessionRecordPermissionDenied -> PermissionStatus.Denied
            else -> PermissionStatus.CanAsk
        }
    },
    ask = { awaitCallback { done -> AVAudioSession.sharedInstance().requestRecordPermission { _ -> done() } } },
)

internal actual fun platformCamera(context: PlatformContext): PermissionHandler = IosHandler(
    PermissionKind.Camera,
    usageKeys = { listOf("NSCameraUsageDescription") },
    read = { _ ->
        when (AVCaptureDevice.authorizationStatusForMediaType(AVMediaTypeVideo)) {
            AVAuthorizationStatusAuthorized -> PermissionStatus.Granted()
            AVAuthorizationStatusDenied -> PermissionStatus.Denied
            AVAuthorizationStatusRestricted -> PermissionStatus.Restricted
            else -> PermissionStatus.CanAsk
        }
    },
    ask = { awaitCallback { done -> AVCaptureDevice.requestAccessForMediaType(AVMediaTypeVideo) { _ -> done() } } },
)

internal actual fun platformPhotos(context: PlatformContext, addOnly: Boolean): PermissionHandler {
    val level = if (addOnly) PHAccessLevelAddOnly else PHAccessLevelReadWrite
    return IosHandler(
        if (addOnly) PermissionKind.PhotosAdd else PermissionKind.PhotosRead,
        usageKeys = { listOf(if (addOnly) "NSPhotoLibraryAddUsageDescription" else "NSPhotoLibraryUsageDescription") },
        read = { _ ->
            when (PHPhotoLibrary.authorizationStatusForAccessLevel(level)) {
                PHAuthorizationStatusAuthorized -> PermissionStatus.Granted()
                PHAuthorizationStatusLimited -> PermissionStatus.Granted(setOf(GrantLimit.LimitedSelection))
                PHAuthorizationStatusDenied -> PermissionStatus.Denied
                PHAuthorizationStatusRestricted -> PermissionStatus.Restricted
                else -> PermissionStatus.CanAsk
            }
        },
        ask = { awaitCallback { done -> PHPhotoLibrary.requestAuthorizationForAccessLevel(level) { _ -> done() } } },
    )
}

/** Keeps a location manager and its delegate alive until the authorization changes. */
private class LocationAsk(private val done: () -> Unit) : NSObject(), CLLocationManagerDelegateProtocol {
    val manager = CLLocationManager()
    private var finished = false

    init {
        manager.delegate = this
    }

    override fun locationManagerDidChangeAuthorization(manager: CLLocationManager) {
        // Called once when the manager is created, then on every change: only a decision ends the wait.
        if (!finished && manager.authorizationStatus != kCLAuthorizationStatusNotDetermined && asked) {
            finished = true
            done()
        }
    }

    var asked = false
}

internal actual fun platformLocation(context: PlatformContext, always: Boolean): PermissionHandler = IosHandler(
    if (always) PermissionKind.LocationAlways else PermissionKind.LocationWhenInUse,
    usageKeys = {
        if (always) listOf("NSLocationWhenInUseUsageDescription", "NSLocationAlwaysAndWhenInUseUsageDescription")
        else listOf("NSLocationWhenInUseUsageDescription")
    },
    read = { previous ->
        val manager = CLLocationManager()
        val approximate = manager.accuracyAuthorization == CLAccuracyAuthorization.CLAccuracyAuthorizationReducedAccuracy
        val limits = if (approximate) setOf(GrantLimit.Approximate) else emptySet()
        when (manager.authorizationStatus) {
            kCLAuthorizationStatusAuthorizedAlways -> PermissionStatus.Granted(limits)
            // Always after when-in-use: iOS shows the upgrade prompt once.
            kCLAuthorizationStatusAuthorizedWhenInUse ->
                if (!always) PermissionStatus.Granted(limits) else if (previous == null) PermissionStatus.CanAsk else PermissionStatus.Denied
            kCLAuthorizationStatusDenied -> PermissionStatus.Denied
            kCLAuthorizationStatusRestricted -> PermissionStatus.Restricted
            else -> PermissionStatus.CanAsk
        }
    },
    ask = {
        awaitCallback { done ->
            onMain {
                lateinit var ask: LocationAsk
                ask = LocationAsk {
                    alive.remove(ask)
                    done()
                }
                alive.add(ask)
                ask.asked = true
                if (always) ask.manager.requestAlwaysAuthorization() else ask.manager.requestWhenInUseAuthorization()
            }
        }
    },
)

internal actual fun platformContacts(context: PlatformContext): PermissionHandler = IosHandler(
    PermissionKind.Contacts,
    usageKeys = { listOf("NSContactsUsageDescription") },
    read = { _ ->
        when (CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)) {
            CNAuthorizationStatusAuthorized -> PermissionStatus.Granted()
            CNAuthorizationStatusLimited -> PermissionStatus.Granted(setOf(GrantLimit.LimitedSelection))
            CNAuthorizationStatusDenied -> PermissionStatus.Denied
            CNAuthorizationStatusRestricted -> PermissionStatus.Restricted
            else -> PermissionStatus.CanAsk
        }
    },
    ask = { awaitCallback { done -> CNContactStore().requestAccessForEntityType(CNEntityType.CNEntityTypeContacts) { _, _ -> done() } } },
)

internal actual fun platformCalendar(context: PlatformContext): PermissionHandler = IosHandler(
    PermissionKind.Calendar,
    // iOS 17 asks with the full-access string; older systems with the original one.
    usageKeys = { listOf(if (iosMajor() >= 17) "NSCalendarsFullAccessUsageDescription" else "NSCalendarsUsageDescription") },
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
        awaitCallback { done ->
            if (iosMajor() >= 17) {
                store.requestFullAccessToEventsWithCompletion { _, _ -> done() }
            } else {
                @Suppress("DEPRECATION")
                store.requestAccessToEntityType(EKEntityType.EKEntityTypeEvent) { _, _ -> done() }
            }
        }
    },
)

/** Keeps a central manager and its delegate alive until Bluetooth's authorization is decided. */
private class BluetoothAsk(private val done: () -> Unit) : NSObject(), CBCentralManagerDelegateProtocol {
    var manager: CBCentralManager? = null

    override fun centralManagerDidUpdateState(central: CBCentralManager) {
        if (CBManager.authorization != CBManagerAuthorizationNotDetermined) done()
    }
}

internal actual fun platformBluetooth(context: PlatformContext): PermissionHandler = IosHandler(
    PermissionKind.Bluetooth,
    usageKeys = { listOf("NSBluetoothAlwaysUsageDescription") },
    read = { _ ->
        when (CBManager.authorization) {
            CBManagerAuthorizationAllowedAlways -> PermissionStatus.Granted()
            CBManagerAuthorizationDenied -> PermissionStatus.Denied
            CBManagerAuthorizationRestricted -> PermissionStatus.Restricted
            else -> PermissionStatus.CanAsk
        }
    },
    ask = {
        // Creating a central manager is what shows the prompt; its state callback follows the answer.
        awaitCallback { done ->
            onMain {
                lateinit var ask: BluetoothAsk
                ask = BluetoothAsk {
                    alive.remove(ask)
                    done()
                }
                alive.add(ask)
                ask.manager = CBCentralManager(ask, null, mapOf<Any?, Any?>(CBCentralManagerOptionShowPowerAlertKey to false))
            }
        }
    },
)

internal actual fun platformMotion(context: PlatformContext): PermissionHandler = IosHandler(
    PermissionKind.Motion,
    usageKeys = { listOf("NSMotionUsageDescription") },
    read = { _ ->
        if (!CMMotionActivityManager.isActivityAvailable()) {
            PermissionStatus.Unsupported(UnsupportedReason.NoSuchPermission)
        } else {
            when (CMMotionActivityManager.authorizationStatus()) {
                CMAuthorizationStatusAuthorized -> PermissionStatus.Granted()
                CMAuthorizationStatusDenied -> PermissionStatus.Denied
                CMAuthorizationStatusRestricted -> PermissionStatus.Restricted
                else -> PermissionStatus.CanAsk
            }
        }
    },
    // A query is what shows the prompt; its handler follows the answer.
    ask = {
        val manager = CMMotionActivityManager()
        val now = NSDate()
        awaitCallback { done -> manager.queryActivityStartingFromDate(now, now, NSOperationQueue.mainQueue) { _, _ -> done() } }
    },
)

internal actual fun platformTracking(context: PlatformContext): PermissionHandler = IosHandler(
    PermissionKind.Tracking,
    usageKeys = { listOf("NSUserTrackingUsageDescription") },
    read = { _ ->
        when (ATTrackingManager.trackingAuthorizationStatus) {
            ATTrackingManagerAuthorizationStatusAuthorized -> PermissionStatus.Granted()
            ATTrackingManagerAuthorizationStatusDenied -> PermissionStatus.Denied
            ATTrackingManagerAuthorizationStatusRestricted -> PermissionStatus.Restricted
            else -> PermissionStatus.CanAsk
        }
    },
    ask = { awaitCallback { done -> ATTrackingManager.requestTrackingAuthorizationWithCompletionHandler { _ -> done() } } },
)

/**
 * The app's page in the Settings app (`UIApplicationOpenSettingsURLString`, iOS 8). The notification
 * page's own URL constant is iOS 16 API — a strongly linked symbol — so it is not used.
 */
internal actual fun platformSettingsOpener(context: PlatformContext): SettingsOpener = SettingsOpener { _ ->
    if (!inAppBundle()) return@SettingsOpener false
    val url = NSURL.URLWithString(UIApplicationOpenSettingsURLString) ?: return@SettingsOpener false
    suspendCancellableCoroutine { continuation ->
        onMain {
            UIApplication.sharedApplication.openURL(url, emptyMap<Any?, Any?>()) { opened -> if (continuation.isActive) continuation.resume(opened) }
        }
    }
}
