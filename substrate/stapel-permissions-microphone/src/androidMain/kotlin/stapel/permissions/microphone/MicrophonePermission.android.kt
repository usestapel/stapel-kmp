@file:OptIn(InternalStapelApi::class)

package stapel.permissions.microphone

import stapel.permissions.PermissionKind
import stapel.permissions.platform.AndroidPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

internal actual fun microphoneHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler =
    AndroidPermissionHandlers.microphone(context, kind)
