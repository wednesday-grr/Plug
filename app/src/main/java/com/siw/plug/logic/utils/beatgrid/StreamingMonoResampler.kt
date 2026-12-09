package com.siw.plug.logic.utils.beatgrid

/**
 * Streaming mono resampler that averages the input over each output sample's span (a box filter).
 * Equal rates pass samples through unchanged; down-conversion is anti-aliased well enough for
 * onset analysis; up-conversion holds values.
 */
internal class StreamingMonoResampler(inputRate: Int, outputRate: Int) {
    private val step = inputRate.toDouble() / outputRate
    private var accumulated = 0.0
    private var needed = step

    init {
        require(inputRate > 0 && outputRate > 0)
    }

    fun push(sample: Float, sink: (Float) -> Unit) {
        var remaining = 1.0
        while (remaining > 1e-12) {
            val take = minOf(remaining, needed)
            accumulated += sample * take
            needed -= take
            remaining -= take
            if (needed <= 1e-12) {
                sink((accumulated / step).toFloat())
                accumulated = 0.0
                needed = step
            }
        }
    }
}

/** Collects samples into a reusable fixed-size chunk and hands each full chunk to [sink]. */
internal class ChunkWriter(chunkFrames: Int, private val sink: (FloatArray, Int) -> Unit) {
    private val chunk = FloatArray(chunkFrames)
    private var filled = 0
    var totalFrames = 0L
        private set

    fun push(sample: Float) {
        chunk[filled++] = sample
        totalFrames++
        if (filled == chunk.size) flush()
    }

    fun flush() {
        if (filled > 0) {
            sink(chunk, filled)
            filled = 0
        }
    }
}
