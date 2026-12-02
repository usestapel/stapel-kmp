package stapel.permissions

/**
 * What a permission is about. An open registry: the common kinds are predefined below, an app may
 * declare its own (`PermissionKind("acme.nfc")`) and answer it with its own platform handler.
 *
 * Two kinds are equal when their [id]s are equal.
 *
 * @property id stable, lower case (`[a-z0-9._-]`); the persisted prompt state, the default string keys
 *   (`stapel.permissions.<id>.…`) and the default icon id use it.
 */
public class PermissionKind(public val id: String) {
    init {
        require(ID.matches(id)) { "permission kind id '$id' must match ${ID.pattern}" }
    }

    /** Equal ids are equal kinds. */
    override fun equals(other: Any?): Boolean = other is PermissionKind && other.id == id

    /** Hash of [id]. */
    override fun hashCode(): Int = id.hashCode()

    /** The id. */
    override fun toString(): String = id

    /** The predefined kinds. What each platform distinguishes is listed per kind and in MODULE.md. */
    public companion object {
        internal val ID: Regex = Regex("[a-z0-9][a-z0-9._-]*")

        /**
         * Notifications with an alert. Android 13+ `POST_NOTIFICATIONS` (below: only the app's
         * notification switch, read as granted or denied); iOS `UNUserNotificationCenter`; desktop none.
         */
        public val Notifications: PermissionKind = PermissionKind("notifications")

        /**
         * iOS provisional notifications: delivered quietly, no system prompt is shown (so no own prompt
         * either). Elsewhere the same as [Notifications].
         */
        public val NotificationsProvisional: PermissionKind = PermissionKind("notifications.provisional")

        /** The microphone. Android `RECORD_AUDIO`; iOS `AVAudioSession` record permission. */
        public val Microphone: PermissionKind = PermissionKind("microphone")

        /** The camera. Android `CAMERA`; iOS `AVCaptureDevice` video access. */
        public val Camera: PermissionKind = PermissionKind("camera")

        /**
         * Reading the photo library. Android 13+ `READ_MEDIA_IMAGES` / `_VIDEO` (14+: a partial
         * selection is granted with [GrantLimit.LimitedSelection]), below `READ_EXTERNAL_STORAGE`;
         * iOS `PHPhotoLibrary` read-write (limited access → [GrantLimit.LimitedSelection]).
         */
        public val PhotosRead: PermissionKind = PermissionKind("photos.read")

        /** Adding to the photo library only. Android 10+ needs nothing; iOS add-only access. */
        public val PhotosAdd: PermissionKind = PermissionKind("photos.add")

        /**
         * Picking photos through the system picker: no permission on any platform (Android photo
         * picker, iOS `PHPicker`). Declared so a feature does not ask for [PhotosRead] by mistake.
         */
        public val PhotosPick: PermissionKind = PermissionKind("photos.pick")

        /**
         * Location while the app is in use. Android `ACCESS_FINE_LOCATION` and/or
         * `ACCESS_COARSE_LOCATION` (whichever the manifest declares; coarse only →
         * [GrantLimit.Approximate]); iOS when-in-use (reduced accuracy → [GrantLimit.Approximate]).
         */
        public val LocationWhenInUse: PermissionKind = PermissionKind("location.when_in_use")

        /** Location in the background too. Android 10+ `ACCESS_BACKGROUND_LOCATION` after the foreground grant; iOS always. */
        public val LocationAlways: PermissionKind = PermissionKind("location.always")

        /** Contacts. Android `READ_CONTACTS`; iOS `CNContactStore` (iOS 18 limited → [GrantLimit.LimitedSelection]). */
        public val Contacts: PermissionKind = PermissionKind("contacts")

        /** Calendar events. Android `READ_CALENDAR`; iOS `EKEventStore` (write-only → [GrantLimit.WriteOnly]). */
        public val Calendar: PermissionKind = PermissionKind("calendar")

        /** Bluetooth devices. Android 12+ `BLUETOOTH_CONNECT` / `_SCAN` / `_ADVERTISE` (below: none); iOS `CBManager`. */
        public val Bluetooth: PermissionKind = PermissionKind("bluetooth")

        /** Motion and fitness activity. Android 10+ `ACTIVITY_RECOGNITION`; iOS `CMMotionActivityManager`. */
        public val Motion: PermissionKind = PermissionKind("motion")

        /** Cross-app tracking. iOS App Tracking Transparency; no runtime permission elsewhere. */
        public val Tracking: PermissionKind = PermissionKind("tracking")

        /** Every predefined kind, in declaration order. */
        public val Predefined: List<PermissionKind> = listOf(
            Notifications, NotificationsProvisional, Microphone, Camera, PhotosRead, PhotosAdd, PhotosPick,
            LocationWhenInUse, LocationAlways, Contacts, Calendar, Bluetooth, Motion, Tracking,
        )
    }
}
