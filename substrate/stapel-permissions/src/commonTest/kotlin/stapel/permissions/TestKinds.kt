package stapel.permissions

// The predefined kinds live in their per-kind artifacts; the pure model's tests name them by id.
internal val PermissionKind.Companion.Notifications: PermissionKind get() = PermissionKind("notifications")
internal val PermissionKind.Companion.NotificationsProvisional: PermissionKind get() = PermissionKind("notifications.provisional")
internal val PermissionKind.Companion.Microphone: PermissionKind get() = PermissionKind("microphone")
internal val PermissionKind.Companion.Camera: PermissionKind get() = PermissionKind("camera")
internal val PermissionKind.Companion.PhotosPick: PermissionKind get() = PermissionKind("photos.pick")
internal val PermissionKind.Companion.LocationWhenInUse: PermissionKind get() = PermissionKind("location.when_in_use")
