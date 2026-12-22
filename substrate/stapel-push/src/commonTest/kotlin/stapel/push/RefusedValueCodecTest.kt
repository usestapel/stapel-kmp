package stapel.push

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

/** The stored form of [RefusedValue]: printable, separators escaped, the earlier NUL form still read. */
class RefusedValueCodecTest {
    private val at = Instant.fromEpochMilliseconds(1_700_000_000_000)

    @Test
    fun separatorsAndPercentSignsInsideTheTextsRoundTrip() {
        for (value in listOf(RefusedValue("Mars/Olympus", at, "2.4.1 (812)"), RefusedValue("a|b%7C%25", at, "x|y%"), RefusedValue("de-DE", at, null))) {
            val stored = value.encode()
            assertTrue(stored.all { it >= ' ' }, "not printable: $stored")
            assertEquals(value, decodeRefusedValue(stored))
        }
    }

    @Test
    fun theNulSeparatedFormOfAnEarlierBuildIsRead() {
        assertEquals(RefusedValue("Mars/Olympus", at, "2.4.1"), decodeRefusedValue("1700000000000\u00002.4.1\u0000Mars/Olympus"))
        assertEquals(RefusedValue("de-DE", at, null), decodeRefusedValue("1700000000000\u0000\u0000de-DE"))
    }

    @Test
    fun anythingElseIsNoValue() {
        for (raw in listOf(null, "", "garbage", "x|y|z", "1|a|b|c", "1|a|%zz", "1|a|")) assertNull(decodeRefusedValue(raw), "read '$raw'")
    }
}
