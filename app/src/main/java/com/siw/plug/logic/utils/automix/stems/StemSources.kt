package com.siw.plug.logic.utils.automix.stems

/** Per-frame value supplier that avoids boxing on the audio thread. */
fun interface StemRate {
    fun at(frame: Long): Float
}

/** Sets up a [StemEffectProcessor] for the chunk starting at [frame] of the transition. */
fun interface StemEffectConfigurator {
    fun configure(processor: StemEffectProcessor, frame: Long)
}

/** Runs [inner] through [processor] in [CHUNK] frame pieces, re-configuring the processor before each piece. */
class ProcessedStemSource(
    private val inner: StemSource,
    private val processor: StemEffectProcessor,
    private val configurator: StemEffectConfigurator,
) : StemSource {
    private val scratch = FloatArray(CHUNK * 2)
    private var frame = 0L

    override fun read(out: FloatArray, frames: Int): Int {
        val got = inner.read(out, frames)
        var done = 0
        while (done < frames) {
            val n = minOf(CHUNK, frames - done)
            System.arraycopy(out, done * 2, scratch, 0, n * 2)
            configurator.configure(processor, frame)
            processor.process(scratch, n)
            System.arraycopy(scratch, 0, out, done * 2, n * 2)
            done += n
            frame += n
        }
        return got
    }

    companion object { const val CHUNK = 128 }
}

/**
 * Plays [inner] at a time-varying [rate] (1 = normal, <1 = slower and lower pitched, like a stopping platter) using
 * 4-point Catmull-Rom cubic interpolation. Rates are limited to 0..[MAX_RATE]; all buffers are allocated up front.
 */
class VariableRateSource(
    private val inner: StemSource,
    private val rate: StemRate,
) : StemSource {
    // Frame 0 of the buffer is the "previous" sample for the first interpolation point (silence at stream start).
    private val buf = FloatArray((FETCH + 4) * 2)
    private val fetch = FloatArray(FETCH * 2)
    private var len = 1
    private var pos = 1.0
    private var frame = 0L

    override fun read(out: FloatArray, frames: Int): Int {
        for (n in 0 until frames) {
            if (pos.toInt() + 2 >= len) refill()
            val i = pos.toInt()
            val t = (pos - i).toFloat()
            val o = n * 2
            for (c in 0..1) {
                out[o + c] = cubic(buf[(i - 1) * 2 + c], buf[i * 2 + c], buf[(i + 1) * 2 + c], buf[(i + 2) * 2 + c], t)
            }
            pos += rate.at(frame).coerceIn(0f, MAX_RATE)
            frame++
        }
        return frames
    }

    private fun refill() {
        val keepFrom = (pos.toInt() - 1).coerceIn(0, len)
        val keep = len - keepFrom
        if (keep > 0) System.arraycopy(buf, keepFrom * 2, buf, 0, keep * 2)
        pos -= keepFrom
        len = keep
        inner.read(fetch, FETCH)
        System.arraycopy(fetch, 0, buf, len * 2, FETCH * 2)
        len += FETCH
    }

    companion object {
        const val FETCH = 1024
        const val MAX_RATE = 2f

        /** Catmull-Rom interpolation between [p1] and [p2] at fraction [t]; [p0] and [p3] are the outer neighbours. */
        fun cubic(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float =
            0.5f * (2f * p1 + (p2 - p0) * t + (2f * p0 - 5f * p1 + 4f * p2 - p3) * t * t +
                (3f * p1 - p0 - 3f * p2 + p3) * t * t * t)
    }
}