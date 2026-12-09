@file:OptIn(InternalStapelApi::class)

package stapel.permissions.bluetooth

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// Web Bluetooth has no permission to read or ask: the browser shows a device chooser per request.
internal actual fun bluetoothHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler =
    BrowserPermissionHandlers.unsupported(kind)
