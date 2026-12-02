package stapel.image.editor

/**
 * A bounded undo / redo history of immutable values (an editor's [stapel.image.edit.ImageEdit]s).
 * [push] records a new present and clears the redo side; past [limit] entries the oldest is
 * forgotten. Values are whole snapshots: an edit is small (shapes and numbers, never pixels).
 *
 * @param initial the starting value (the bottom of the history; never forgotten while within [limit]).
 * @param limit the most undo steps kept, at least 1.
 */
public class EditHistory<T>(initial: T, public val limit: Int = DEFAULT_LIMIT) {
    init {
        require(limit >= 1) { "EditHistory: limit must be at least 1, got $limit" }
    }

    private val past = ArrayDeque<T>()
    private val future = ArrayDeque<T>()

    /** The current value. */
    public var present: T = initial
        private set

    /** Whether [undo] has a step to take. */
    public val canUndo: Boolean get() = past.isNotEmpty()

    /** Whether [redo] has a step to take. */
    public val canRedo: Boolean get() = future.isNotEmpty()

    /** How many undo steps are held. */
    public val undoDepth: Int get() = past.size

    /** Makes [value] the present; equal values record nothing. Clears the redo side. */
    public fun push(value: T) {
        if (value == present) return
        past.addLast(present)
        while (past.size > limit) past.removeFirst()
        future.clear()
        present = value
    }

    /** Steps back; returns the new present (unchanged when there is nothing to undo). */
    public fun undo(): T {
        val previous = past.removeLastOrNull() ?: return present
        future.addLast(present)
        present = previous
        return present
    }

    /** Steps forward again; returns the new present (unchanged when there is nothing to redo). */
    public fun redo(): T {
        val next = future.removeLastOrNull() ?: return present
        past.addLast(present)
        present = next
        return present
    }

    /** Defaults. */
    public companion object {
        /** Undo steps kept by default. */
        public const val DEFAULT_LIMIT: Int = 50
    }
}
