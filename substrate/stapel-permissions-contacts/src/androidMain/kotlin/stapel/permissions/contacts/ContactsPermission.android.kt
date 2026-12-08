@file:OptIn(InternalStapelApi::class)

package stapel.permissions.contacts

import stapel.permissions.PermissionKind
import stapel.permissions.platform.AndroidPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

internal actual fun contactsHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler =
    AndroidPermissionHandlers.contacts(context, kind)
