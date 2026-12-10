package com.siw.plug.logic.utils.beatgrid

import android.content.Context
import android.net.Uri
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp

/** Low / mid / high amplitude envelopes (0..1 each) of a slice of a track, [BINS_PER_SECOND] bins per second. */
class WaveformBands(val low: FloatArray, val mid: FloatArray, val high: FloatArray, val startMs: Long) {
    val size: Int get() = low.size
    val endMs: Long get() = startMs + size * 1000L / BINS_PER_SECOND

    companion object {
        const val BINS_PER_SECOND = 50
    }
}

/** Splits a mono signal into low (< ~200 Hz), mid (~200 Hz to 2 kHz) and high bands with one-pole filters. */
class BandSplitter(sampleRate: Int, lowCutoffHz: Float = 200f, midCutoffHz: Float = 2_000f) {
    private val lowCoefficient = 1f - exp(-2f * PI.toFloat() * lowCutoffHz / sampleRate)
    private val midCoefficient = 1f - exp(-2f * PI.toFloat() * midCutoffHz / sampleRate)
    private var lowState = 0f
    private var midState = 0f

    /** Writes the absolute band values of [sample] into [out] (low, mid, high). */
    fun process(sample: Float, out: FloatArray) {
        lowState += lowCoefficient * (sample - lowState)
        midState += midCoefficient * (sample - midState)
        out[0] = abs(lowState)
        out[1] = abs(midState - lowState)
        out[2] = abs(sample - midState)
    }
}

object WaveformBandExtractor {
    private const val SAMPLE_RATE = 11_025

    /** Decodes [windowMs] of audio starting near [startMs] (the whole slice is bounded, so it loads quickly). */
    suspend fun bandsFrom(context: Context, uri: Uri, startMs: Long, windowMs: Long): WaveformBands {
        val framesPerBin = SAMPLE_RATE / WaveformBands.BINS_PER_SECOND
        val capacity = (windowMs * WaveformBands.BINS_PER_SECOND / 1000L).toInt() + 64
        var low = FloatArray(capacity)
        var mid = FloatArray(capacity)
        var high = FloatArray(capacity)
        var count = 0
        val splitter = BandSplitter(SAMPLE_RATE)
        val tmp = FloatArray(3)
        val peak = FloatArray(3)
        var framesInBin = 0
        val result = StreamingPcmDecoder(context, SAMPLE_RATE).decode(
            uri, startMs.coerceAtLeast(0L), startMs.coerceAtLeast(0L) + windowMs,
        ) { buffer, frames ->
            for (i in 0 until frames) {
                splitter.process(buffer[i], tmp)
                for (b in 0..2) if (tmp[b] > peak[b]) peak[b] = tmp[b]
                if (++framesInBin == framesPerBin) {
                    if (count == low.size) {
                        low = low.copyOf(count * 2); mid = mid.copyOf(count * 2); high = high.copyOf(count * 2)
                    }
                    low[count] = peak[0]; mid[count] = peak[1]; high[count] = peak[2]
                    count++
                    peak.fill(0f)
                    framesInBin = 0
                }
            }
        }
        return WaveformBands(
            WaveformPeakExtractor.normalize(low, count),
            WaveformPeakExtractor.normalize(mid, count),
            WaveformPeakExtractor.normalize(high, count),
            result.startOffsetMs,
        )
    }
}
