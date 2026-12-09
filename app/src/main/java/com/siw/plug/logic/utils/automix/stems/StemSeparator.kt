package com.siw.plug.logic.utils.automix.stems

import java.util.concurrent.CancellationException

/** Sequential 44.1 kHz stereo float source. Implementations must never block the audio thread. */
interface StereoPcmSource {
    /** Reads up to [maxFrames] frames into [left]/[right]; returns frames read or -1 at end of stream. */
    fun read(left: FloatArray, right: FloatArray, maxFrames: Int): Int
}

class StemChannels(val left: FloatArray, val right: FloatArray)

/** Receives separated audio in order. Arrays are in [StemEntry.STEMS] order (vocals, drums, bass, other); [count] valid frames from index 0. */
interface StemSink {
    fun write(stems: Array<StemChannels>, count: Int)
}

/** A fixed-window 4-stem separation network. Outputs are in [HtdemucsSeparator.MODEL_ORDER]: drums, bass, other, vocals. */
interface StemSeparationModel : AutoCloseable {
    /** Separates exactly [HtdemucsSeparator.SEGMENT_FRAMES] frames; [out] holds one buffer pair per stem. */
    fun infer(left: FloatArray, right: FloatArray, out: Array<StemChannels>)
}

/**
 * Streaming 4-stem separation with the model's fixed 7.8 s window. Consecutive windows overlap by 0.5 s and are
 * joined with a linear overlap-add crossfade; memory is bounded by one window regardless of track length, and
 * cancellation is checked between windows.
 */
class HtdemucsSeparator(private val model: StemSeparationModel) {
    /** Returns the number of 44.1 kHz frames produced per stem. */
    fun separate(
        source: StereoPcmSource,
        sink: StemSink,
        isCancelled: () -> Boolean = { false },
        onProgress: (framesDone: Long) -> Unit = {},
    ): Long {
        val n = SEGMENT_FRAMES
        val overlap = OVERLAP_FRAMES
        val stride = n - overlap
        val inL = FloatArray(n)
        val inR = FloatArray(n)
        val raw = Array(MODEL_ORDER.size) { StemChannels(FloatArray(n), FloatArray(n)) }
        val carry = Array(MODEL_ORDER.size) { StemChannels(FloatArray(overlap), FloatArray(overlap)) }
        val emit = Array(MODEL_ORDER.size) { StemChannels(FloatArray(n), FloatArray(n)) }
        val tmpL = FloatArray(n)
        val tmpR = FloatArray(n)

        var filled = 0
        var segmentStart = 0L
        var totalInput = 0L
        var emitted = 0L
        var eof = false
        var first = true

        while (true) {
            if (isCancelled()) throw CancellationException("Stem separation cancelled")
            while (!eof && filled < n) {
                val got = source.read(tmpL, tmpR, n - filled)
                if (got < 0) { eof = true; break }
                System.arraycopy(tmpL, 0, inL, filled, got)
                System.arraycopy(tmpR, 0, inR, filled, got)
                filled += got
                totalInput += got
            }
            val available = totalInput - segmentStart
            if (available <= 0) break
            if (filled < n) {
                java.util.Arrays.fill(inL, filled, n, 0f)
                java.util.Arrays.fill(inR, filled, n, 0f)
            }
            val last = eof && available <= n
            model.infer(inL, inR, raw)
            if (isCancelled()) throw CancellationException("Stem separation cancelled")

            val count = if (last) available.toInt() else stride
            for (s in raw.indices) {
                combine(raw[s].left, carry[s].left, emit[s].left, count, overlap, stride, first, last)
                combine(raw[s].right, carry[s].right, emit[s].right, count, overlap, stride, first, last)
            }
            // Model order is drums, bass, other, vocals; the sink wants vocals, drums, bass, other.
            val sinkOrder = arrayOf(emit[VOCALS_INDEX], emit[0], emit[1], emit[2])
            sink.write(sinkOrder, count)
            emitted += count
            onProgress(emitted)
            if (last) break

            // Slide by one stride; the last [overlap] input frames become the head of the next window.
            System.arraycopy(inL, stride, inL, 0, overlap)
            System.arraycopy(inR, stride, inR, 0, overlap)
            filled = overlap
            segmentStart += stride
            first = false
        }
        return emitted
    }

    /** Builds the final frames for this window: faded-in head + previous tail, then refreshes the tail. */
    private fun combine(
        raw: FloatArray, carry: FloatArray, out: FloatArray, count: Int, overlap: Int, stride: Int,
        first: Boolean, last: Boolean,
    ) {
        for (i in 0 until count) {
            var v = raw[i]
            if (i < overlap && !first) {
                val fadeIn = (i + 0.5f) / overlap
                v = v * fadeIn + carry[i]
            }
            out[i] = v
        }
        if (!last) for (i in 0 until overlap) {
            carry[i] = raw[stride + i] * (1f - (i + 0.5f) / overlap)
        }
    }

    companion object {
        const val SEGMENT_FRAMES = 343_980
        const val OVERLAP_FRAMES = 22_050
        /** Output stem order of the network. */
        val MODEL_ORDER = listOf("drums", "bass", "other", "vocals")
        const val VOCALS_INDEX = 3
    }
}
