package com.siw.plug.logic.utils.automix

import android.net.Uri
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlin.math.roundToInt

/** One deck as shown in the transition overlay. */
internal data class OverlayDeck(
    val mediaId: String,
    val title: String?,
    val artist: String?,
    val artworkUri: Uri?,
    val uri: Uri?,
    val bpm: Float?,
    val camelotKey: String?,
    val durationMs: Long,
    val positionMs: Long,
)

/** Everything the Now Playing overlay needs while an AutoMix transition is running. */
internal data class TransitionOverlayState(
    val generation: Long,
    val outgoing: OverlayDeck,
    val incoming: OverlayDeck,
    val progress: Float,
    val transitionMs: Long,
    val bars: Int,
    val effectIds: List<String>,
    val timing: OverlayTiming? = null,
    val liveLevels: AutomationLevels? = null,
    val curve: List<AutomationLevels> = emptyList(),
)

/** One deck's beat grid expressed in track time. */
internal data class OverlayBeatGrid(val firstBeatMs: Double, val periodMs: Double)

/**
 * The exact slices being played. The outgoing slice is [outgoingStartMs]..[outgoingEndMs]; the incoming slice
 * starts at the phase-aligned [incomingStartMs] and spans [incomingSpanMs] of track time ([speed] x faster than real time).
 * [publishedAtMs] is [android.os.SystemClock.elapsedRealtime] at publication and [playing] tells whether progress advances.
 */
internal data class OverlayTiming(
    val outgoingStartMs: Long,
    val outgoingEndMs: Long,
    val incomingStartMs: Long,
    val incomingSpanMs: Long,
    val speed: Float,
    val outgoingGrid: OverlayBeatGrid?,
    val incomingGrid: OverlayBeatGrid?,
    val publishedAtMs: Long,
    val playing: Boolean,
)

/** Process-wide hand-off from [AutomixPlayer] to the UI; the app runs in a single process. */
internal object TransitionOverlayBus {
    private val mutableState = MutableStateFlow<TransitionOverlayState?>(null)
    val state: StateFlow<TransitionOverlayState?> = mutableState

    fun publish(state: TransitionOverlayState?) {
        mutableState.value = state
    }
}

internal object TransitionOverlayMath {
    /** Transition length in whole 4/4 bars at [bpm], at least 1; 0 when the tempo is unknown. */
    fun bars(transitionMs: Long, bpm: Float?): Int {
        if (bpm == null || bpm <= 0f || transitionMs <= 0L) return 0
        val barMs = 4f * 60_000f / bpm
        return (transitionMs / barMs).roundToInt().coerceAtLeast(1)
    }
}

/**
 * Gain envelopes (0..1) drawn over the waveforms. In AI-design mode highs = volume (cyan), bass = EQ (yellow),
 * mids = filter openness (magenta) and time = reverb/echo send (white).
 */
internal data class AutomationLevels(
    val highsOut: Float, val highsIn: Float,
    val midsOut: Float, val midsIn: Float,
    val bassOut: Float, val bassIn: Float,
    val timeOut: Float = 0f, val timeIn: Float = 0f,
)

internal object DesignAutomation {
    fun levels(design: TransitionDesign, progress: Float, durationMs: Long): AutomationLevels {
        val f = TransitionDesignMath.frame(design, progress, durationMs)
        return AutomationLevels(
            highsOut = f.outgoing.volume, highsIn = f.incoming.volume,
            midsOut = 1f - TransitionDesignMath.filterAmount(f.outgoing, true),
            midsIn = 1f - TransitionDesignMath.filterAmount(f.incoming, false),
            bassOut = f.outgoing.bass * f.outgoing.volume, bassIn = f.incoming.bass * f.incoming.volume,
            timeOut = maxOf(f.outgoing.echoWet / 0.55f, f.outgoing.reverbWet / 0.7f).coerceIn(0f, 1f),
            timeIn = 0f,
        )
    }
}

/** Gain envelopes derived from the same effect plan and deck volumes that drive the audio. */
internal object LiveAutomation {
    fun levels(
        effects: List<ScheduledEffect>,
        progress: Float,
        outgoingEnvelope: Float,
        incomingEnvelope: Float,
    ): AutomationLevels {
        var highsOut = 1f; var highsIn = 1f
        var midsOut = 1f; var midsIn = 1f
        var bassOut = 1f; var bassIn = 1f
        val bassOwned = effects.any { it.effect == TransitionEffect.BASS_SWAP }
        val midOwned = effects.any { it.effect == TransitionEffect.VOCAL_SWAP }
        for (e in effects) {
            val v = e.progress(progress)
            val i = e.intensity
            when (e.effect) {
                TransitionEffect.BASS_SWAP -> { bassOut *= 1f - i * v; bassIn *= 1f - i * (1f - v) }
                TransitionEffect.VOCAL_SWAP -> { midsOut *= 1f - i * v; midsIn *= 1f - i * (1f - v) }
                TransitionEffect.EQ_TRANSITION -> {
                    if (!bassOwned) { bassOut *= 1f - i * v; bassIn *= 1f - i * (1f - v) }
                    if (!midOwned) { midsOut *= 1f - i * v * 0.5f; midsIn *= 1f - i * (1f - v) * 0.5f }
                    highsOut *= 1f - i * v * 0.5f; highsIn *= 1f - i * (1f - v) * 0.5f
                }
                TransitionEffect.FILTER_SWEEP -> { bassOut *= 1f - i * v; highsIn *= 1f - i * (1f - v) }
                TransitionEffect.HIGH_PASS_INTRO -> bassIn *= 1f - i * (1f - v)
                TransitionEffect.RISE -> highsIn *= 1f - i * (1f - v)
                TransitionEffect.ECHO, TransitionEffect.REVERB -> Unit
            }
        }
        val o = outgoingEnvelope.coerceIn(0f, 1f)
        val n = incomingEnvelope.coerceIn(0f, 1f)
        return AutomationLevels(
            highsOut * o, highsIn * n, midsOut * o, midsIn * n, bassOut * o, bassIn * n,
        )
    }
}

internal object AutomationCurves {
    /** Bass changes hands abruptly at the midpoint, like a DJ bass swap. */
    private fun swap(progress: Float, at: Float = 0.5f) = if (progress < at) 1f else 0f

    fun levels(effectIds: List<String>, progress: Float): AutomationLevels {
        val p = progress.coerceIn(0f, 1f)
        val fadeOut = 1f - p
        var highsOut = fadeOut
        var midsOut = fadeOut
        var bassOut = fadeOut
        if ("bass_swap" in effectIds || "club_bass_swap" in effectIds) bassOut = swap(p)
        if ("filter_sweep" in effectIds || "eq_transition" in effectIds) {
            highsOut = (1f - p * 1.6f).coerceIn(0f, 1f)
            midsOut = (1f - p * 1.2f).coerceIn(0f, 1f)
        }
        if ("high_pass_intro" in effectIds) bassOut = swap(p, 0.35f)
        if ("vocal_swap" in effectIds) midsOut = swap(p, 0.4f)
        return AutomationLevels(
            highsOut = highsOut, highsIn = 1f - highsOut,
            midsOut = midsOut, midsIn = 1f - midsOut,
            bassOut = bassOut, bassIn = 1f - bassOut,
        )
    }
}
