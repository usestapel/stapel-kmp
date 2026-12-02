package stapel.audio

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.milliseconds

class WaveformTest {
    @Test
    fun bucketsArePeaksNormalisedToTheLoudest() {
        assertEquals(listOf(0.5f, 1f, 0.25f), waveformOf(listOf(0.1f, 0.2f, 0.4f, 0.1f, 0.05f, 0.1f), 3))
    }

    @Test
    fun unevenSharesCoverEveryInputOnce() {
        // 5 inputs over 2 buckets: [0, 2) and [2, 5).
        assertEquals(listOf(0.5f, 1f), waveformOf(listOf(0.2f, 0.4f, 0.1f, 0.8f, 0.3f), 2))
    }

    @Test
    fun fewerInputsThanBucketsStretch() {
        assertEquals(listOf(0.5f, 0.5f, 1f, 1f), waveformOf(listOf(0.3f, 0.6f), 4))
    }

    @Test
    fun silenceAndEmptyAreZeros() {
        assertEquals(listOf(0f, 0f, 0f), waveformOf(emptyList(), 3))
        assertEquals(listOf(0f, 0f), waveformOf(listOf(0f, 0f, 0f), 2))
        assertEquals(listOf(0f, 1f), waveformOf(listOf(Float.NaN, -1f, 0.5f, 7f), 2), "NaN and negatives are 0, above 1 is 1")
    }

    @Test
    fun pcmUsesAbsolutePeaks() {
        val samples = shortArrayOf(100, -200, 50, 0, Short.MIN_VALUE, 16384, -8192, 0)
        assertEquals(listOf(200f / 32768, 50f / 32768, 1f, 8192f / 32768), waveformOfPcm16(samples, 4))
    }

    @Test
    fun bucketsMustBePositive() {
        assertFailsWith<IllegalArgumentException> { waveformOf(listOf(1f), 0) }
    }

    @Test
    fun theTraceHalvesItsResolutionInsteadOfGrowing() {
        val trace = LevelTrace(capacity = 4, sampleInterval = 100.milliseconds)
        listOf(0.1f, 0.2f, 0.3f).forEach(trace::add)
        assertEquals(listOf(0.1f, 0.2f, 0.3f), trace.values())
        trace.add(0.4f)
        assertEquals(listOf(0.2f, 0.4f), trace.values(), "full: pairs merge into their peak")
        assertEquals(200.milliseconds, trace.interval)
        trace.add(0.9f)
        assertEquals(listOf(0.2f, 0.4f, 0.9f), trace.values(), "a partial slot is visible")
        trace.add(0.5f)
        assertEquals(listOf(0.2f, 0.4f, 0.9f), trace.values(), "the slot holds the peak of its two samples")
        trace.add(0.7f)
        trace.add(0.8f)
        assertEquals(listOf(0.4f, 0.9f), trace.values())
        assertEquals(400.milliseconds, trace.interval)
        assertEquals(8, trace.count)
        repeat(1000) { trace.add(0.1f) }
        assertEquals(true, trace.values().size <= 4)
    }
}
