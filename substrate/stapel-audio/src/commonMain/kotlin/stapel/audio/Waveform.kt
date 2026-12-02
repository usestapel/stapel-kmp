package stapel.audio

import kotlin.math.abs
import kotlin.math.max
import kotlin.time.Duration

/**
 * [levels] (amplitudes 0..1, e.g. [RecordedAudio.levels]) as exactly [buckets] bars, each the peak of
 * its share of the input, normalised so the loudest bar is 1. Fewer inputs than buckets repeat inputs
 * (the bars stretch); an empty or silent input gives all zeros. Negative and NaN inputs count as 0.
 */
public fun waveformOf(levels: List<Float>, buckets: Int): List<Float> {
    require(buckets > 0) { "buckets must be positive, got $buckets" }
    return bucketPeaks(levels.size, buckets) { i -> sanitizeLevel(levels[i]) }
}

/**
 * Decoded 16-bit PCM [samples] (any channel layout already mixed down) as exactly [buckets] bars, each
 * the peak absolute sample of its share, normalised so the loudest bar is 1.
 */
public fun waveformOfPcm16(samples: ShortArray, buckets: Int): List<Float> {
    require(buckets > 0) { "buckets must be positive, got $buckets" }
    return bucketPeaks(samples.size, buckets) { i -> abs(samples[i].toInt()).toFloat() }
}

private inline fun bucketPeaks(size: Int, buckets: Int, value: (Int) -> Float): List<Float> {
    if (size == 0) return List(buckets) { 0f }
    val peaks = FloatArray(buckets)
    for (b in 0 until buckets) {
        val from = (b.toLong() * size / buckets).toInt()
        val to = max(from + 1, ((b + 1).toLong() * size / buckets).toInt())
        var peak = 0f
        for (i in from until to) peak = max(peak, value(i))
        peaks[b] = peak
    }
    val loudest = peaks.max()
    return if (loudest <= 0f) List(buckets) { 0f } else peaks.map { it / loudest }
}

/** A level clamped to 0..1, NaN as 0. */
internal fun sanitizeLevel(level: Float): Float = if (level.isNaN()) 0f else level.coerceIn(0f, 1f)

/**
 * A bounded amplitude trace: at most [capacity] values covering everything added. When full, the
 * trace halves its resolution — adjacent pairs merge into their peak and each value then covers twice
 * as many samples — so memory stays fixed however long the recording runs.
 */
internal class LevelTrace(private val capacity: Int, private val sampleInterval: Duration) {
    init {
        require(capacity >= 2 && capacity % 2 == 0) { "capacity must be even and at least 2" }
    }

    private val slots = ArrayList<Float>(capacity)
    private var stride = 1
    private var pending = 0f
    private var pendingCount = 0

    /** Samples added so far. */
    var count: Int = 0
        private set

    /** Adds one sample. */
    fun add(level: Float) {
        count++
        pending = max(pending, sanitizeLevel(level))
        pendingCount++
        if (pendingCount < stride) return
        slots.add(pending)
        pending = 0f
        pendingCount = 0
        if (slots.size < capacity) return
        for (i in 0 until capacity / 2) slots[i] = max(slots[2 * i], slots[2 * i + 1])
        while (slots.size > capacity / 2) slots.removeAt(slots.size - 1)
        stride *= 2
    }

    /**
     * The trace: full slots, then the partial slot being filled (when it holds samples). Never more
     * than `capacity` values: the slots are compacted as soon as they fill.
     */
    fun values(): List<Float> = if (pendingCount > 0) slots + pending else slots.toList()

    /** The time each value covers. */
    val interval: Duration get() = sampleInterval * stride
}
