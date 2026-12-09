package com.siw.plug.logic.utils.beatgrid

import android.content.Context
import android.net.Uri
import kotlin.math.abs

/**
 * Amplitude envelope of a slice of a track: [peaks] holds one 0..1 value per 1/[BINS_PER_SECOND] s,
 * the first covering [startMs].
 */
class WaveformPeaks(val peaks: FloatArray, val startMs: Long) {
    val endMs: Long get() = startMs + peaks.size * 1000L / BINS_PER_SECOND

    fun amplitudeAt(timeMs: Float): Float? {
        if (timeMs < startMs) return null
        return peaks.getOrNull(((timeMs - startMs) * BINS_PER_SECOND / 1000f).toInt())
    }

    /**
     * True when the view around [positionMs] would leave this slice. Slice edges that coincide with the start
     * or end of the track never require a reload.
     */
    fun needsReload(positionMs: Long, durationMs: Long, marginMs: Long): Boolean {
        val tooEarly = startMs > 0 && positionMs - marginMs < startMs
        val tooLate = endMs + 1_000L < durationMs && positionMs + marginMs > endMs
        return tooEarly || tooLate
    }

    companion object {
        const val BINS_PER_SECOND = 50
    }
}

/**
 * Decodes only a window around the playhead (seek, then decode a few tens of seconds) so the waveform
 * appears in a fraction of a second regardless of track length.
 */
object WaveformPeakExtractor {
    const val HALF_WINDOW_MS = 15_000L
    private const val SAMPLE_RATE = 11_025

    suspend fun peaksAround(context: Context, uri: Uri, centerMs: Long): WaveformPeaks {
        val requestedStart = (centerMs - HALF_WINDOW_MS).coerceAtLeast(0L)
        val framesPerBin = SAMPLE_RATE / WaveformPeaks.BINS_PER_SECOND
        val capacity = (2 * HALF_WINDOW_MS * WaveformPeaks.BINS_PER_SECOND / 1000L).toInt() + 64
        var bins = FloatArray(capacity)
        var binCount = 0
        var binMax = 0f
        var framesInBin = 0
        val result = StreamingPcmDecoder(context, SAMPLE_RATE).decode(
            uri, requestedStart, centerMs + HALF_WINDOW_MS,
        ) { buffer, frames ->
            for (i in 0 until frames) {
                val value = abs(buffer[i])
                if (value > binMax) binMax = value
                if (++framesInBin == framesPerBin) {
                    if (binCount == bins.size) bins = bins.copyOf(bins.size * 2)
                    bins[binCount++] = binMax
                    binMax = 0f
                    framesInBin = 0
                }
            }
        }
        if (framesInBin > 0) {
            if (binCount == bins.size) bins = bins.copyOf(bins.size + 1)
            bins[binCount++] = binMax
        }
        return WaveformPeaks(normalize(bins, binCount), result.startOffsetMs)
    }

    /** Scales to 0..1 with a high percentile so one transient does not flatten the rest of the window. */
    internal fun normalize(bins: FloatArray, count: Int): FloatArray {
        if (count == 0) return FloatArray(0)
        val sorted = bins.copyOf(count).also { it.sort() }
        val top = sorted[(count * 0.98f).toInt().coerceAtMost(count - 1)].takeIf { it > 0f }
            ?: sorted[count - 1].takeIf { it > 0f } ?: 1f
        return FloatArray(count) { (bins[it] / top).coerceIn(0f, 1f) }
    }
}
