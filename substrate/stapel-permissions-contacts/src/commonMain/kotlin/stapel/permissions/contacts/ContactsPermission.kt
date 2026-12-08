package stapel.permissions.contacts

import stapel.permissions.PermissionKind
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.PlatformPermissionKind
import stapel.runtime.PlatformContext

private object ContactsKind : PlatformPermissionKind("contacts") {
    override fun handler(context: PlatformContext): PermissionHandler = contactsHandler(context, this)
}

/**
 * Contacts. Android `READ_CONTACTS`; iOS `CNContactStore` (iOS 18 limited →
 * `GrantLimit.LimitedSelection`).
 */
public val PermissionKind.Companion.Contacts: PlatformPermissionKind get() = ContactsKind

internal expect fun contactsHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler
