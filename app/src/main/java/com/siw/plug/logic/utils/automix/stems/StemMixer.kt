package com.siw.plug.logic.utils.automix.stems

import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

/** Seekable reader of a cached 16-bit little-endian interleaved stereo stem file. Reads past the end return silence. */
class StemPcmReader(file: File) : Closeable, StemSource {
    private val raf = RandomAccessFile(file, "r")
    val totalFrames: Long = raf.length() / BYTES_PER_FRAME
    private var bytes = ByteArray(0)

    fun seekToFrame(frame: Long) {
        raf.seek(frame.coerceIn(0L, totalFrames) * BYTES_PER_FRAME)
    }

    /** Fills [out] with [frames] stereo float frames in [-1, 1]; returns frames of real data read (rest is zero). */
    override fun read(out: FloatArray, frames: Int): Int {
        val readFrames = fillBytes(frames)
        for (i in 0 until readFrames * 2) out[i] = pcmAt(i) / 32768f
        out.fill(0f, readFrames * 2, frames * 2)
        return readFrames
    }

    /** Same as [read] but yields raw 16-bit samples, avoiding a float round trip for the time-stretcher. */
    fun readPcm16(out: ShortArray, frames: Int): Int {
        val readFrames = fillBytes(frames)
        for (i in 0 until readFrames * 2) out[i] = pcmAt(i)
        out.fill(0, readFrames * 2, frames * 2)
        return readFrames
    }

    private fun pcmAt(i: Int): Short = (((bytes[i * 2 + 1].toInt()) shl 8) or (bytes[i * 2].toInt() and 0xFF)).toShort()

    private fun fillBytes(frames: Int): Int {
        if (bytes.size < frames * BYTES_PER_FRAME) bytes = ByteArray(frames * BYTES_PER_FRAME)
        var got = 0
        val want = frames * BYTES_PER_FRAME
        while (got < want) {
            val n = raf.read(bytes, got, want - got)
            if (n <= 0) break
            got += n
        }
        return got / BYTES_PER_FRAME
    }

    override fun close() = raf.close()

    companion object { const val BYTES_PER_FRAME = 4 }
}

/** One stereo stem source for the mixer. */
interface StemSource {
    fun read(out: FloatArray, frames: Int): Int
}

/** Silence. */
object SilentStemSource : StemSource {
    override fun read(out: FloatArray, frames: Int): Int { out.fill(0f, 0, frames * 2); return frames }
}

/** Sample-wise sum of two stems (drums + other form the instrumental bed). */
class SumStemSource(private val first: StemSource, private val second: StemSource) : StemSource {
    private var scratch = FloatArray(0)

    override fun read(out: FloatArray, frames: Int): Int {
        if (scratch.size < frames * 2) scratch = FloatArray(frames * 2)
        val a = first.read(out, frames)
        val b = second.read(scratch, frames)
        for (i in 0 until frames * 2) out[i] += scratch[i]
        return maxOf(a, b)
    }
}

/**
 * Six-source mixer: per deck a vocal stem, an instrumental bed (drums + other) and a bass stem. Gains come from
 * [gainsAt], evaluated per frame index and linearly interpolated within [GAIN_BLOCK] frames, so there are no
 * per-buffer volume steps. The summed output always passes through the soft limiter; headroom trim is part of the gains.
 */
class StemMixer(
    private val aVocal: StemSource,
    private val aInstrumental: StemSource,
    private val aBass: StemSource,
    private val bVocal: StemSource,
    private val bInstrumental: StemSource,
    private val bBass: StemSource,
    private val gainsAt: (frameIndex: Long) -> StemGains,
) {
    /** Four-source form: no separate bass stems. */
    constructor(
        aVocal: StemSource, aInstrumental: StemSource, bVocal: StemSource, bInstrumental: StemSource,
        gainsAt: (frameIndex: Long) -> StemGains,
    ) : this(aVocal, aInstrumental, SilentStemSource, bVocal, bInstrumental, SilentStemSource, gainsAt)

    private val bufs = Array(6) { FloatArray(0) }
    private var frameIndex = 0L
    private var prev: StemGains = gainsAt(0)

    /** Number of sources that contributed non-zero gain in the last [mix] call. Never reports more than were mixed. */
    var lastActiveSources = 0
        private set

    fun mix(out: FloatArray, frames: Int) {
        if (bufs[0].size < frames * 2) for (i in 0 until 6) bufs[i] = FloatArray(frames * 2)
        aVocal.read(bufs[0], frames); aInstrumental.read(bufs[1], frames); aBass.read(bufs[2], frames)
        bVocal.read(bufs[3], frames); bInstrumental.read(bufs[4], frames); bBass.read(bufs[5], frames)
        var maxActive = 0
        var f = 0
        while (f < frames) {
            val n = minOf(GAIN_BLOCK, frames - f)
            val next = gainsAt(frameIndex + n)
            maxActive = maxOf(maxActive, next.activeSources, prev.activeSources)
            for (k in 0 until n) {
                val t = (k + 1) / n.toFloat()
                val g0 = lerp(prev.aVocal, next.aVocal, t)
                val g1 = lerp(prev.aInstrumental, next.aInstrumental, t)
                val g2 = lerp(prev.aBass, next.aBass, t)
                val g3 = lerp(prev.bVocal, next.bVocal, t)
                val g4 = lerp(prev.bInstrumental, next.bInstrumental, t)
                val g5 = lerp(prev.bBass, next.bBass, t)
                val i = (f + k) * 2
                for (c in 0..1) {
                    val j = i + c
                    out[j] = StemSoftLimiter.process(
                        bufs[0][j] * g0 + bufs[1][j] * g1 + bufs[2][j] * g2 +
                            bufs[3][j] * g3 + bufs[4][j] * g4 + bufs[5][j] * g5,
                    )
                }
            }
            prev = next
            f += n
            frameIndex += n
        }
        lastActiveSources = maxActive
    }

    private fun lerp(a: Float, b: Float, t: Float) = a + (b - a) * t

    companion object { const val GAIN_BLOCK = 64 }
}