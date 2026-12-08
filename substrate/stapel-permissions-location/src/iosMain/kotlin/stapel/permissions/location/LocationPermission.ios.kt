@file:OptIn(InternalStapelApi::class)

package stapel.permissions.location

import platform.CoreLocation.CLAccuracyAuthorization
import platform.CoreLocation.CLLocationManager
import platform.CoreLocation.CLLocationManagerDelegateProtocol
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedAlways
import platform.CoreLocation.kCLAuthorizationStatusAuthorizedWhenInUse
import platform.CoreLocation.kCLAuthorizationStatusDenied
import platform.CoreLocation.kCLAuthorizationStatusNotDetermined
import platform.CoreLocation.kCLAuthorizationStatusRestricted
import platform.darwin.NSObject
import stapel.permissions.GrantLimit
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.IosDelegates
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.permissions.platform.runOnMainQueue
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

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

// CoreLocation: CLLocationManager instance authorizationStatus / accuracyAuthorization (iOS 14).
internal actual fun locationHandler(context: PlatformContext, kind: PermissionKind, always: Boolean): PermissionHandler = IosPermissionHandler(
    kind,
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
        awaitSystemCallback { done ->
            runOnMainQueue {
                lateinit var ask: LocationAsk
                ask = LocationAsk {
                    IosDelegates.release(ask)
                    done()
                }
                IosDelegates.hold(ask)
                ask.asked = true
                if (always) ask.manager.requestAlwaysAuthorization() else ask.manager.requestWhenInUseAuthorization()
            }
        }
    },
)
