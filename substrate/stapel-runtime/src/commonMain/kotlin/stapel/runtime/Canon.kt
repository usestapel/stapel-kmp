package stapel.runtime

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicReference
import kotlin.concurrent.atomics.ExperimentalAtomicApi

/** Log tag of a canon violation report (`stapel.canon <subject>: <what>`). */
public const val CANON_LOG_TAG: String = "stapel.canon"

/** How many distinct reports [CanonViolations.reported] keeps. */
private const val REPORTED_CAP = 200

/**
 * Breaks of the UI interaction canon found at run time: a malformed event or mark declaration, a reserved
 * or free-text prop, a prop value outside its declared set, a malformed instance key. An app is never
 * crashed by one: it is reported once as an ERROR line (`stapel.canon <subject>: <what>`, through [logger])
 * and the offending part is dropped (the prop) or replaced (a key by its [stableKey]); the event is still
 * declared and recorded. Under a test kit ([strict], turned on by `stapel-ui-testing`'s `StapelTestContent`
 * and `stapel-testing`'s `testEnvironment`) the same break throws `IllegalArgumentException`, so the test
 * that touches it fails.
 *
 * A report never carries a prop value or a key: only names and the rule broken.
 */
@OptIn(ExperimentalAtomicApi::class)
public object CanonViolations {
    private val strictFlag = AtomicBoolean(false)
    private val sink = AtomicReference<StapelLogger>(platformLogger(LogLevel.Error))
    private val seen = AtomicReference<List<String>>(emptyList())

    /** True under a test kit: a violation throws instead of being reported. Default false. */
    public var strict: Boolean
        get() = strictFlag.load()
        set(value) = strictFlag.store(value)

    /** Where reports go: the platform log by default; an app may hand its own logger. */
    public var logger: StapelLogger
        get() = sink.load()
        set(value) = sink.store(value)

    /** Every distinct report since the process started (or [clear]), oldest first, at most 200. */
    public val reported: List<String> get() = seen.load()

    /** Forgets [reported] (a test kit, between tests). */
    public fun clear() {
        seen.store(emptyList())
    }

    /**
     * Reports one violation about [subject] (an event, mark or catalogue name): throws under [strict], else
     * logs `stapel.canon <subject>: <what>` once (a repeat of the same line is not logged again).
     *
     * @throws IllegalArgumentException under [strict].
     */
    public fun report(subject: String, what: String) {
        val line = "$CANON_LOG_TAG $subject: $what"
        if (strict) throw IllegalArgumentException(line)
        while (true) {
            val current = seen.load()
            if (line in current) return
            val next = if (current.size >= REPORTED_CAP) current else current + line
            if (seen.compareAndSet(current, next)) break
        }
        logger.error(CANON_LOG_TAG) { line }
    }
}

/**
 * A stable, non-identifying key for [raw] (a session id, a user's record id, a composite id that is not
 * key-shaped): 16 lower-case hex characters of its 64-bit FNV-1a hash. The same input gives the same key
 * on every platform, so a test computes the tag the UI writes; the input cannot be read back from it.
 */
public fun stableKey(raw: String): String {
    var hash = FNV_OFFSET
    for (byte in raw.encodeToByteArray()) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= FNV_PRIME
    }
    return hash.toULong().toString(16).padStart(16, '0')
}

private const val FNV_OFFSET: Long = -0x340d631b7bdddcdbL
private const val FNV_PRIME: Long = 0x100000001b3L
