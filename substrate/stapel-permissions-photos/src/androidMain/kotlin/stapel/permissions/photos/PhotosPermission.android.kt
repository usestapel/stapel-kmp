@file:OptIn(InternalStapelApi::class)

package stapel.permissions.photos

import stapel.permissions.PermissionKind
import stapel.permissions.platform.AndroidPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

internal actual fun photosHandler(context: PlatformContext, kind: PermissionKind, addOnly: Boolean): PermissionHandler =
    if (addOnly) AndroidPermissionHandlers.photosAdd(context, kind) else AndroidPermissionHandlers.photosRead(context, kind)
