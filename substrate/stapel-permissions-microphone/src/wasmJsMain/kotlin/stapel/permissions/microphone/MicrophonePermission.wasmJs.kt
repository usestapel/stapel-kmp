@file:OptIn(InternalStapelApi::class)

package stapel.permissions.microphone

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// Permissions API `microphone`, asked through `getUserMedia({ audio: true })` (the stream is stopped at once).
internal actual fun microphoneHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler =
    BrowserPermissionHandlers.microphone(kind)
