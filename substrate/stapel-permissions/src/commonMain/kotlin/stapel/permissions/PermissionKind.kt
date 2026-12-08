package stapel.permissions

/**
 * What a permission is about. An open registry: the predefined kinds come from their per-kind artifacts
 * (`stapel-permissions-camera` declares `PermissionKind.Camera`, …, each carrying its platform handler —
 * see stapel-permissions-platform's MODULE.md), an app may declare its own (`PermissionKind("acme.nfc")`)
 * and answer it with its own platform handler.
 *
 * Two kinds are equal when their [id]s are equal, whatever their class.
 *
 * @property id stable, lower case (`[a-z0-9._-]`); the persisted prompt state, the default string keys
 *   (`stapel.permissions.<id>.…`) and the default icon id use it.
 */
public open class PermissionKind(public val id: String) {
    init {
        require(ID.matches(id)) { "permission kind id '$id' must match ${ID.pattern}" }
    }

    /** Equal ids are equal kinds. */
    final override fun equals(other: Any?): Boolean = other is PermissionKind && other.id == id

    /** Hash of [id]. */
    final override fun hashCode(): Int = id.hashCode()

    /** The id. */
    final override fun toString(): String = id

    /**
     * The receiver of the predefined kinds, which their artifacts declare as extension properties
     * (`PermissionKind.Microphone` after `import stapel.permissions.microphone.Microphone`): a kind is named
     * only through the artifact that answers it on every platform.
     */
    public companion object {
        internal val ID: Regex = Regex("[a-z0-9][a-z0-9._-]*")

        /** The id of iOS provisional notifications, which never show a prompt (the decision table skips its own). */
        internal const val NOTIFICATIONS_PROVISIONAL_ID: String = "notifications.provisional"
    }
}
