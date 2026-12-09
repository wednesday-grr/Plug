package com.siw.plug.logic.utils.automix.stems

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

enum class StemEffect(val id: String) {
    INSTRUMENTAL_DROP("instrumental_drop"),
    INSTRUMENTAL_FADE("instrumental_fade"),
    VOCAL_TO_INSTRUMENTAL("vocal_to_instrumental"),
    INSTRUMENTAL_TO_VOCAL("instrumental_to_vocal"),
    /** Outgoing stems slow to a stop in lockstep; the incoming deck takes over at the end. */
    VINYL_BRAKE("vinyl_brake"),
}

/**
 * Linear gains of the stem groups in a stem transition. "Instrumental" is the drums + other bed; the bass stem has its
 * own gain (defaulting to the instrumental's) so a bass swap can be automated independently.
 */
data class StemGains(
    val aVocal: Float, val aInstrumental: Float, val bVocal: Float, val bInstrumental: Float,
    val aBass: Float = aInstrumental, val bBass: Float = bInstrumental,
) {
    /** Number of stem groups (vocal, instrumental incl. bass) per deck that are audible. */
    val activeSources: Int
        get() = (if (aVocal > ACTIVE_THRESHOLD) 1 else 0) + (if (maxOf(aInstrumental, aBass) > ACTIVE_THRESHOLD) 1 else 0) +
            (if (bVocal > ACTIVE_THRESHOLD) 1 else 0) + (if (maxOf(bInstrumental, bBass) > ACTIVE_THRESHOLD) 1 else 0)

    companion object { const val ACTIVE_THRESHOLD = 1e-3f }
}

/** Per-stem automation curves for the four stem transitions. Progress runs 0 (outgoing track only) to 1 (incoming track only). */
object StemTransitionMath {
    /** Minimum time over which any gain may fall to zero; shorter edges would click. */
    const val MIN_EDGE_MS = 20f

    private fun ramp(p: Float, from: Float, to: Float): Float = ((p - from) / (to - from)).coerceIn(0f, 1f)
    private fun smooth(x: Float) = x * x * (3f - 2f * x)
    private fun fadeOut(p: Float, from: Float, to: Float) = cos(ramp(p, from, to) * PI.toFloat() / 2f).coerceIn(0f, 1f)
    private fun fadeIn(p: Float, from: Float, to: Float) = sin(ramp(p, from, to) * PI.toFloat() / 2f).coerceIn(0f, 1f)
    private fun hold(p: Float, from: Float, to: Float) = smooth(ramp(p, from, to))

    /** Where in the transition the instrumental drop lands. */
    const val DROP_POINT = 0.75f

    /** Level trim (-4.5 dB) applied to the summed stems for the whole transition, easing in over the edge ramps. */
    const val HEADROOM_TRIM = 0.60f
    /** Smallest bass-swap crossover width as a fraction of the transition. */
    const val BASS_SWAP_MIN_WIDTH = 0.03f
    const val DEFAULT_BRAKE_START = 0.8f
    const val BRAKE_MIN_RATE = 0.15f

    /** 0 until [brakeStart], then 1 by the end of the transition. */
    fun brakeProgress(progress: Float, brakeStart: Float): Float {
        val start = brakeStart.coerceIn(0f, 0.99f)
        return ((progress - start) / (1f - start)).coerceIn(0f, 1f)
    }

    /** Playback rate of the outgoing stems during a vinyl brake. */
    fun brakeRate(progress: Float, brakeStart: Float): Float =
        1f + (BRAKE_MIN_RATE - 1f) * brakeProgress(progress, brakeStart)

    /** Summed-mix trim: unity at the transition edges, [HEADROOM_TRIM] in the middle. */
    fun headroom(edgeFactor: Float): Float = 1f - (1f - HEADROOM_TRIM) * edgeFactor.coerceIn(0f, 1f)

    /**
     * Applies a club-style bass swap to [base]: the outgoing bass stem stays at full level until the crossover (the
     * middle of the transition) and the incoming bass takes over, with a smooth ramp at least [MIN_EDGE_MS] wide.
     */
    fun bassSwap(base: StemGains, progress: Float, intensity: Float, durationFrames: Long): StemGains {
        val i = intensity.coerceIn(0f, 1f)
        val minWidth = MIN_EDGE_MS * StemMath.SAMPLE_RATE / 1000f / durationFrames.coerceAtLeast(1L)
        val w = maxOf(BASS_SWAP_MIN_WIDTH, minWidth)
        val s = hold(progress, 0.5f - w, 0.5f + w)
        return base.copy(
            aBass = base.aBass * (1f - i) + (1f - s) * i,
            bBass = base.bBass * (1f - i) + s * i,
        )
    }

    fun gains(effect: StemEffect, progress: Float, brakeStart: Float = DEFAULT_BRAKE_START): StemGains {
        val p = progress.coerceIn(0f, 1f)
        return when (effect) {
            StemEffect.VINYL_BRAKE -> {
                val out = 1f - brakeProgress(p, brakeStart)
                StemGains(aVocal = out, aInstrumental = out, bVocal = 0f, bInstrumental = 0f)
            }
            // Outgoing vocal leaves first, both instrumentals cross over the whole transition, incoming vocal arrives last.
            StemEffect.INSTRUMENTAL_FADE -> StemGains(
                aVocal = fadeOut(p, 0f, 0.4f), aInstrumental = fadeOut(p, 0f, 1f),
                bVocal = fadeIn(p, 0.5f, 1f), bInstrumental = fadeIn(p, 0f, 1f),
            )
            // Outgoing instrumental is held, then cut as the incoming instrumental lands on the drop point.
            StemEffect.INSTRUMENTAL_DROP -> StemGains(
                aVocal = fadeOut(p, 0f, 0.25f), aInstrumental = 1f - hold(p, DROP_POINT - 0.02f, DROP_POINT + 0.02f),
                bVocal = fadeIn(p, DROP_POINT + 0.1f, 1f), bInstrumental = hold(p, DROP_POINT - 0.02f, DROP_POINT + 0.02f),
            )
            // Outgoing vocal exits early; only instrumentals overlap until the incoming vocal enters at the end.
            StemEffect.VOCAL_TO_INSTRUMENTAL -> StemGains(
                aVocal = fadeOut(p, 0f, 0.3f), aInstrumental = fadeOut(p, 0.3f, 1f),
                bVocal = fadeIn(p, 0.85f, 1f), bInstrumental = fadeIn(p, 0.3f, 1f),
            )
            // Outgoing instrumental exits first leaving its vocal exposed; incoming instrumental then arrives under it
            // before the outgoing vocal leaves and the incoming vocal enters.
            StemEffect.INSTRUMENTAL_TO_VOCAL -> StemGains(
                aVocal = fadeOut(p, 0.55f, 0.7f), aInstrumental = fadeOut(p, 0f, 0.35f),
                bVocal = fadeIn(p, 0.75f, 1f), bInstrumental = fadeIn(p, 0.5f, 0.8f),
            )
        }
    }

    /** Largest possible vocal overlap (A vocal * B vocal) over the transition, sampled; used to keep vocals from clashing. */
    fun peakVocalOverlap(effect: StemEffect, steps: Int = 200): Float =
        (0..steps).maxOf { gains(effect, it / steps.toFloat()).let { g -> minOf(g.aVocal, g.bVocal) } }
}

/** Transparent safety limiter for the summed mix: identity below the knee, smooth tanh-style saturation above it. */
object StemSoftLimiter {
    private const val KNEE = 0.9f

    fun process(x: Float): Float {
        val a = kotlin.math.abs(x)
        if (a <= KNEE) return x
        val over = (a - KNEE) / (1f - KNEE)
        val limited = KNEE + (1f - KNEE) * kotlin.math.tanh(over)
        return if (x < 0) -limited else limited
    }
}

/** Deck gains while a stem player owns the middle of a transition: decks only sound in the edge ramps. */
object StemHandOver {
    data class DeckGains(val outgoing: Float, val incoming: Float)

    /** Null until the player has produced audible output, so callers keep the normal deck envelope. */
    fun deckGains(playedFrames: Long, totalFrames: Long, edgeFrames: Long): DeckGains? {
        if (totalFrames <= 0L || playedFrames <= 0L || edgeFrames <= 0L) return null
        val played = playedFrames.coerceAtMost(totalFrames)
        val outgoing = 1f - (played.toFloat() / edgeFrames).coerceIn(0f, 1f)
        val incoming = 1f - ((totalFrames - played).toFloat() / edgeFrames).coerceIn(0f, 1f)
        return DeckGains(outgoing, incoming)
    }
}
