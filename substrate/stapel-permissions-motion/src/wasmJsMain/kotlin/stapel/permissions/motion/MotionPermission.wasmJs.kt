@file:OptIn(InternalStapelApi::class)

package stapel.permissions.motion

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// Motion and fitness activity has no web counterpart (device-orientation events are not wired).
internal actual fun motionHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler =
    BrowserPermissionHandlers.unsupported(kind)
