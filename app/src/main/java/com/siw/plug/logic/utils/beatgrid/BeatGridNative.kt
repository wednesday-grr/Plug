package com.siw.plug.logic.utils.beatgrid

import androidx.annotation.Keep

/** One tempo hypothesis from the native autocorrelation stage. */
data class TempoCandidate(val bpm: Double, val strength: Double)

/** Unprocessed output of the native engine, exactly as measured (no octave folding or smoothing). */
class RawBeatGrid(
    val hasRhythm: Boolean,
    val bpm: Double,
    val tempoConfidence: Double,
    val downbeatPhase: Int,
    val downbeatConfidence: Double,
    val firstBeatMs: Double,
    val firstDownbeatMs: Double,
    val integratedLufs: Double?,
    val durationMs: Double,
    val introEndMs: Double?,
    val outroStartMs: Double?,
    val phraseBeats: Int,
    val gridResidualMs: Double,
    val candidates: List<TempoCandidate>,
    val beatsMs: DoubleArray,
)

/** JNI bridge to `libplug_beatgrid.so`. Sessions are streaming: feed chunks, finish once. */
@Keep
internal object BeatGridNative {
    private const val HEADER = 16

    private val loaded: Boolean by lazy {
        try {
            System.loadLibrary("plug_beatgrid")
            true
        } catch (_: UnsatisfiedLinkError) {
            false
        }
    }

    val isAvailable: Boolean get() = loaded

    class Session internal constructor(private var handle: Long) : AutoCloseable {
        fun feed(samples: FloatArray, count: Int) {
            check(handle != 0L) { "Session is closed" }
            nativeFeed(handle, samples, count)
        }

        fun finish(): RawBeatGrid {
            check(handle != 0L) { "Session is closed" }
            return parse(nativeFinish(handle))
        }

        override fun close() {
            if (handle != 0L) {
                nativeDestroy(handle)
                handle = 0L
            }
        }
    }

    fun open(sampleRate: Int): Session {
        check(isAvailable) { "libplug_beatgrid is not available on this device" }
        return Session(nativeCreate(sampleRate))
    }

    internal fun parse(values: DoubleArray): RawBeatGrid {
        require(values.size >= HEADER) { "Truncated beat grid result" }
        val candidateCount = values[14].toInt()
        val beatCount = values[15].toInt()
        require(candidateCount >= 0 && beatCount >= 0 && values.size == HEADER + 2 * candidateCount + beatCount) {
            "Inconsistent beat grid result size"
        }
        val candidates = List(candidateCount) {
            TempoCandidate(values[HEADER + 2 * it], values[HEADER + 2 * it + 1])
        }
        val beatStart = HEADER + 2 * candidateCount
        return RawBeatGrid(
            hasRhythm = values[0] == 1.0,
            bpm = values[2],
            tempoConfidence = values[3],
            downbeatPhase = values[4].toInt(),
            downbeatConfidence = values[5],
            firstBeatMs = values[6],
            firstDownbeatMs = values[7],
            integratedLufs = if (values[1] == 1.0) values[8] else null,
            durationMs = values[9],
            introEndMs = values[10].takeIf { it >= 0.0 },
            outroStartMs = values[11].takeIf { it >= 0.0 },
            phraseBeats = values[12].toInt(),
            gridResidualMs = values[13],
            candidates = candidates,
            beatsMs = values.copyOfRange(beatStart, beatStart + beatCount),
        )
    }

    @Keep private external fun nativeCreate(sampleRate: Int): Long
    @Keep private external fun nativeFeed(handle: Long, samples: FloatArray, count: Int)
    @Keep private external fun nativeFinish(handle: Long): DoubleArray
    @Keep private external fun nativeDestroy(handle: Long)
}
