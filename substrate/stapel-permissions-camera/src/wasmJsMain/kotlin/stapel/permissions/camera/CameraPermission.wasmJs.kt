@file:OptIn(InternalStapelApi::class)

package stapel.permissions.camera

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// Permissions API `camera`, asked through `getUserMedia({ video: true })` (the stream is stopped at once).
internal actual fun cameraHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler =
    BrowserPermissionHandlers.camera(kind)
