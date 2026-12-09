package com.siw.plug.logic.utils.automix.stems

import kotlin.math.pow

/** Transition effect that can be applied to a single stem. */
enum class StemRoute(val id: String, val rings: Boolean = false) {
    NONE("none"),
    BASS_SWAP("bass_swap"),
    FILTER_SWEEP("filter_sweep"),
    ECHO_OUT("echo_out", rings = true),
    HIGH_PASS_INTRO("high_pass_intro"),
    REVERB_TAIL("reverb_tail", rings = true),
    TREMOLO_FADE("tremolo_fade"),
    RISE("rise");

    companion object {
        fun fromId(id: String?): StemRoute? = entries.firstOrNull { it.id == id }
    }
}

/** Which transition effect each stem family receives. */
data class StemRoutes(val vocal: StemRoute, val instrumental: StemRoute) {
    val anyActive get() = vocal != StemRoute.NONE || instrumental != StemRoute.NONE
    val ringsOut get() = (vocal.rings || instrumental.rings)

    companion object { val NONE = StemRoutes(StemRoute.NONE, StemRoute.NONE) }
}

/** Resolves user settings into stem routes and drives a [StemEffectProcessor] from the transition progress. */
object StemRouting {
    const val SAME = "same"
    const val MAX_TAIL_SECONDS = 2f
    const val TAIL_BEATS = 2f
    private const val ECHO_WET = 0.65f
    private const val ECHO_FEEDBACK = 0.45f
    private const val REVERB_WET = 0.7f
    private const val FILTER_OUT_START_HZ = 20f
    private const val FILTER_OUT_END_HZ = 3500f
    private const val FILTER_IN_START_HZ = 300f
    private const val FILTER_IN_END_HZ = 20_000f
    private const val TREMOLO_DEPTH = 0.25f

    /** Route implied by a transition style or additional-effect id; EQ transition maps onto the bass swap. */
    fun routeForId(id: String): StemRoute? = when (id) {
        "eq_transition" -> StemRoute.BASS_SWAP
        else -> StemRoute.fromId(id)?.takeIf { it != StemRoute.NONE }
    }

    /**
     * Vocal / instrumental preference values are [SAME] (follow the transition style), "none", or a route id.
     * Additional effects supply the base route when the style itself has none.
     */
    fun resolve(style: String, additionalEffects: Set<String>, vocalPref: String, instrumentalPref: String): StemRoutes {
        val base = routeForId(style) ?: additionalEffects.sorted().firstNotNullOfOrNull { routeForId(it) } ?: StemRoute.NONE
        fun pick(pref: String) = if (pref == SAME) base else StemRoute.fromId(pref) ?: base
        return StemRoutes(pick(vocalPref), pick(instrumentalPref))
    }

    fun tailFrames(routes: StemRoutes, bpm: Float?): Long {
        if (!routes.ringsOut) return 0L
        val beatSeconds = bpm?.takeIf { it.isFinite() && it in 30f..300f }?.let { 60f / it } ?: 0.5f
        val seconds = (beatSeconds * TAIL_BEATS).coerceIn(0.1f, MAX_TAIL_SECONDS)
        return (seconds * StemMath.SAMPLE_RATE).toLong()
    }

    private fun exp(start: Float, end: Float, v: Float) = start * (end / start).toDouble().pow(v.toDouble()).toFloat()

    /** Resets [p] to neutral and applies [route] for the given [progress] (0..1); no allocation. */
    fun configure(p: StemEffectProcessor, route: StemRoute, outgoing: Boolean, progress: Float, intensity: Float, bpm: Float) {
        p.highPassHz = 0f; p.lowPassHz = 0f; p.bassKeep = 1f; p.tremoloDepth = 0f
        p.echoWet = 0f; p.reverbWet = 0f; p.dry = 1f; p.send = 1f
        val v = progress.coerceIn(0f, 1f)
        val i = intensity.coerceIn(0f, 1f)
        when (route) {
            StemRoute.NONE -> Unit
            StemRoute.BASS_SWAP -> p.bassKeep = if (outgoing) 1f - i * v else 1f - i * (1f - v)
            StemRoute.FILTER_SWEEP ->
                if (outgoing) p.highPassHz = exp(FILTER_OUT_START_HZ, FILTER_OUT_END_HZ, v * i)
                else p.lowPassHz = exp(FILTER_IN_START_HZ, FILTER_IN_END_HZ, 1f - (1f - v) * i)
            StemRoute.HIGH_PASS_INTRO ->
                if (!outgoing) p.highPassHz = exp(FILTER_OUT_END_HZ, FILTER_OUT_START_HZ, v * i)
            StemRoute.RISE ->
                if (!outgoing) p.lowPassHz = exp(FILTER_IN_START_HZ, FILTER_IN_END_HZ, 1f - (1f - v) * i)
            StemRoute.ECHO_OUT -> if (outgoing) {
                val safeBpm = bpm.takeIf { it.isFinite() && it in 30f..300f } ?: 120f
                p.echoDelayFrames = (60f / safeBpm * 0.75f * StemMath.SAMPLE_RATE).toInt()
                p.echoFeedback = ECHO_FEEDBACK
                p.echoWet = ECHO_WET * i * v
            }
            StemRoute.REVERB_TAIL -> if (outgoing) p.reverbWet = REVERB_WET * i * v
            StemRoute.TREMOLO_FADE -> {
                val safeBpm = bpm.takeIf { it.isFinite() && it in 30f..300f } ?: 120f
                p.tremoloDepth = TREMOLO_DEPTH * i
                p.tremoloHz = safeBpm / 60f
            }
        }
    }
}
