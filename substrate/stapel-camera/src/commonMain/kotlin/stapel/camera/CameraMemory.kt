package stapel.camera

/**
 * The camera chosen last time: its direction and label, never its id (ids change between visits on
 * Safari, and labels may be localised or empty before a grant).
 *
 * @property facing which way it looked.
 * @property label its label, possibly empty.
 */
public data class RememberedCamera(val facing: CameraFacing, val label: String)

/**
 * Where the session keeps the last chosen camera. The default, [InPage], keeps it for the page's (or
 * process's) lifetime; an app that wants it across visits passes a store backed by its own preferences.
 * A remembered label that is no longer listed is ignored: the session falls back to the facing.
 */
public interface CameraMemory {
    /** The last choice, or null. */
    public fun recall(): RememberedCamera?

    /** Keeps [camera] as the last choice. */
    public fun remember(camera: RememberedCamera)

    /** In memory, for the page's lifetime: shared by every session of this page. */
    public object InPage : CameraMemory {
        private var last: RememberedCamera? = null

        override fun recall(): RememberedCamera? = last

        override fun remember(camera: RememberedCamera) {
            last = camera
        }

        /** Forgets the choice (tests). */
        public fun clear() {
            last = null
        }
    }
}

/** The device of [devices] matching [remembered] by label (and facing when both are known), or null. */
internal fun matchRemembered(devices: List<CameraDevice>, remembered: RememberedCamera?): CameraDevice? {
    if (remembered == null || remembered.label.isBlank()) return null
    return devices.firstOrNull { d ->
        d.label == remembered.label &&
            (d.facing == remembered.facing || d.facing == CameraFacing.Unknown || remembered.facing == CameraFacing.Unknown)
    }
}
