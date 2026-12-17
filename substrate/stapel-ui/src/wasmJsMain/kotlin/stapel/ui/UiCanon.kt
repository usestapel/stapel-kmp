package stapel.ui

import stapel.runtime.LogLevel
import stapel.runtime.StapelLogger
import stapel.runtime.error
import stapel.runtime.platformLogger

/**
 * A misuse of this module's contracts found at run time (a file input opened outside a user gesture). An app is
 * never crashed by one: it is logged once as an ERROR line `stapel.canon <subject>: <what>` and the call ends
 * harmlessly. Under [strict] (tests) the same misuse throws `IllegalArgumentException`, so the test that touches
 * it fails. A report carries names and the rule broken, never a value.
 */
internal object UiCanon {
    /** True in tests: a violation throws instead of being logged. */
    var strict: Boolean = false

    /** Where reports go. */
    var logger: StapelLogger = platformLogger(LogLevel.Error)

    private val seen = mutableSetOf<String>()

    /** Every distinct report since start or [clear]. */
    val reported: Set<String> get() = seen

    /** Forgets [reported]. */
    fun clear() {
        seen.clear()
    }

    /** Reports one violation about [subject]: throws under [strict], else logs it once. */
    fun report(subject: String, what: String) {
        val line = "stapel.canon $subject: $what"
        if (strict) throw IllegalArgumentException(line)
        if (seen.size >= CAP || !seen.add(line)) return
        logger.error("stapel.canon") { line }
    }

    private const val CAP = 50
}
