package stapel.search.ui.internal

/**
 * Tells a value that comes back to its writer from one set elsewhere. Several may be on their way at once and
 * some never arrive on their own: a later one coming back accounts for all before it.
 */
internal class Echoes<T> {
    private val pending = ArrayDeque<T>()

    /** Remembers that [value] was written. */
    fun sent(value: T) {
        pending.addLast(value)
    }

    /** True when [value] is one written here. */
    fun returned(value: T): Boolean {
        val at = pending.indexOf(value)
        if (at < 0) {
            pending.clear()
            return false
        }
        repeat(at + 1) { pending.removeFirst() }
        return true
    }
}
