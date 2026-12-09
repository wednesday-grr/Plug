package com.siw.plug.logic.utils.beatgrid

import com.siw.plug.logic.utils.automix.BeatGrid
import com.siw.plug.logic.utils.automix.BeatGridConfidence
import com.siw.plug.logic.utils.automix.BeatPosition

/** How [BeatGridAnalysis.bpm] relates to the tempo the native engine measured. */
enum class TempoRelation { NATIVE, DOUBLED, HALVED }

/** UNIFORM: beats snapped to a perfect grid. ADAPTIVE: beats follow measured tempo drift. */
enum class GridMode { UNIFORM, ADAPTIVE }

/**
 * Final, cacheable beat grid. [bpm] and [beatsMs] are on the normalized (80-160 BPM) grid; [rawBpm]
 * and [tempoRelation] keep the measured tempo so a mixer can still half-time or double-time against it.
 */
class BeatGridAnalysis(
    val hasRhythm: Boolean,
    val rawBpm: Double,
    val bpm: Double,
    val tempoRelation: TempoRelation,
    val tempoConfidence: Float,
    val barBeats: Int,
    val firstBeatMs: Double,
    val firstDownbeatMs: Double,
    val downbeatConfidence: Float,
    val gridMode: GridMode,
    val gridResidualMs: Double,
    val beatsMs: DoubleArray,
    val phraseBeats: Int,
    val introEndMs: Double?,
    val outroStartMs: Double?,
    val integratedLufs: Double?,
    val durationMs: Long,
    val analyzerVersion: Int = BeatGridPostProcessor.ANALYZER_VERSION,
    val isManualOverride: Boolean = false,
) {
    /** The tempos this track can be mixed at without changing feel: half, native and double. */
    val equivalentBpms: List<Double>
        get() = if (!hasRhythm) emptyList() else listOf(bpm / 2.0, bpm, bpm * 2.0).map { Math.round(it * 100.0) / 100.0 }

    fun toAutomixBeatGrid(): BeatGrid? {
        if (!hasRhythm || beatsMs.size < 2) return null
        val period = 60_000.0 / bpm
        val downbeatIndex = BeatGridPostProcessor.nearestIndex(beatsMs, firstDownbeatMs)
        val positions = beatsMs.mapIndexed { index, time ->
            BeatPosition(index.toLong(), time, isDownbeat = (index - downbeatIndex) % barBeats == 0)
        }
        return BeatGrid(
            confidence = BeatGridConfidence(tempoConfidence.coerceIn(0f, 1f)),
            positions = positions,
            nominalPeriodMs = period,
            phaseOffsetMs = beatsMs[0],
            beatsPerBar = barBeats,
        )
    }

    override fun equals(other: Any?): Boolean = other is BeatGridAnalysis &&
        hasRhythm == other.hasRhythm && rawBpm == other.rawBpm && bpm == other.bpm &&
        tempoRelation == other.tempoRelation && barBeats == other.barBeats &&
        firstDownbeatMs == other.firstDownbeatMs && beatsMs.contentEquals(other.beatsMs) &&
        introEndMs == other.introEndMs && outroStartMs == other.outroStartMs &&
        integratedLufs == other.integratedLufs && durationMs == other.durationMs &&
        isManualOverride == other.isManualOverride
    override fun hashCode(): Int = 31 * bpm.hashCode() + beatsMs.contentHashCode()
}

object BeatGridPostProcessor {
    const val ANALYZER_VERSION = 1
    const val MIN_BPM = 80.0
    const val MAX_BPM = 160.0
    private const val UNIFORM_RESIDUAL_MS = 10.0
    private const val UNIFORM_MAX_DEVIATION_MS = 35.0
    private const val ADAPTIVE_HALF_WINDOW = 4

    fun process(raw: RawBeatGrid): BeatGridAnalysis {
        val duration = Math.round(raw.durationMs)
        if (!raw.hasRhythm || raw.beatsMs.size < 4 || !(raw.bpm > 0.0)) {
            return BeatGridAnalysis(
                hasRhythm = false, rawBpm = 0.0, bpm = 0.0, tempoRelation = TempoRelation.NATIVE,
                tempoConfidence = 0f, barBeats = 4, firstBeatMs = 0.0, firstDownbeatMs = 0.0,
                downbeatConfidence = 0f, gridMode = GridMode.UNIFORM, gridResidualMs = 0.0,
                beatsMs = DoubleArray(0), phraseBeats = raw.phraseBeats, introEndMs = null,
                outroStartMs = null, integratedLufs = raw.integratedLufs, durationMs = duration,
            )
        }

        val octave = octaveShift(raw.bpm)
        val folded = when {
            octave > 0 -> subdivide(raw.beatsMs, 1 shl octave)
            octave < 0 -> decimate(raw.beatsMs, 1 shl -octave, raw.downbeatPhase)
            else -> raw.beatsMs
        }
        val relation = when {
            octave > 0 -> TempoRelation.DOUBLED
            octave < 0 -> TempoRelation.HALVED
            else -> TempoRelation.NATIVE
        }
        val barBeats = when {
            octave >= 0 -> 4 shl octave
            else -> maxOf(1, 4 shr -octave)
        }

        val fit = fitLine(folded)
        val uniform = fit.residualRms <= UNIFORM_RESIDUAL_MS && fit.maxDeviation <= UNIFORM_MAX_DEVIATION_MS
        val beats: DoubleArray
        val bpm: Double
        if (uniform) {
            beats = DoubleArray(folded.size) { fit.intercept + fit.slope * it }
            bpm = 60_000.0 / fit.slope
        } else {
            beats = smoothAdaptive(folded)
            bpm = 60_000.0 / medianInterval(beats)
        }
        val downbeat = beats[nearestIndex(beats, raw.firstDownbeatMs)]

        return BeatGridAnalysis(
            hasRhythm = true,
            rawBpm = round2(raw.bpm),
            bpm = round2(bpm),
            tempoRelation = relation,
            tempoConfidence = raw.tempoConfidence.toFloat().coerceIn(0f, 1f),
            barBeats = barBeats,
            firstBeatMs = beats[0],
            firstDownbeatMs = downbeat,
            downbeatConfidence = raw.downbeatConfidence.toFloat().coerceIn(0f, 1f),
            gridMode = if (uniform) GridMode.UNIFORM else GridMode.ADAPTIVE,
            gridResidualMs = if (uniform) fit.residualRms else residualAgainstSmoothed(folded, beats),
            beatsMs = beats,
            phraseBeats = raw.phraseBeats,
            introEndMs = raw.introEndMs?.let { beats[nearestIndex(beats, it)] },
            outroStartMs = raw.outroStartMs?.let { beats[nearestIndex(beats, it)] },
            integratedLufs = raw.integratedLufs,
            durationMs = duration,
        )
    }

    /** Power-of-two exponent that folds [bpm] into [MIN_BPM, MAX_BPM): +1 doubles, -1 halves. */
    internal fun octaveShift(bpm: Double): Int {
        var value = bpm
        var shift = 0
        while (value < MIN_BPM) { value *= 2.0; shift++ }
        while (value >= MAX_BPM) { value /= 2.0; shift-- }
        return shift
    }

    internal fun subdivide(beats: DoubleArray, factor: Int): DoubleArray {
        val out = DoubleArray((beats.size - 1) * factor + 1)
        for (i in 0 until beats.size - 1) {
            val step = (beats[i + 1] - beats[i]) / factor
            for (k in 0 until factor) out[i * factor + k] = beats[i] + step * k
        }
        out[out.size - 1] = beats.last()
        return out
    }

    /** Keeps every [stride]th beat, starting so the downbeat stays on the kept grid. */
    internal fun decimate(beats: DoubleArray, stride: Int, downbeatPhase: Int): DoubleArray {
        val start = downbeatPhase.coerceAtLeast(0) % stride
        return DoubleArray((beats.size - start + stride - 1) / stride) { beats[start + it * stride] }
    }

    internal fun nearestIndex(beats: DoubleArray, timeMs: Double): Int {
        var lo = 0
        var hi = beats.size - 1
        while (lo < hi) {
            val mid = (lo + hi) ushr 1
            if (beats[mid] < timeMs) lo = mid + 1 else hi = mid
        }
        return if (lo > 0 && timeMs - beats[lo - 1] <= beats[lo] - timeMs) lo - 1 else lo
    }

    private class LineFit(val intercept: Double, val slope: Double, val residualRms: Double, val maxDeviation: Double)

    private fun fitLine(values: DoubleArray, from: Int = 0, to: Int = values.size): LineFit {
        val n = to - from
        var sx = 0.0; var sy = 0.0; var sxx = 0.0; var sxy = 0.0
        for (i in from until to) {
            val x = (i - from).toDouble()
            sx += x; sy += values[i]; sxx += x * x; sxy += x * values[i]
        }
        val den = n * sxx - sx * sx
        val slope = if (den == 0.0) 0.0 else (n * sxy - sx * sy) / den
        val intercept = (sy - slope * sx) / n
        var sq = 0.0
        var max = 0.0
        for (i in from until to) {
            val d = values[i] - (intercept + slope * (i - from))
            sq += d * d
            max = maxOf(max, kotlin.math.abs(d))
        }
        return LineFit(intercept, slope, kotlin.math.sqrt(sq / n), max)
    }

    /** Sliding local linear fit: removes jitter while following genuine tempo drift. */
    private fun smoothAdaptive(beats: DoubleArray): DoubleArray = DoubleArray(beats.size) { i ->
        val from = maxOf(0, i - ADAPTIVE_HALF_WINDOW)
        val to = minOf(beats.size, i + ADAPTIVE_HALF_WINDOW + 1)
        val fit = fitLine(beats, from, to)
        fit.intercept + fit.slope * (i - from)
    }

    private fun residualAgainstSmoothed(original: DoubleArray, smoothed: DoubleArray): Double {
        var sq = 0.0
        for (i in original.indices) sq += (original[i] - smoothed[i]).let { it * it }
        return kotlin.math.sqrt(sq / original.size)
    }

    private fun medianInterval(beats: DoubleArray): Double {
        val intervals = DoubleArray(beats.size - 1) { beats[it + 1] - beats[it] }.sorted()
        return intervals[intervals.size / 2]
    }

    private fun round2(value: Double): Double = Math.round(value * 100.0) / 100.0
}
