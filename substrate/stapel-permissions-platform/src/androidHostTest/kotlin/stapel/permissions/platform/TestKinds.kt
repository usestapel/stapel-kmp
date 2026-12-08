package stapel.permissions.platform

import stapel.permissions.PermissionKind

// The kind objects live in the per-kind artifacts; the Android handlers stay here and answer any kind
// passed to them, so these tests name the kinds by id.
internal val PermissionKind.Companion.Notifications: PermissionKind get() = PermissionKind("notifications")
internal val PermissionKind.Companion.Microphone: PermissionKind get() = PermissionKind("microphone")
internal val PermissionKind.Companion.Camera: PermissionKind get() = PermissionKind("camera")
internal val PermissionKind.Companion.PhotosRead: PermissionKind get() = PermissionKind("photos.read")
internal val PermissionKind.Companion.PhotosAdd: PermissionKind get() = PermissionKind("photos.add")
internal val PermissionKind.Companion.LocationWhenInUse: PermissionKind get() = PermissionKind("location.when_in_use")
internal val PermissionKind.Companion.Bluetooth: PermissionKind get() = PermissionKind("bluetooth")
internal val PermissionKind.Companion.Tracking: PermissionKind get() = PermissionKind("tracking")
