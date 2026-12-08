@file:OptIn(InternalStapelApi::class)

package stapel.permissions.bluetooth

import platform.CoreBluetooth.CBCentralManager
import platform.CoreBluetooth.CBCentralManagerDelegateProtocol
import platform.CoreBluetooth.CBCentralManagerOptionShowPowerAlertKey
import platform.CoreBluetooth.CBManager
import platform.CoreBluetooth.CBManagerAuthorizationAllowedAlways
import platform.CoreBluetooth.CBManagerAuthorizationDenied
import platform.CoreBluetooth.CBManagerAuthorizationNotDetermined
import platform.CoreBluetooth.CBManagerAuthorizationRestricted
import platform.darwin.NSObject
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.IosDelegates
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.permissions.platform.runOnMainQueue
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

/** Keeps a central manager and its delegate alive until Bluetooth's authorization is decided. */
private class BluetoothAsk(private val done: () -> Unit) : NSObject(), CBCentralManagerDelegateProtocol {
    var manager: CBCentralManager? = null

    override fun centralManagerDidUpdateState(central: CBCentralManager) {
        if (CBManager.authorization != CBManagerAuthorizationNotDetermined) done()
    }
}

// CoreBluetooth: CBManager.authorization (iOS 13), CBCentralManager.
internal actual fun bluetoothHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler = IosPermissionHandler(
    kind,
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
        awaitSystemCallback { done ->
            runOnMainQueue {
                lateinit var ask: BluetoothAsk
                ask = BluetoothAsk {
                    IosDelegates.release(ask)
                    done()
                }
                IosDelegates.hold(ask)
                ask.manager = CBCentralManager(ask, null, mapOf<Any?, Any?>(CBCentralManagerOptionShowPowerAlertKey to false))
            }
        }
    },
)
