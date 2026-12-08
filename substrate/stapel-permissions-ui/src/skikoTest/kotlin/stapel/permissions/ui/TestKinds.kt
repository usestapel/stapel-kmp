package stapel.permissions.ui

import stapel.permissions.PermissionKind

// This module keys its copy and icons by id and depends on no kind artifact; its tests name kinds by id.
internal val PermissionKind.Companion.Microphone: PermissionKind get() = PermissionKind("microphone")
internal val PermissionKind.Companion.Notifications: PermissionKind get() = PermissionKind("notifications")
