@file:OptIn(InternalStapelApi::class)

package stapel.permissions.contacts

import platform.Contacts.CNAuthorizationStatusAuthorized
import platform.Contacts.CNAuthorizationStatusDenied
import platform.Contacts.CNAuthorizationStatusLimited
import platform.Contacts.CNAuthorizationStatusRestricted
import platform.Contacts.CNContactStore
import platform.Contacts.CNEntityType
import stapel.permissions.GrantLimit
import stapel.permissions.PermissionKind
import stapel.permissions.PermissionStatus
import stapel.permissions.platform.IosPermissionHandler
import stapel.permissions.platform.PermissionHandler
import stapel.permissions.platform.awaitSystemCallback
import stapel.result.InternalStapelApi
import stapel.runtime.PlatformContext

// Contacts: CNContactStore (iOS 9); the iOS 18 "limited" status is a plain enum value.
internal actual fun contactsHandler(context: PlatformContext, kind: PermissionKind): PermissionHandler = IosPermissionHandler(
    kind,
    usageKeys = { listOf("NSContactsUsageDescription") },
    read = { _ ->
        when (CNContactStore.authorizationStatusForEntityType(CNEntityType.CNEntityTypeContacts)) {
            CNAuthorizationStatusAuthorized -> PermissionStatus.Granted()
            CNAuthorizationStatusLimited -> PermissionStatus.Granted(setOf(GrantLimit.LimitedSelection))
            CNAuthorizationStatusDenied -> PermissionStatus.Denied
            CNAuthorizationStatusRestricted -> PermissionStatus.Restricted
            else -> PermissionStatus.CanAsk
        }
    },
    ask = { awaitSystemCallback { done -> CNContactStore().requestAccessForEntityType(CNEntityType.CNEntityTypeContacts) { _, _ -> done() } } },
)
