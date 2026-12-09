@file:OptIn(InternalStapelApi::class)

package stapel.permissions.photos

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// A page reads photos through a file picker and saves through a download: no permission either way.
internal actual fun photosHandler(context: PlatformContext, kind: PermissionKind, addOnly: Boolean): PermissionHandler =
    BrowserPermissionHandlers.notNeeded(kind)
