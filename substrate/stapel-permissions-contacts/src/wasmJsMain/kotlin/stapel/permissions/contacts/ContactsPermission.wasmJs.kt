@file:OptIn(InternalStapelApi::class)

package stapel.permissions.contacts

import stapel.permissions.PermissionKind
import stapel.permissions.platform.BrowserPermissionHandlers
import stapel.permissions.platform.PermissionHandler
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// A page has no access to the address book (the Contact Picker API is a per-use picker, not a permission).
internal actual fun contactsHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler =
    BrowserPermissionHandlers.unsupported(kind)
