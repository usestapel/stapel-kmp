package stapel.permissions.bluetooth

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object BluetoothKind : PlatformPermissionKind("bluetooth") {
    override fun handler(context: PlatformContext): PermissionHandler = bluetoothHandler(context, this)
}

/**
 * Bluetooth devices. Android 12+ `BLUETOOTH_CONNECT` / `_SCAN` / `_ADVERTISE` (below: none); iOS
 * `CBManager`.
 */
public val PermissionKind.Companion.Bluetooth: PlatformPermissionKind get() = BluetoothKind

internal expect fun bluetoothHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler
