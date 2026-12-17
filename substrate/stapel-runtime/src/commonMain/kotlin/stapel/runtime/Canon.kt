package stapel.runtime

import kotlin.concurrent.atomics.AtomicBoolean
import kotlin.concurrent.atomics.AtomicInt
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
    private val over = AtomicInt(0)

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

    /** Distinct reports past the cap: counted, not kept and not logged. */
    internal val suppressed: Int get() = over.load()

    /** Forgets [reported] (a test kit, between tests). */
    public fun clear() {
        seen.store(emptyList())
        over.store(0)
    }

    /**
     * Reports one violation about [subject] (an event, mark or catalogue name): throws under [strict], else
     * logs `stapel.canon <subject>: <what>` once (a repeat of the same line is not logged again). Past 200
     * distinct lines nothing more is kept or logged: the first one over the cap logs a single
     * `stapel.canon further violations suppressed` line, the rest are only counted.
     *
     * @throws IllegalArgumentException under [strict].
     */
    public fun report(subject: String, what: String) {
        val line = "$CANON_LOG_TAG $subject: $what"
        if (strict) throw IllegalArgumentException(line)
        while (true) {
            val current = seen.load()
            if (line in current) return
            if (current.size >= REPORTED_CAP) {
                if (over.fetchAndAdd(1) == 0) {
                    logger.error(CANON_LOG_TAG) { "$CANON_LOG_TAG further violations suppressed (the first $REPORTED_CAP distinct ones were logged)" }
                }
                return
            }
            if (seen.compareAndSet(current, current + line)) break
        }
        logger.error(CANON_LOG_TAG) { line }
    }
}

/**
 * A stable key for [raw] (an opaque session id, a server-issued record id, a composite id that is not
 * key-shaped): 16 lower-case hex characters of its 64-bit FNV-1a hash. The same input gives the same key on
 * every platform, so a test computes the tag the UI writes.
 *
 * **High-entropy ids only.** The hash is unsalted and fast: it hides an id that is long and random (a
 * session token id, a UUID), but anyone can hash every candidate of a small space and match the key, so a
 * phone number, an e-mail address, a small integer or a sequential id is read back from it in seconds.
 * Never hash a phone number, an e-mail or a sequential id into a tag; key such an element by something
 * that is not personal (its position, an opaque server id) or leave it unkeyed.
 *
 * Contract check: an input that is all digits (a sequential id, a bare phone number), phone-shaped
 * (`+7 (999) 123-45-67`: 7+ digits with only `+ ()-.` and spaces) or contains `@` (an e-mail) is reported
 * through [CanonViolations] (a test kit throws; an app logs one `stapel.canon stableKey` line, never the
 * input) and still hashed, so an app is never crashed by it.
 */
public fun stableKey(raw: String): String {
    lowEntropyShape(raw)?.let { CanonViolations.report("stableKey", "the input looks like $it; hash only high-entropy ids (an unsalted hash of it can be brute-forced)") }
    return fnv1a64(raw)
}

/** What kind of low-entropy value [raw] looks like (`"a sequential id"`, …), or null. */
internal fun lowEntropyShape(raw: String): String? = when {
    raw.isNotEmpty() && raw.all { it in '0'..'9' } -> "a number or a sequential id"
    '@' in raw -> "an e-mail address"
    raw.count { it in '0'..'9' } >= 7 && raw.all { it in '0'..'9' || it in PHONE_PUNCTUATION } -> "a phone number"
    else -> null
}

private const val PHONE_PUNCTUATION = "+ ()-."

/** 64-bit FNV-1a of [raw]'s UTF-8 bytes as 16 lower-case hex characters (no contract check). */
internal fun fnv1a64(raw: String): String {
    var hash = FNV_OFFSET
    for (byte in raw.encodeToByteArray()) {
        hash = hash xor (byte.toLong() and 0xFF)
        hash *= FNV_PRIME
    }
    return hash.toULong().toString(16).padStart(16, '0')
}

private const val FNV_OFFSET: Long = -0x340d631b7bdddcdbL
private const val FNV_PRIME: Long = 0x100000001b3L
