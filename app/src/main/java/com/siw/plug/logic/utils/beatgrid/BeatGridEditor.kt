package com.siw.plug.logic.utils.beatgrid

import kotlin.math.floor
import kotlin.math.roundToLong

/** Result of a manual edit saved as a user-authoritative grid: full confidence, uniform, bar anchored on beat 1. */
fun BeatGridAnalysis.asManualOverride(): BeatGridAnalysis = BeatGridAnalysis(
    hasRhythm = true, rawBpm = rawBpm, bpm = bpm, tempoRelation = tempoRelation, tempoConfidence = 1.0f,
    barBeats = barBeats, firstBeatMs = firstBeatMs, firstDownbeatMs = firstDownbeatMs, downbeatConfidence = 1.0f,
    gridMode = GridMode.UNIFORM, gridResidualMs = 0.0, beatsMs = beatsMs, phraseBeats = phraseBeats,
    introEndMs = introEndMs, outroStartMs = outroStartMs, integratedLufs = integratedLufs, durationMs = durationMs,
    analyzerVersion = analyzerVersion, isManualOverride = true,
)

/** Immutable editing state of a uniform beat grid; every operation returns a new instance. */
data class EditableBeatGrid(val bpm: Double, val firstBeatMs: Double, val beatsPerBar: Int = 4) {
    val periodMs: Double get() = 60_000.0 / bpm

    fun adjustBpm(delta: Double) = withBpm(Math.round((bpm + delta) * 100.0) / 100.0)

    fun doubled() = withBpm(bpm * 2.0)

    fun halved() = withBpm(bpm / 2.0)

    fun nudge(deltaMs: Double) = copy(firstBeatMs = firstBeatMs + deltaMs)

    fun setFirstBeat(positionMs: Double) = copy(firstBeatMs = positionMs.coerceAtLeast(0.0))

    /** Clamps the tempo to a sane range; the first-beat anchor stays where it is. */
    private fun withBpm(value: Double): EditableBeatGrid {
        val clamped = value.coerceIn(MIN_BPM, MAX_BPM)
        return copy(bpm = clamped)
    }

    /** Beat times within [fromMs, toMs]; the grid extends back before the first beat. */
    fun beatsBetween(fromMs: Double, toMs: Double): List<Beat> {
        if (toMs < fromMs) return emptyList()
        val first = floor((fromMs - firstBeatMs) / periodMs).toLong()
        val out = ArrayList<Beat>()
        var index = first
        while (true) {
            val time = firstBeatMs + index * periodMs
            if (time > toMs) break
            if (time >= fromMs) out += Beat(index, time, Math.floorMod(index, beatsPerBar.toLong()) == 0L)
            index++
        }
        return out
    }

    /** Applies this edit on top of the [base] analysis, rebuilding the beat array across the full duration. */
    fun toAnalysis(base: BeatGridAnalysis): BeatGridAnalysis {
        val period = periodMs
        val offset = ((firstBeatMs % period) + period) % period
        val count = if (base.durationMs > 0) floor((base.durationMs - offset) / period).toInt() + 1 else 0
        val beats = DoubleArray(count.coerceAtLeast(0)) { offset + it * period }
        val barMs = period * beatsPerBar
        val downbeat = ((firstBeatMs % barMs) + barMs) % barMs
        return BeatGridAnalysis(
            hasRhythm = true, rawBpm = bpm, bpm = bpm, tempoRelation = TempoRelation.NATIVE, tempoConfidence = 1.0f,
            barBeats = beatsPerBar, firstBeatMs = offset, firstDownbeatMs = downbeat, downbeatConfidence = 1.0f,
            gridMode = GridMode.UNIFORM, gridResidualMs = 0.0, beatsMs = beats, phraseBeats = base.phraseBeats,
            introEndMs = snapToBar(base.introEndMs, downbeat, barMs), outroStartMs = snapToBar(base.outroStartMs, downbeat, barMs),
            integratedLufs = base.integratedLufs, durationMs = base.durationMs, analyzerVersion = base.analyzerVersion, isManualOverride = true,
        )
    }

    /** Phrase markers follow the edited grid: moved to the nearest bar line so they stay beat-aligned. */
    private fun snapToBar(markerMs: Double?, downbeat: Double, barMs: Double): Double? =
        markerMs?.let { downbeat + Math.round((it - downbeat) / barMs) * barMs }.takeIf { it == null || it >= 0.0 }

    data class Beat(val index: Long, val timeMs: Double, val isDownbeat: Boolean)

    companion object {
        const val MIN_BPM = 30.0
        const val MAX_BPM = 300.0

        fun from(analysis: BeatGridAnalysis?, fallbackBpm: Double = 120.0) = if (analysis != null && analysis.hasRhythm) {
            EditableBeatGrid(analysis.bpm, analysis.firstDownbeatMs, analysis.barBeats)
        } else EditableBeatGrid(fallbackBpm, 0.0)

        /** Placeholder base for tracks with no analysis yet; only the duration is known. */
        fun emptyAnalysis(durationMs: Long) = BeatGridAnalysis(
            hasRhythm = false, rawBpm = 0.0, bpm = 0.0, tempoRelation = TempoRelation.NATIVE, tempoConfidence = 0f,
            barBeats = 4, firstBeatMs = 0.0, firstDownbeatMs = 0.0, downbeatConfidence = 0f,
            gridMode = GridMode.UNIFORM, gridResidualMs = 0.0, beatsMs = DoubleArray(0), phraseBeats = 16,
            introEndMs = null, outroStartMs = null, integratedLufs = null, durationMs = durationMs,
        )
    }
}

/**
 * Converts fractional drag distances into whole-millisecond grid shifts, carrying the sub-millisecond remainder
 * forward so slow drags neither stall nor drift.
 */
class DragOffsetAccumulator {
    private var remainderMs = 0.0

    /** Dragging right (positive [dxPx]) moves the grid later; returns the whole milliseconds to apply now. */
    fun add(dxPx: Float, msPerPx: Float): Double {
        remainderMs += dxPx.toDouble() * msPerPx
        val whole = kotlin.math.truncate(remainderMs)
        remainderMs -= whole
        return whole
    }

    fun reset() { remainderMs = 0.0 }
}

/** Averages the intervals between taps; a long pause starts a new measurement. */
class TapTempo(private val resetAfterMs: Long = 2_000L, private val maxTaps: Int = 8) {
    private val taps = ArrayDeque<Long>()

    /** Registers a tap at [nowMs] and returns the BPM estimate, or null until two taps exist. */
    fun tap(nowMs: Long): Double? {
        if (taps.isNotEmpty() && nowMs - taps.last() > resetAfterMs) taps.clear()
        taps.addLast(nowMs)
        while (taps.size > maxTaps) taps.removeFirst()
        if (taps.size < 2) return null
        val averageInterval = (taps.last() - taps.first()).toDouble() / (taps.size - 1)
        if (averageInterval <= 0.0) return null
        return (60_000.0 / averageInterval * 100.0).roundToLong() / 100.0
    }

    fun reset() = taps.clear()
}
