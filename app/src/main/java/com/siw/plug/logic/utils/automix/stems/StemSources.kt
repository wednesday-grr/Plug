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
 * linear interpolation. Rates are limited to 0..[MAX_RATE]; all buffers are allocated up front.
 */
class VariableRateSource(
    private val inner: StemSource,
    private val rate: StemRate,
) : StemSource {
    private val buf = FloatArray((FETCH + 4) * 2)
    private val fetch = FloatArray(FETCH * 2)
    private var len = 0
    private var pos = 0.0
    private var frame = 0L

    override fun read(out: FloatArray, frames: Int): Int {
        for (n in 0 until frames) {
            if (pos.toInt() + 1 >= len) refill()
            val i = pos.toInt()
            val frac = (pos - i).toFloat()
            val o = n * 2
            out[o] = buf[i * 2] + (buf[(i + 1) * 2] - buf[i * 2]) * frac
            out[o + 1] = buf[i * 2 + 1] + (buf[(i + 1) * 2 + 1] - buf[i * 2 + 1]) * frac
            pos += rate.at(frame).coerceIn(0f, MAX_RATE)
            frame++
        }
        return frames
    }

    private fun refill() {
        val keepFrom = pos.toInt().coerceAtMost(len)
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
    }
}
