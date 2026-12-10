package com.siw.plug.logic.utils.automix

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin

/** Colour-coded transition categories; the ARGB values are shared by the overlay. */
enum class DesignCategory(val argb: Long) {
    VOLUME(0xFF00E5FF), EQ(0xFFFFD600), FILTER(0xFFFF4081), TIME(0xFFF5F5F5)
}

enum class VolumeMode(val label: String, val beatLocked: Boolean = false) {
    SMOOTH("Equal-power S-curve crossfade"),
    OVERLAP("Overlap (hold, then quick fade)"),
    CENTER_CUT("Center cut"),
    CUT_IN_FADE_OUT("Cut-in / fade-out"),
    ONE_BAR_FADE_IN_CUT_OUT("1-bar fade-in / cut-out", true),
    BAR_STEPPED("Bar-stepped fade", true),
    BEAT_GATE_HALF("Beat-quantized gate (1/2 beat)", true),
    BEAT_GATE_ONE("Beat-quantized gate (1 beat)", true),
    DOWNBEAT_CUT("Downbeat hard cut", true),
}

enum class EqMode(val label: String) {
    CENTER_SWAP("Center bass-swap"),
    END_SWAP("End bass-swap"),
    START_SWAP("Start bass-swap"),
    SMOOTH_3BAND("3-band smooth fade"),
    QUICK_CUT("Quick bass cut"),
    LONG_CUT("Long bass cut"),
    BASS_FADE_OUT("Bass fade-out"),
    NONE("None"),
}

enum class FilterMode(val label: String) {
    NONE("None"),
    LP_OUT("Low-pass out"),
    LP_IN("Low-pass in"),
    LP_IN_LP_OUT("Low-pass in + low-pass out"),
    LP_IN_HP_OUT("Low-pass in + high-pass out"),
    HP_OUT("High-pass out"),
    HP_IN("High-pass in"),
    HP_IN_HP_OUT("High-pass in + high-pass out"),
    HP_HALF_OUT("High-pass half-out"),
}

enum class TimeMode(
    val label: String,
    val beatFraction: Float = 0f,
    val echo: Boolean = false,
    val reverb: Boolean = false,
    val rings: Boolean = false,
) {
    NONE("None"),
    REVERB_OUT_CENTER("Reverb out (center)", reverb = true, rings = true),
    REVERB_CUT_END("Reverb cut (end)", reverb = true),
    REVERB_OUT("Reverb out", reverb = true, rings = true),
    ECHO_HALF_CUT("Echo 1/2 beat cut", 0.5f, echo = true),
    ECHO_HALF_OUT("Echo 1/2 beat out", 0.5f, echo = true, rings = true),
    ECHO_THREE_QUARTER_CUT("Echo 3/4 beat cut", 0.75f, echo = true),
    ECHO_THREE_QUARTER_OUT("Echo 3/4 beat out", 0.75f, echo = true, rings = true),
    ECHO_ONE_CUT("Echo 1 beat cut", 1f, echo = true),
    ECHO_ONE_OUT("Echo 1 beat out", 1f, echo = true, rings = true),
    DELAY_HALF_CUT("Delay 1/2 beat cut", 0.5f, echo = true),
}

/** Deformations measured from the decoded slices; null fields mean the preset curve is kept. */
data class AdaptiveShape(
    /** Progress at which the incoming vocal enters; the outgoing volume ducks around it. */
    val duckStart: Float? = null,
    val duckDepth: Float = 0f,
    /** Progress of the bar boundary where the incoming bass kicks in. */
    val bassAnchor: Float? = null,
    /** Exponent applied to filter progress: <1 sweeps early, >1 sweeps late. */
    val filterSlope: Float = 1f,
    val echoScale: Float = 1f,
)

/** The four independently chosen effect categories for one transition and the reasons the director gave. */
data class TransitionDesign(
    val volume: VolumeMode,
    val eq: EqMode,
    val filter: FilterMode,
    val time: TimeMode,
    val bpm: Float? = null,
    val clock: BeatClock? = null,
    val reasons: List<String> = emptyList(),
    val adaptive: AdaptiveShape? = null,
) {
    /** Compact lines shown in the transition info sheet. */
    fun summaryLines(): List<String> = listOf(
        "Volume: ${volume.label}",
        "EQ / bass: ${eq.label}",
        "Filter: ${filter.label}",
        "Time FX: ${time.label}" + (delayMs()?.let { " (${it.toInt()} ms tap)" } ?: ""),
    )

    fun delayMs(): Float? {
        val tempo = bpm?.takeIf { it.isFinite() && it in 30f..300f } ?: return null
        return time.beatFraction.takeIf { it > 0f }?.let { 60_000f / tempo * it }
    }

    /** Beats of ring-out the outgoing vocals keep after the deck handover. */
    val tailBeats: Float get() = if (time.rings) 2f else 0f
}

/** Beat grid in transition-elapsed milliseconds: a beat lands at [firstBeatMs] + n * [periodMs]. */
data class BeatClock(val firstBeatMs: Double, val periodMs: Double, val beatsPerBar: Int = 4) {
    val barMs get() = periodMs * beatsPerBar

    /** Elapsed times of bar boundaries strictly inside (0, [durationMs]). */
    fun barBoundaries(durationMs: Double): List<Double> {
        if (periodMs <= 0.0 || durationMs <= 0.0) return emptyList()
        val out = ArrayList<Double>()
        var t = firstBeatMs
        while (t < 0.0) t += barMs
        while (t < durationMs - MIN_EDGE_MS) {
            if (t > MIN_EDGE_MS) out += t
            t += barMs
        }
        return out
    }

    private companion object { const val MIN_EDGE_MS = 40.0 }
}

data class DeckDesign(
    val volume: Float = 1f,
    val bass: Float = 1f,
    val mid: Float = 1f,
    val high: Float = 1f,
    /** Cutoff in Hz, 0 when the filter is open. */
    val highPassHz: Float = 0f,
    val lowPassHz: Float = 0f,
    val filterQ: Float = 0.7071f,
    val echoWet: Float = 0f,
    val echoDry: Float = 1f,
    val echoFeedback: Float = 0f,
    val reverbWet: Float = 0f,
)

data class DesignFrame(val outgoing: DeckDesign, val incoming: DeckDesign)

object TransitionDesignMath {
    const val MICRO_RAMP_MS = 5.0
    const val MIN_HZ = 20f
    const val MAX_HZ = 20_000f
    private const val HP_OUT_END_HZ = 3500f
    private const val LP_IN_START_HZ = 300f
    private const val LP_OUT_END_HZ = 300f
    private const val ECHO_WET = 0.55f
    private const val REVERB_WET = 0.7f
    private const val ECHO_DRY_MUTE_START = 0.7f

    private fun smooth(x: Float) = x * x * (3f - 2f * x)
    private fun ramp(p: Float, from: Float, to: Float) =
        if (to <= from) (if (p >= to) 1f else 0f) else ((p - from) / (to - from)).coerceIn(0f, 1f)

    /** Smooth 0→1 step centred on [at] with [width], both in the same unit. */
    private fun step(x: Double, at: Double, width: Double): Float {
        val a = ((x - (at - width / 2.0)) / width).coerceIn(0.0, 1.0).toFloat()
        return smooth(a)
    }

    /** Equal-power pair for a position [x] in 0..1 so out² + in² == 1. */
    fun equalPower(x: Float): Pair<Float, Float> {
        val a = x.coerceIn(0f, 1f) * (PI / 2.0).toFloat()
        return cos(a) to sin(a)
    }

    /** Equal-power gains driven through an S-shaped position warp. */
    fun sCurve(p: Float): Pair<Float, Float> = equalPower(smooth(p.coerceIn(0f, 1f)))

    fun volume(mode: VolumeMode, p: Float, durationMs: Long, clock: BeatClock?): Pair<Float, Float> {
        val d = durationMs.coerceAtLeast(1L).toDouble()
        val t = p.coerceIn(0f, 1f) * d
        val rampMs = MICRO_RAMP_MS
        val bars = clock?.barBoundaries(d).orEmpty()
        return when (mode) {
            VolumeMode.SMOOTH -> sCurve(p)
            VolumeMode.OVERLAP -> {
                val out = equalPower(ramp(p, 0.6f, 1f)).first
                val inc = equalPower(ramp(p, 0f, 0.4f)).second
                out to inc
            }
            VolumeMode.CENTER_CUT -> {
                val s = step(t, d / 2.0, rampMs)
                equalPower(s)
            }
            VolumeMode.CUT_IN_FADE_OUT -> {
                val s = step(t, rampMs, rampMs)
                equalPower(ramp(p, 0f, 1f)).first to s
            }
            VolumeMode.ONE_BAR_FADE_IN_CUT_OUT -> {
                val bar = clock?.barMs?.takeIf { it > 0.0 && it < d * 0.8 } ?: (d * 0.25)
                val inc = equalPower(ramp(t.toFloat(), 0f, bar.toFloat())).second
                val out = 1f - step(t, bar, rampMs)
                out to inc
            }
            VolumeMode.BAR_STEPPED -> {
                if (bars.isEmpty()) return sCurve(p)
                val events = bars + (d - rampMs)
                var level = 0f
                events.forEach { at -> level += step(t, at, rampMs) / events.size }
                equalPower(level)
            }
            VolumeMode.BEAT_GATE_HALF, VolumeMode.BEAT_GATE_ONE -> {
                val (out, inc) = sCurve(p)
                val clk = clock ?: return out to inc
                val window = min(clk.barMs * 2.0, d * 0.5)
                if (t < d - window) return out to inc
                val period = clk.periodMs * if (mode == VolumeMode.BEAT_GATE_HALF) 0.5 else 1.0
                val phase = (((t - clk.firstBeatMs) % period) + period) % period
                val open = step(phase, 0.0, rampMs * 2) * (1f - step(phase, period / 2.0, rampMs))
                val enter = step(t, d - window, rampMs * 2)
                (out * (1f - enter + enter * open)) to inc
            }
            VolumeMode.DOWNBEAT_CUT -> {
                val cutAt = bars.firstOrNull { it >= d * 0.5 } ?: bars.lastOrNull() ?: (d * 0.5)
                equalPower(step(t, cutAt, rampMs))
            }
        }
    }

    /** Low-band (bass) gains, 0..1, for the outgoing and incoming deck. */
    fun eq(mode: EqMode, p: Float, centerAnchor: Float? = null): Pair<Float, Float> = when (mode) {
        EqMode.NONE -> 1f to 1f
        EqMode.CENTER_SWAP -> swap(p, centerAnchor ?: 0.5f)
        EqMode.END_SWAP -> swap(p, 0.85f)
        EqMode.START_SWAP -> swap(p, 0.15f)
        EqMode.SMOOTH_3BAND -> {
            // Equal-ratio (logarithmic) crossover: gain falls as 10^(-2.5 s) instead of linearly.
            val s = smooth(p)
            val out = ((10.0.pow(-2.5 * s) - 0.00316) / (1.0 - 0.00316)).toFloat().coerceIn(0f, 1f)
            val inc = ((10.0.pow(-2.5 * (1f - s)) - 0.00316) / (1.0 - 0.00316)).toFloat().coerceIn(0f, 1f)
            out to inc
        }
        EqMode.QUICK_CUT -> swap(p, 0.25f)
        EqMode.LONG_CUT -> (1f - smooth(ramp(p, 0.12f, 0.18f))) to smooth(ramp(p, 0.82f, 0.88f))
        EqMode.BASS_FADE_OUT -> (1f - smooth(p)) to 1f
    }

    private fun swap(p: Float, at: Float): Pair<Float, Float> {
        val s = smooth(ramp(p, at - SWAP_WIDTH / 2f, at + SWAP_WIDTH / 2f))
        return (1f - s) to s
    }

    private const val SWAP_WIDTH = 0.04f

    private fun mids(mode: EqMode, p: Float): Pair<Float, Float> {
        if (mode != EqMode.SMOOTH_3BAND) return 1f to 1f
        val s = smooth(p)
        return (1f - 0.5f * s) to (1f - 0.5f * (1f - s))
    }

    fun cutoff(startHz: Float, endHz: Float, p: Float): Float =
        (startHz * (endHz / startHz).toDouble().pow(p.coerceIn(0f, 1f).toDouble())).toFloat()

    private fun open(hz: Float, highPass: Boolean) = if (highPass) hz <= MIN_HZ * 1.15f else hz >= MAX_HZ * 0.9f

    /** Resonance bump that peaks mid-sweep so the sweep sounds musical rather than dull. */
    private fun resonance(p: Float) = (0.7071 + 1.4 * sin(PI * p.coerceIn(0f, 1f))).toFloat()

    private fun highPass(hz: Float) = if (open(hz, true)) 0f else hz
    private fun lowPass(hz: Float) = if (open(hz, false)) 0f else hz

    fun frame(design: TransitionDesign, p: Float, durationMs: Long): DesignFrame {
        val progress = p.coerceIn(0f, 1f)
        val shape = design.adaptive
        var (vOut, vIn) = volume(design.volume, progress, durationMs, design.clock)
        if (shape?.duckStart != null) vOut *= duckFactor(shape, progress)
        val (bOut, bIn) = eq(design.eq, progress, shape?.bassAnchor)
        val (mOut, mIn) = mids(design.eq, progress)
        var out = DeckDesign(volume = vOut, bass = bOut, mid = mOut, high = mOut)
        var inc = DeckDesign(volume = vIn, bass = bIn, mid = mIn, high = mIn)
        val q = resonance(progress)
        val fp = if (shape != null && shape.filterSlope != 1f) {
            progress.toDouble().pow(shape.filterSlope.toDouble()).toFloat()
        } else progress
        val outHp = highPass(cutoff(MIN_HZ, HP_OUT_END_HZ, fp))
        val outLp = lowPass(cutoff(MAX_HZ, LP_OUT_END_HZ, fp))
        val inLp = lowPass(cutoff(LP_IN_START_HZ, MAX_HZ, fp))
        val inHp = highPass(cutoff(HP_OUT_END_HZ, MIN_HZ, fp))
        when (design.filter) {
            FilterMode.NONE -> Unit
            FilterMode.LP_OUT -> out = out.copy(lowPassHz = outLp, filterQ = q)
            FilterMode.LP_IN -> inc = inc.copy(lowPassHz = inLp, filterQ = q)
            FilterMode.LP_IN_LP_OUT -> {
                out = out.copy(lowPassHz = outLp, filterQ = q); inc = inc.copy(lowPassHz = inLp, filterQ = q)
            }
            FilterMode.LP_IN_HP_OUT -> {
                out = out.copy(highPassHz = outHp, filterQ = q); inc = inc.copy(lowPassHz = inLp, filterQ = q)
            }
            FilterMode.HP_OUT -> out = out.copy(highPassHz = outHp, filterQ = q)
            FilterMode.HP_IN -> inc = inc.copy(highPassHz = inHp, filterQ = q)
            FilterMode.HP_IN_HP_OUT -> {
                out = out.copy(highPassHz = outHp, filterQ = q); inc = inc.copy(highPassHz = inHp, filterQ = q)
            }
            FilterMode.HP_HALF_OUT ->
                out = out.copy(highPassHz = highPass(cutoff(MIN_HZ, HP_OUT_END_HZ, fp * 0.5f)), filterQ = q)
        }
        out = applyTime(design.time, out, progress, shape?.echoScale ?: 1f)
        return DesignFrame(out, inc)
    }

    /** Dip of the outgoing deck while the incoming vocal enters: eases in, holds, eases out. */
    private fun duckFactor(shape: AdaptiveShape, p: Float): Float {
        val start = shape.duckStart ?: return 1f
        val w = smooth(ramp(p, start, start + 0.06f)) * (1f - smooth(ramp(p, start + 0.2f, start + 0.35f)))
        return 1f - shape.duckDepth * w
    }

    private fun applyTime(mode: TimeMode, deck: DeckDesign, p: Float, scale: Float = 1f): DeckDesign = when {
        mode == TimeMode.NONE -> deck
        mode.echo -> {
            val mute = smooth(ramp(p, ECHO_DRY_MUTE_START, 1f))
            val wet = scale * if (mode.rings) ECHO_WET * smooth(ramp(p, 0f, 0.85f)) else ECHO_WET * 0.8f * ramp(p, 0f, 0.5f)
            deck.copy(echoWet = wet, echoDry = 1f - mute, echoFeedback = if (mode == TimeMode.DELAY_HALF_CUT) 0.25f else 0.45f)
        }
        mode == TimeMode.REVERB_OUT_CENTER -> deck.copy(reverbWet = REVERB_WET * sin(PI * p).toFloat().coerceAtLeast(0f))
        mode == TimeMode.REVERB_CUT_END -> deck.copy(reverbWet = REVERB_WET * ramp(p, 0f, 0.9f))
        else -> deck.copy(reverbWet = REVERB_WET * smooth(ramp(p, 0f, 1f)))
    }

    /** Value of the colour-coded curve [category] for [deck] at [p] (0..1) used by the overlay. */
    fun level(design: TransitionDesign, category: DesignCategory, outgoing: Boolean, p: Float, durationMs: Long): Float {
        val f = frame(design, p, durationMs)
        val deck = if (outgoing) f.outgoing else f.incoming
        return when (category) {
            DesignCategory.VOLUME -> deck.volume
            DesignCategory.EQ -> deck.bass
            DesignCategory.FILTER -> filterAmount(deck, outgoing)
            DesignCategory.TIME -> max(deck.echoWet / ECHO_WET, deck.reverbWet / REVERB_WET).coerceIn(0f, 1f)
        }
    }

    /** 0 = filter open, 1 = fully closed, on a logarithmic frequency axis. */
    fun filterAmount(deck: DeckDesign, @Suppress("UNUSED_PARAMETER") outgoing: Boolean): Float {
        val span = ln(MAX_HZ / MIN_HZ)
        val hp = if (deck.highPassHz > 0f) ln(deck.highPassHz / MIN_HZ) / span else 0f
        val lp = if (deck.lowPassHz > 0f) ln(MAX_HZ / deck.lowPassHz) / span else 0f
        return max(hp, lp).coerceIn(0f, 1f)
    }
}

/** Camelot wheel helpers (e.g. "8A"). */
object CamelotKeys {
    private fun parse(key: String?): Pair<Int, Char>? {
        val k = key?.trim()?.uppercase() ?: return null
        if (k.length !in 2..3) return null
        val letter = k.last()
        val number = k.dropLast(1).toIntOrNull() ?: return null
        return if (number in 1..12 && (letter == 'A' || letter == 'B')) number to letter else null
    }

    /** True/false when both keys are known, null otherwise. */
    fun compatible(a: String?, b: String?): Boolean? {
        val x = parse(a) ?: return null
        val y = parse(b) ?: return null
        if (x == y) return true
        if (x.second == y.second) {
            val diff = abs(x.first - y.first)
            return diff == 1 || diff == 11
        }
        return x.first == y.first
    }
}

data class DirectorInput(
    val outgoingBpm: Float?,
    val incomingBpm: Float?,
    val outgoingKey: String?,
    val incomingKey: String?,
    val outgoingVocal: Float?,
    val incomingVocal: Float?,
    /** Incoming minus outgoing loudness in dB; positive means the energy rises. */
    val energyDeltaDb: Float?,
    val durationMs: Long,
    val clock: BeatClock?,
    val manualGrid: Boolean = false,
)

/** Picks the four-category effect combination for a transition from real track analysis. */
object AiTransitionDirector {
    const val FAST_BPM = 122f
    const val RISING_DB = 1.5f
    const val STRONG_RISE_DB = 3f
    const val DENSE_VOCAL = 0.55f
    const val MAX_TEMPO_GAP = 0.15f

    fun plan(input: DirectorInput): TransitionDesign {
        val reasons = ArrayList<String>()
        val bpm = input.outgoingBpm?.takeIf { it.isFinite() && it in 30f..300f }
        val incomingBpm = input.incomingBpm?.takeIf { it.isFinite() && it in 30f..300f }
        val clock = input.clock
        val gridLocked = clock != null && clock.periodMs > 0.0
        val tempoGap = if (bpm != null && incomingBpm != null) abs(bpm - incomingBpm) / bpm else null
        val tempoClose = tempoGap == null || tempoGap <= MAX_TEMPO_GAP
        val fast = (bpm != null && bpm >= FAST_BPM) || (incomingBpm != null && incomingBpm >= FAST_BPM)
        val delta = input.energyDeltaDb
        val rising = delta != null && delta >= RISING_DB
        val vocalOut = input.outgoingVocal ?: 0f
        val vocalIn = input.incomingVocal ?: 0f
        val bothVocal = vocalOut >= DENSE_VOCAL && vocalIn >= DENSE_VOCAL
        val vocalHeavy = vocalOut >= DENSE_VOCAL || vocalIn >= DENSE_VOCAL
        val keys = CamelotKeys.compatible(input.outgoingKey, input.incomingKey)
        val clash = keys == false

        val volume: VolumeMode
        val eq: EqMode
        if (gridLocked && tempoClose && (fast || rising) && !(vocalHeavy && !fast)) {
            volume = when {
                delta != null && delta >= STRONG_RISE_DB -> VolumeMode.DOWNBEAT_CUT
                delta != null && delta <= -RISING_DB && fast -> VolumeMode.BEAT_GATE_ONE
                else -> VolumeMode.BAR_STEPPED
            }
            eq = EqMode.CENTER_SWAP
            reasons += "Energy/tempo " + (if (fast) "fast (${(bpm ?: incomingBpm)?.toInt()} BPM)" else "rising") +
                " with a locked beat grid → ${volume.label} + ${eq.label}."
        } else {
            volume = VolumeMode.SMOOTH
            eq = EqMode.SMOOTH_3BAND
            reasons += when {
                !gridLocked -> "No reliable beat grid → equal-power S-curve + 3-band smooth fade."
                !tempoClose -> "Tempo gap is large → equal-power S-curve + 3-band smooth fade."
                vocalHeavy -> "Vocal-heavy boundary → equal-power S-curve + 3-band smooth fade."
                else -> "Slow / steady energy → equal-power S-curve + 3-band smooth fade."
            }
        }

        var time = TimeMode.NONE
        var filter = FilterMode.NONE
        if ((clash || bothVocal) && bpm != null) {
            time = when {
                bothVocal && bpm >= FAST_BPM -> TimeMode.ECHO_HALF_OUT
                bothVocal -> TimeMode.ECHO_THREE_QUARTER_OUT
                bpm >= FAST_BPM -> TimeMode.ECHO_HALF_OUT
                else -> TimeMode.REVERB_OUT
            }
            filter = if (clash) FilterMode.LP_IN_HP_OUT else FilterMode.HP_OUT
            reasons += (if (clash) "Camelot keys clash (${input.outgoingKey} → ${input.incomingKey})" else "Dense vocals on both tracks") +
                " → ${time.label} on the outgoing vocal and ${filter.label} on the instrumental bed."
        } else if (clash || bothVocal) {
            time = TimeMode.REVERB_OUT
            filter = FilterMode.LP_IN_HP_OUT
            reasons += "Key clash / dense vocals without a tempo → ${time.label} with ${filter.label}."
        }
        reasons += if (gridLocked) {
            (if (input.manualGrid) "Curves, bass-swap steps and delay taps snap to the manual Beat Grid."
            else "Curves, bass-swap steps and delay taps snap to the detected Beat Grid.")
        } else "Without a beat grid the curves follow the transition timeline."
        return TransitionDesign(volume, eq, filter, time, bpm, clock, reasons)
    }
}
