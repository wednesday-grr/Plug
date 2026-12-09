package com.siw.plug.logic.utils.automix.stems

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToLong
import kotlin.math.sqrt

/**
 * Pitch-preserving time-stretch (WSOLA) of the incoming vocal, instrumental and bass stems, with a variable speed so
 * the tempo can be ramped back to native. The stems are processed as one 6-channel signal (three stereo pairs): grain
 * positions are searched on the combined signal and shared by every channel, so all stems are cut and overlapped
 * identically and stay sample-locked to one another.
 *
 * [speedAt] receives the output frame index (0 = first frame produced) and returns the playback speed there
 * (1.1 consumes 10% more input than output). The three [StemSource] views share one block: [vocals] must be read
 * first, then [accompaniment] and [bass] with the same frame count.
 */
class StemTempoStretcher(
    private val vocalReader: StemSource,
    private val accompanimentReader: StemSource,
    private val bassReader: StemSource,
    private val speedAt: (outputFrame: Long) -> Float,
) {
    private val window = FloatArray(GRAIN) { (0.5 * (1.0 - cos(2.0 * PI * it / GRAIN))).toFloat() }
    private var input = FloatArray((GRAIN + 8 * SEARCH.toInt()) * CHANNELS)
    private var inputStart = 0L
    private var inputFrames = 0
    private val chunkV = FloatArray(CHUNK * 2)
    private val chunkA = FloatArray(CHUNK * 2)
    private val chunkB = FloatArray(CHUNK * 2)

    private var out = FloatArray(GRAIN * 4 * CHANNELS)
    private var outFrames = 0
    private val tail = FloatArray(HOP * CHANNELS)
    private var started = false
    private var previousStart = 0L
    private var position = 0.0
    private var emitted = 0L
    private var block = FloatArray(0)
    private var blockFrames = 0

    /** Nominal input frame the next grain is centred on; advances by speed x output frames. */
    val inputPosition: Double get() = position

    val vocals: StemSource = object : StemSource {
        override fun read(out: FloatArray, frames: Int): Int {
            produce(frames)
            copy(out, frames, 0)
            return frames
        }
    }

    val accompaniment: StemSource = object : StemSource {
        override fun read(out: FloatArray, frames: Int): Int {
            copy(out, frames, 2)
            return frames
        }
    }

    val bass: StemSource = object : StemSource {
        override fun read(out: FloatArray, frames: Int): Int {
            copy(out, frames, 4)
            return frames
        }
    }

    private fun copy(dst: FloatArray, frames: Int, firstChannel: Int) {
        val n = min(frames, blockFrames)
        for (f in 0 until n) {
            dst[f * 2] = block[f * CHANNELS + firstChannel]
            dst[f * 2 + 1] = block[f * CHANNELS + firstChannel + 1]
        }
        dst.fill(0f, n * 2, frames * 2)
    }

    private fun produce(frames: Int) {
        while (outFrames < frames) synthesizeGrain()
        if (block.size < frames * CHANNELS) block = FloatArray(frames * CHANNELS)
        System.arraycopy(out, 0, block, 0, frames * CHANNELS)
        blockFrames = frames
        System.arraycopy(out, frames * CHANNELS, out, 0, (outFrames - frames) * CHANNELS)
        outFrames -= frames
    }

    private fun ensure(endExclusive: Long) {
        while (inputStart + inputFrames < endExclusive) {
            // Past the end of a stem the readers return silence, so the stretcher is never starved.
            vocalReader.read(chunkV, CHUNK)
            accompanimentReader.read(chunkA, CHUNK)
            bassReader.read(chunkB, CHUNK)
            if ((inputFrames + CHUNK) * CHANNELS > input.size) {
                input = input.copyOf(max(input.size * 2, (inputFrames + CHUNK) * CHANNELS))
            }
            for (f in 0 until CHUNK) {
                val o = (inputFrames + f) * CHANNELS
                input[o] = chunkV[f * 2]; input[o + 1] = chunkV[f * 2 + 1]
                input[o + 2] = chunkA[f * 2]; input[o + 3] = chunkA[f * 2 + 1]
                input[o + 4] = chunkB[f * 2]; input[o + 5] = chunkB[f * 2 + 1]
            }
            inputFrames += CHUNK
        }
    }

    private fun trim(keepFrom: Long) {
        val drop = (keepFrom - inputStart).coerceIn(0L, inputFrames.toLong()).toInt()
        if (drop < CHUNK) return
        System.arraycopy(input, drop * CHANNELS, input, 0, (inputFrames - drop) * CHANNELS)
        inputStart += drop
        inputFrames -= drop
    }

    private fun mono(abs: Long): Float {
        val o = ((abs - inputStart) * CHANNELS).toInt()
        return input[o] + input[o + 1] + input[o + 2] + input[o + 3] + input[o + 4] + input[o + 5]
    }

    /** Normalised correlation of the grain starting at [s] with the natural continuation of the previous grain. */
    private fun score(s: Long, reference: Long): Double {
        var dot = 0.0
        var energy = 1e-9
        var i = 0
        while (i < HOP) {
            val c = mono(s + i)
            dot += c * mono(reference + i)
            energy += c * c
            i += CORRELATION_STRIDE
        }
        return dot / sqrt(energy)
    }

    private fun chooseStart(target: Long): Long {
        ensure(target + SEARCH + GRAIN)
        val reference = previousStart + HOP
        var best = target
        var bestScore = score(target, reference)
        // Candidates are visited nearest-first with a strict improvement test, so unit speed reproduces the input.
        for (d in 1..SEARCH) {
            for (s in longArrayOf(target + d, target - d)) {
                if (s < 0L) continue
                val v = score(s, reference)
                if (v > bestScore + 1e-9) { bestScore = v; best = s }
            }
        }
        return best
    }

    private fun synthesizeGrain() {
        val start = if (!started) 0L else chooseStart(position.roundToLong().coerceAtLeast(0L))
        ensure(start + GRAIN)
        val base = ((start - inputStart) * CHANNELS).toInt()
        if (out.size < (outFrames + HOP) * CHANNELS) out = out.copyOf(out.size * 2)
        for (i in 0 until HOP) for (c in 0 until CHANNELS) {
            val head = input[base + i * CHANNELS + c] * (if (started) window[i] else 1f)
            out[(outFrames + i) * CHANNELS + c] = (if (started) tail[i * CHANNELS + c] else 0f) + head
        }
        for (i in 0 until HOP) for (c in 0 until CHANNELS) {
            tail[i * CHANNELS + c] = input[base + (HOP + i) * CHANNELS + c] * window[HOP + i]
        }
        position += speedAt(emitted).coerceIn(MIN_SPEED, MAX_SPEED) * HOP
        outFrames += HOP
        emitted += HOP
        started = true
        previousStart = start
        trim(start - 2 * SEARCH - 1)
    }

    companion object {
        const val CHANNELS = 6
        const val GRAIN = 1024
        const val HOP = GRAIN / 2
        const val SEARCH = 256L
        const val MIN_SPEED = 0.5f
        const val MAX_SPEED = 2f
        private const val CHUNK = 1024
        private const val CORRELATION_STRIDE = 4
    }
}
