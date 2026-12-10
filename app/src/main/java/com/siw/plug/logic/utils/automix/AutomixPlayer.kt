/*
 * Copyright (C) 2026 The Gramophone authors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program. If not, see <https://www.gnu.org/licenses/>.
 */

package com.siw.plug.logic.utils.automix

import android.content.Context
import android.media.AudioManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.ForwardingSimpleBasePlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.audio.AudioFocusRequestCompat
import androidx.media3.common.audio.AudioBecomingNoisyManager
import androidx.media3.common.audio.AudioManagerCompat
import androidx.media3.common.util.Clock
import androidx.media3.common.util.Log
import androidx.media3.common.util.Util
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.extractor.mp3.Mp3Extractor
import com.siw.plug.logic.utils.automix.stems.AudioTrackStemOutput
import com.siw.plug.logic.utils.automix.stems.StemAutoMixPlanner
import com.siw.plug.logic.utils.automix.stems.StemAvailability
import com.siw.plug.logic.utils.automix.stems.StemEffect
import com.siw.plug.logic.utils.automix.stems.StemEntry
import com.siw.plug.logic.utils.automix.stems.StemHandOver
import com.siw.plug.logic.utils.automix.stems.StemMath
import com.siw.plug.logic.utils.automix.stems.StemPlanInput
import com.siw.plug.logic.utils.automix.stems.StemPlanReason
import com.siw.plug.logic.utils.automix.stems.StemPlayer
import com.siw.plug.logic.utils.automix.stems.StemRoute
import com.siw.plug.logic.utils.automix.stems.StemRoutes
import com.siw.plug.logic.utils.automix.stems.StemRouting
import com.siw.plug.logic.utils.automix.stems.StemTrackEvidence
import com.siw.plug.logic.utils.automix.stems.StemTransitionSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.siw.plug.logic.utils.beatgrid.WaveformBandExtractor
import com.siw.plug.logic.utils.beatgrid.WaveformBands
import com.siw.plug.logic.utils.beatgrid.store.BeatGridMemoryStore
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.android.asCoroutineDispatcher
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import com.siw.plug.logic.utils.ReplayGainAudioProcessor
import com.siw.plug.logic.utils.ReplayGainUtil
import com.siw.plug.logic.utils.CircularShuffleOrder
import com.siw.plug.logic.utils.PostAmpAudioOutputProvider
import androidx.media3.common.Format
import com.siw.plug.logic.utils.exoplayer.PlugRenderFactory
import com.siw.plug.logic.utils.exoplayer.PlugExtractorsFactory
import com.siw.plug.logic.utils.exoplayer.PlugMediaSourceFactory
import kotlin.math.ceil
import kotlin.math.pow
import kotlin.random.Random

internal object AutomixEffectSelector {
    private const val CLOSE_BPM_DIFFERENCE = 0.06f
    private const val MODERATE_BPM_DIFFERENCE = 0.12f
    private const val MAX_BPM_DIFFERENCE = 0.15f
    private const val HIGH_VOCAL_ENERGY = 0.55f

    data class Decision(
        val style: String,
        val reasons: List<EffectDecisionReason>,
        val differencePercent: Float? = null,
        val thresholdPercent: Float? = null,
        val risingPercent: Float? = null,
        val risingThresholdPercent: Float? = null,
        val vocalThreshold: Float? = null,
    )

    fun select(
        outgoingBpm: Float?,
        incomingBpm: Float?,
        phaseConfident: Boolean,
        outgoingVocalEnergy: Float?,
        incomingVocalEnergy: Float?,
    ): String = decide(outgoingBpm, incomingBpm, phaseConfident, outgoingVocalEnergy,
        incomingVocalEnergy).style

    fun decide(
        outgoingBpm: Float?,
        incomingBpm: Float?,
        phaseConfident: Boolean,
        outgoingVocalEnergy: Float?,
        incomingVocalEnergy: Float?,
    ): Decision {
        val out = outgoingBpm?.takeIf { it.isFinite() && it in 30f..300f }
        val incoming = incomingBpm?.takeIf { it.isFinite() && it in 30f..300f }
        if (out == null || incoming == null) return Decision("fade", listOf(EffectDecisionReason.BPM_UNAVAILABLE))
        val difference = kotlin.math.abs(incoming / out - 1f)
        if (difference > MAX_BPM_DIFFERENCE) return Decision("fade",
            listOf(EffectDecisionReason.BPM_DIFFERENCE_TOO_LARGE), difference * 100f, MAX_BPM_DIFFERENCE * 100f)
        if (difference <= CLOSE_BPM_DIFFERENCE && phaseConfident) {
            return if ((outgoingVocalEnergy ?: 0f) >= HIGH_VOCAL_ENERGY &&
                (incomingVocalEnergy ?: 0f) >= HIGH_VOCAL_ENERGY
            ) Decision("vocal_swap", listOf(EffectDecisionReason.BPM_COMPATIBLE,
                EffectDecisionReason.VOCAL_ENERGY_HIGH), difference * 100f, CLOSE_BPM_DIFFERENCE * 100f,
                vocalThreshold = HIGH_VOCAL_ENERGY)
            else Decision("bass_swap", listOf(EffectDecisionReason.BPM_COMPATIBLE,
                EffectDecisionReason.VOCAL_THRESHOLD_NOT_MET_OR_UNAVAILABLE),
                difference * 100f, CLOSE_BPM_DIFFERENCE * 100f, vocalThreshold = HIGH_VOCAL_ENERGY)
        }
        return if (difference <= MODERATE_BPM_DIFFERENCE) {
            val rising = incoming > out * 1.06f
            Decision(if (rising) "rise" else "filter_sweep",
                listOf(EffectDecisionReason.BPM_MODERATE_DIFFERENCE,
                    if (rising) EffectDecisionReason.BPM_RISING else EffectDecisionReason.BPM_NOT_RISING_FAST) +
                    if (!phaseConfident) listOf(EffectDecisionReason.BEAT_ALIGNMENT_UNAVAILABLE) else emptyList(),
                difference * 100f, MODERATE_BPM_DIFFERENCE * 100f,
                (incoming / out - 1f) * 100f, (1.06f - 1f) * 100f)
        } else Decision("echo_out", listOf(EffectDecisionReason.BPM_DIFFERENCE_WITHIN_RANGE),
            difference * 100f, MODERATE_BPM_DIFFERENCE * 100f)
    }
}

/**
 * Standalone dual-deck player. All public methods and callbacks use the application looper.
 * The owner must supply the actual next queue item and update it after queue edits.
 */
class AutomixPlayer private constructor(
    private val decks: Decks,
    private val forwarding: SwappableDeckPlayer,
) : ForwardingPlayer(forwarding) {
    constructor(
        context: Context,
        replayGainSettings: ReplayGainAudioProcessor.Settings,
        playbackLooper: Looper? = null,
        onFormatChanged: (Boolean, Format?) -> Unit = { _, _ -> },
        onSinkCreated: (Boolean, PostAmpAudioOutputProvider) -> Unit = { _, _ -> },
        analysisCache: TrackAnalysisCache? = null,
        stemSource: StemTransitionSource? = null,
    ) : this(createDecks(context, replayGainSettings, playbackLooper, onFormatChanged, onSinkCreated, analysisCache, stemSource))

    private constructor(decks: Decks) : this(decks, SwappableDeckPlayer(decks.a))

    private class Decks(
        val context: Context,
        val a: ExoPlayer,
        val b: ExoPlayer,
        val factoryA: PlugRenderFactory,
        val factoryB: PlugRenderFactory,
        val capture: Capture,
        val analysisCache: TrackAnalysisCache?,
        val stemSource: StemTransitionSource?,
    )

    private class Capture {
        @Volatile
        var listener: ((Boolean, PcmTransientAudioProcessor.Transient) -> Unit)? = null
    }

    companion object {
        private const val TAG = "AutomixPlayer"
        private const val PREBUFFER_LEAD_MS = 5000L
        private const val TICK_MS = 25L
        private const val END_MARGIN_MS = 150L
        private const val STEM_HANDOFF_WAIT_MS = 600L
        private const val STEM_REQUEST_INTERVAL_MS = 30_000L
        private const val VINYL_BRAKE_DURATION_MS = 1000L
        private const val VINYL_BRAKE_MIN_SPEED = 0.15f
        private const val SPEED_DEADBAND = 0.005f
        private const val SPEED_UPDATE_INTERVAL_MS = 280L
        private const val ECHO_OUT_WET_MIX = 0.65f
        private const val ECHO_OUT_DRY_MUTE_START = 0.65f
        private const val ECHO_OUT_FEEDBACK = 0.45f
        private const val DEFAULT_ECHO_DELAY_MS = 375f
        private const val VOCAL_SWAP_ATTENUATION = 1f
        private const val OVERLAY_CURVE_POINTS = 241
        private const val FILTER_OUT_START_HZ = 20f
        private const val FILTER_OUT_END_HZ = 3500f
        private const val FILTER_IN_START_HZ = 300f
        private const val FILTER_IN_END_HZ = 20_000f
        private const val LOOP_TRANSITION_BEATS = 4
        private const val BEAT_SEEK_TIMING_LIMITATION =
            "Media3 seek is not sample-accurate; decoder and renderer seek latency may vary."

        private fun createDecks(
            context: Context,
            settings: ReplayGainAudioProcessor.Settings,
            playbackLooper: Looper?,
            onFormatChanged: (Boolean, Format?) -> Unit,
            onSinkCreated: (Boolean, PostAmpAudioOutputProvider) -> Unit,
            analysisCache: TrackAnalysisCache?,
            stemSource: StemTransitionSource?,
        ): Decks {
            val app = context.applicationContext
            val capture = Capture()
            val sessionIdA = Util.generateAudioSessionId(app)
            check(sessionIdA > 0) { "Unable to generate an audio session ID for deck A" }
            var sessionIdB = C.AUDIO_SESSION_ID_UNSET
            repeat(8) {
                if (sessionIdB == C.AUDIO_SESSION_ID_UNSET || sessionIdB == sessionIdA) {
                    sessionIdB = Util.generateAudioSessionId(app)
                }
            }
            check(sessionIdB > 0 && sessionIdB != sessionIdA) {
                "Unable to generate independent audio session IDs for Automix decks"
            }
            fun factory(isA: Boolean) = PlugRenderFactory(
                app, { onFormatChanged(isA, it) }, { onSinkCreated(isA, it) }, pcmMixing = true,
                onPcmTransient = { capture.listener?.invoke(isA, it) },
            ).apply {
                replayGainAudioProcessor.applySettings(settings)
                setEnableHighResolutionPcmOutput(false)
                setEnableDecoderFallback(true)
                setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)
            }
            val aFactory = factory(true)
            val bFactory = factory(false)
            fun player(factory: PlugRenderFactory): ExoPlayer {
                val builder = ExoPlayer.Builder(app, factory, PlugMediaSourceFactory(
                    DefaultDataSource.Factory(app),
                    PlugExtractorsFactory().apply {
                        setConstantBitrateSeekingEnabled(true)
                        setMp3ExtractorFlags(Mp3Extractor.FLAG_ENABLE_INDEX_SEEKING)
                    }
                ))
                    .setAudioAttributes(AudioAttributes.DEFAULT, false)
                    .setHandleAudioBecomingNoisy(false)
                    .setWakeMode(C.WAKE_MODE_LOCAL)
                if (playbackLooper != null) builder.setPlaybackLooper(playbackLooper)
                return builder.build()
            }
            val a = player(aFactory)
            val b = try {
                player(bFactory)
            } catch (e: RuntimeException) {
                a.release()
                throw e
            }
            try {
                a.setAudioSessionId(sessionIdA)
                b.setAudioSessionId(sessionIdB)
            } catch (e: RuntimeException) {
                b.release()
                a.release()
                throw e
            }
            return Decks(app, a, b, aFactory, bFactory, capture, analysisCache, stemSource)
        }
    }

    private val handler = Handler(decks.a.applicationLooper)
    private val scope = CoroutineScope(SupervisorJob() + handler.asCoroutineDispatcher())
    private val transition = DeckTransition()
    private var nextItem: MediaItem? = null
    internal val pendingNextMediaItem: MediaItem? get() = nextItem
    private var preparedItem: MediaItem? = null
    private data class QueueSnapshot(
        val items: List<MediaItem>,
        val shuffleOrder: List<Int>,
        val shuffleEnabled: Boolean,
        val repeatMode: Int,
        val nextIndex: Int,
    )
    private var preparedQueue: QueueSnapshot? = null
    private var enabled = false
    private var beatmatchEnabled = true
    private var transitionStyle = "auto"
    private var activeTransitionStyle = "auto"
    private var aiDirector = false
    @Volatile
    private var activeDesign: TransitionDesign? = null
    private var adaptiveCurves = true
    private val adaptiveCache = AdaptiveDesignCache()
    private var adaptiveRequest: AdaptiveKey? = null
    private var additionalEffects: Set<String> = emptySet()
    private var effectIntensity = 100
    private var loopTransitionBeats = LOOP_TRANSITION_BEATS
    private var fadeCurveIntensity = FadeCurveSettings.DEFAULT_INTENSITY_PERCENT
    private var activeEffectPlan = TransitionEffectPlan.create("smooth", emptySet())
    private var lastEffectIds: List<String> = emptyList()
    private val mutableTransitionExplanation = MutableStateFlow<TransitionAnalysisSnapshot?>(null)
    internal val transitionExplanation = mutableTransitionExplanation.asStateFlow()
    private val mutableRuntimeTelemetry = MutableStateFlow<TransitionRuntimeTelemetry?>(null)
    internal val runtimeTelemetry = mutableRuntimeTelemetry.asStateFlow()
    private var explanationQueue: QueueSnapshot? = null
    private val gainOwnershipRegistry = GainOwnershipRegistry()
    private var gainOwnershipGeneration: Long? = null
    private val observedExecutionEffects = mutableSetOf<AutoMixEffect>()
    private val beatLoopCoordinator = BeatLoopCoordinator(gainOwnershipRegistry)
    @Volatile
    private var beatEffectTelemetry: BeatEffectTelemetry? = null
    private var loopTransitionRegion: LoopRegion? = null
    private var loopTransitionReplayed = false
    private var loopTransitionFallbackReason: EffectDecisionReason? = null
    private var bpmMatchEvaluation: BpmMatchEvaluation? = null
    private var pendingBeatJumpTarget: Long? = null
    private var activeTransitionBeatmatched = false
    private var lastTransitionStyle: String? = null
    private var lastTransitionBeatmatched = false
    private var vinylBrakeTransition = false
    private var echoDelayMs = DEFAULT_ECHO_DELAY_MS
    private var activeFadeDurationMs = 0L
    private var transitionProgress = 0f
    private var loudnessMatchingEnabled = false
    private var agcEnabled = false
    private var bassBoost = BassBoostSettings.OFF
    private var energyMatchingEnabled = false
    private var stemTransitionsEnabled = false
    private var stemVocalEffect = StemRouting.SAME
    private var stemInstrumentalEffect = StemRouting.SAME
    private var stemRoutes = StemRoutes.NONE
    private var stemBpm = 120f
    private var minBeatGridConfidence = BeatGridConfidenceSetting.DEFAULT
    private val stemPlayer = StemPlayer({ AudioTrackStemOutput() }) { error -> handler.post { onStemFailed(error) } }
    private var stemEffect: StemEffect? = null
    private var stemEntries: Pair<StemEntry, StemEntry>? = null
    private var stemStarted = false
    private var stemFellBack = false
    private var stemDetail: String? = null
    private var stemHandoffDeadlineMs = 0L
    private var stemOutgoingReplayGain = 1f
    private var stemIncomingReplayGain = 1f
    private var stemLoudnessPlan: LoudnessMatchPlan? = null
    private val stemPrefetched = mutableMapOf<String, Long>()
    private var energyPlanKey: Pair<String, String>? = null
    private var energyPlan: EnergyMatchPlan? = null
    private var loudnessPlan: LoudnessMatchPlan? = null
    private var loudnessPlanOutgoingIsDeckA = true
    private var transitionStartActiveFrames = 0L
    private var transitionStartStandbyFrames = 0L
    private var durationMs = 5000L
    private var automaticDuration = false
    private var maxSkipMs = 15_000L
    private var tremoloBpm = 120f
    private var userVolume = 1f
    private var unmuteVolume = 1f
    private var focusVolume = 1f
    private var activeGain = 1f
    private var standbyGain = 0f
    private var desiredPlay = false
    private var focusAllowed = true
    private var handleFocus = false
    private var focusRequested = false
    private var focusRequest: AudioFocusRequestCompat? = null
    private var released = false
    private var matchedSpeed = 1f
    private var lastSpeedUpdateMs = 0L

    /**
     * Sonic flushes part of its buffers on every parameter change, so ramps are quantised: changes under
     * [SPEED_DEADBAND] are ignored and updates are at least [SPEED_UPDATE_INTERVAL_MS] apart. The final value is always applied.
     */
    private fun applyStandbySpeed(target: Float, now: Long) {
        val current = standby.playbackParameters.speed
        val delta = kotlin.math.abs(current - target)
        if (delta < 0.0001f) return
        val isFinal = kotlin.math.abs(target - 1f) < 0.0001f || kotlin.math.abs(target - matchedSpeed) < 0.0001f
        if (!isFinal && (delta < SPEED_DEADBAND || now - lastSpeedUpdateMs < SPEED_UPDATE_INTERVAL_MS)) return
        if (isFinal && delta < SPEED_DEADBAND && now - lastSpeedUpdateMs < SPEED_UPDATE_INTERVAL_MS) return
        lastSpeedUpdateMs = now
        standby.playbackParameters = PlaybackParameters(target, standby.playbackParameters.pitch)
    }
    var lastHandoffElapsedRealtimeMs: Long? = null
        private set
    private var pendingStartPositionMs: Long? = null
    private var pendingBeatmatchExplanation: EffectSelectionExplanation? = null
    private val samplesA = ArrayDeque<Long>()
    private val samplesB = ArrayDeque<Long>()
    private var samplesPeriodA: Any? = null
    private var samplesPeriodB: Any? = null
    var onActiveDeckChanged: ((ExoPlayer, ExoPlayer) -> Unit)? = null

    private val active: ExoPlayer get() = if (transition.activeDeck == DeckTransition.Deck.A) decks.a else decks.b
    private val standby: ExoPlayer get() = if (transition.standbyDeck == DeckTransition.Deck.A) decks.a else decks.b
    val activeExoPlayer: ExoPlayer get() = active
    internal fun deckAudioSessionIds(): Pair<Int, Int> = decks.a.audioSessionId to decks.b.audioSessionId
    val wantsPlayback: Boolean get() = desiredPlay
    private val activeProcessor: ReplayGainAudioProcessor
        get() = if (transition.activeDeck == DeckTransition.Deck.A)
            decks.factoryA.replayGainAudioProcessor else decks.factoryB.replayGainAudioProcessor
    val activeReplayGainProcessor: ReplayGainAudioProcessor get() = activeProcessor
    private val standbyProcessor: ReplayGainAudioProcessor
        get() = if (transition.standbyDeck == DeckTransition.Deck.A)
            decks.factoryA.replayGainAudioProcessor else decks.factoryB.replayGainAudioProcessor
    private val activeDjFilter: DjTransitionAudioProcessor
        get() = if (transition.activeDeck == DeckTransition.Deck.A)
            decks.factoryA.djTransitionAudioProcessor else decks.factoryB.djTransitionAudioProcessor
    private val standbyDjFilter: DjTransitionAudioProcessor
        get() = if (transition.standbyDeck == DeckTransition.Deck.A)
            decks.factoryA.djTransitionAudioProcessor else decks.factoryB.djTransitionAudioProcessor

    fun applyReplayGainSettings(settings: ReplayGainAudioProcessor.Settings): Boolean {
        assertThread()
        val first = decks.factoryA.replayGainAudioProcessor.applySettings(settings)
        val second = decks.factoryB.replayGainAudioProcessor.applySettings(settings)
        applyVolumes()
        return first && second
    }

    fun setReplayGainMode(mode: ReplayGainUtil.Mode, doNotNotifyListener: Boolean): Boolean {
        assertThread()
        val first = decks.factoryA.replayGainAudioProcessor.setMode(mode, doNotNotifyListener)
        val second = decks.factoryB.replayGainAudioProcessor.setMode(mode, doNotNotifyListener)
        applyVolumes()
        return first && second
    }

    fun addDeckAnalyticsListener(listenerA: androidx.media3.exoplayer.analytics.AnalyticsListener,
                                 listenerB: androidx.media3.exoplayer.analytics.AnalyticsListener) {
        assertThread()
        decks.a.addAnalyticsListener(listenerA)
        decks.b.addAnalyticsListener(listenerB)
    }

    private val audioManager = AudioManagerCompat.getAudioManager(decks.context)
    private val noisyManager = AudioBecomingNoisyManager(
        decks.context, decks.a.playbackLooper, decks.a.applicationLooper,
        { if (!released && desiredPlay) pause() }, Clock.DEFAULT
    )
    private val focusListener = AudioManager.OnAudioFocusChangeListener { change ->
        if (!released && focusRequested) {
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> { focusAllowed = true; focusVolume = 1f }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    desiredPlay = false
                    focusAllowed = false
                    abandonFocus()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> focusAllowed = false
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> focusVolume = 0.2f
            }
            applyVolumes()
            syncPlayback()
        }
    }

    init {
        check(decks.a.applicationLooper == decks.b.applicationLooper)
        decks.capture.listener = { isA, event ->
            handler.post { recordTransient(isA, event) }
        }
        val listenerA = deckListener(decks.a)
        val listenerB = deckListener(decks.b)
        decks.a.addListener(listenerA)
        decks.b.addListener(listenerB)
        noisyManager.setEnabled(true)
        decks.b.volume = 0f
        applyVolumes()
        scope.launch {
            while (isActive) {
                tick()
                delay(if ((enabled && nextItem != null) ||
                    beatLoopCoordinator.ownsTimingResources
                ) TICK_MS else 250L)
            }
        }
    }

    private fun assertThread() {
        check(Looper.myLooper() == applicationLooper) { "AutomixPlayer must be accessed on its application looper" }
        check(!released) { "AutomixPlayer has been released" }
    }

    val isCrossfading: Boolean get() = transition.phase == DeckTransition.Phase.FADING
    internal fun currentTransitionExplanation(): TransitionAnalysisSnapshot? {
        val snapshot = mutableTransitionExplanation.value ?: return null
        if (explanationQueue != queueSnapshot() ||
            snapshot.analyzer != decks.analysisCache?.selectedAnalyzer
        ) {
            mutableTransitionExplanation.value = null
            explanationQueue = null
            return null
        }
        val expectedIndex = if (snapshot.status == TransitionExecutionStatus.ACTIVE)
            snapshot.outgoingIndex else snapshot.incomingIndex
        val expectedId = if (snapshot.status == TransitionExecutionStatus.ACTIVE)
            snapshot.outgoingId else snapshot.incomingId
        if (active.currentMediaItemIndex != expectedIndex || active.currentMediaItem?.mediaId != expectedId) {
            mutableTransitionExplanation.value = null
            explanationQueue = null
            return null
        }
        return snapshot
    }
    val isAutomixEnabled: Boolean get() = enabled
    val isBeatmatchEnabled: Boolean get() = beatmatchEnabled
    val transitionEffect: String?
        get() = if (isCrossfading) activeTransitionStyle else lastTransitionStyle
    val transitionEffects: List<String>
        get() = if (isCrossfading) activeEffectPlan.effects.map { it.effect.id } else lastEffectIds
    val isTransitionBeatmatched: Boolean
        get() = if (isCrossfading) activeTransitionBeatmatched else lastTransitionBeatmatched
    val upcomingMediaItem: MediaItem? get() = nextItem?.takeIf { enabled }
    val upcomingStandbyPlayer: ExoPlayer?
        get() = upcomingMediaItem?.takeIf { standby.currentMediaItem == it }?.let { standby }
    val upcomingPlaybackSpeed: Float
        get() = upcomingStandbyPlayer?.playbackParameters?.speed ?: matchedSpeed
    internal val currentBeatEffectTelemetry: BeatEffectTelemetry?
        get() = beatEffectTelemetry

    fun jumpBeats(beatCount: Int, direction: Int): BeatEffectTelemetry {
        assertThread()
        require(beatCount in BeatLoopIntervals.supported)
        require(direction == -1 || direction == 1)
        val metadata = audioMetadata(active)
        val grid = beatGrid(metadata, active)
        val current = active.currentPosition
        val position = grid?.quantize(current.toDouble(), BeatQuantization.NEAREST)
        val duration = active.duration
        val target = grid?.jumpTarget(current.toDouble(), beatCount, direction, duration)
        val reason = when {
            transition.phase != DeckTransition.Phase.IDLE ->
                "Beat Jump is unavailable while a transition is being prepared or executed."
            !beatLoopCoordinator.canStartExclusiveOperation() ->
                "Beat Jump is incompatible with an active Beat Loop."
            grid == null || position == null -> "A confident beat grid is unavailable."
            target == null || duration == C.TIME_UNSET ->
                "The requested beat position is outside the track."
            else -> null
        }
        if (reason != null) return publishBeatTelemetry(
            BeatEffectTelemetry(
                AutoMixEffect.BEAT_JUMP.id, true, true, false, EffectLifecycleState.REJECTED,
                grid?.confidence?.value, reason = reason,
                timingLimitation = BEAT_SEEK_TIMING_LIMITATION,
            )
        )
        val generation = TransitionGeneration.next()
        val claim = AutoMixEffectArbitrator.evaluate(
            listOf(AutoMixEffect.BEAT_JUMP),
            generation = generation,
        ).single()
        if (claim.state != EffectLifecycleState.SELECTED) return publishBeatTelemetry(
            BeatEffectTelemetry(
                AutoMixEffect.BEAT_JUMP.id, true, true, false, claim.state,
                grid?.confidence?.value, reason = claim.reason,
                timingLimitation = BEAT_SEEK_TIMING_LIMITATION,
            )
        )
        gainOwnershipRegistry.claim(AutoMixEffect.BEAT_JUMP, generation)
        return try {
            val targetMs = target!!.timeMs.toLong()
            pendingBeatJumpTarget = targetMs
            val telemetry = publishBeatTelemetry(
                BeatEffectTelemetry(
                    AutoMixEffect.BEAT_JUMP.id, true, true, true, EffectLifecycleState.EXECUTING,
                    grid!!.confidence.value, targetMs,
                    beatIndex = target.beatIndex,
                    reason = "Media3 seek requested at beat index ${target.beatIndex}; awaiting position discontinuity.",
                    timingLimitation = BEAT_SEEK_TIMING_LIMITATION,
                )
            )
            active.seekTo(targetMs)
            telemetry
        } finally {
            gainOwnershipRegistry.releaseGeneration(generation)
        }
    }

    fun startBeatLoop(beatCount: Int): BeatEffectTelemetry {
        assertThread()
        require(beatCount in BeatLoopIntervals.supported)
        val metadata = audioMetadata(active)
        val grid = beatGrid(metadata, active)
        val region = grid?.loopRegion(
            active.currentPosition.toDouble(), beatCount, active.duration
        )
        val reason = when {
            transition.phase != DeckTransition.Phase.IDLE ->
                "Beat Loop is unavailable while a transition is being prepared or executed."
            active.currentMediaItem == null -> "No active track."
            active.duration == C.TIME_UNSET || active.duration <= 0 -> "Track duration is unavailable."
            !beatLoopCoordinator.canStartExclusiveOperation() ->
                "A Beat Loop is already active or paused."
            region == null -> "A valid, confident beat-grid loop is unavailable within the track."
            else -> null
        }
        if (reason != null) return publishBeatTelemetry(
            BeatEffectTelemetry(
                AutoMixEffect.BEAT_LOOP.id, true, true, false, EffectLifecycleState.REJECTED,
                grid?.confidence?.value, reason = reason,
                timingLimitation = LoopBoundaryScheduler.TIMING_LIMITATION,
            )
        )
        val generation = TransitionGeneration.next()
        val selection = AutoMixEffectArbitrator.evaluate(
            listOf(AutoMixEffect.BEAT_LOOP), generation = generation
        ).single()
        if (selection.state != EffectLifecycleState.SELECTED) return publishBeatTelemetry(
            BeatEffectTelemetry(
                AutoMixEffect.BEAT_LOOP.id, true, true, false, selection.state,
                grid?.confidence?.value, reason = selection.reason,
                timingLimitation = LoopBoundaryScheduler.TIMING_LIMITATION,
            )
        )
        val started = beatLoopCoordinator.activate(checkNotNull(region), active.duration, generation)
        if (!started.accepted || started.state.lifecycle != LoopLifecycleState.ACTIVE) {
            return publishBeatTelemetry(
                BeatEffectTelemetry(
                    AutoMixEffect.BEAT_LOOP.id, true, true, false, EffectLifecycleState.REJECTED,
                    grid?.confidence?.value,
                    reason = started.state.reason ?: "A Beat Loop already owns the timing resources.",
                    timingLimitation = started.timingAccuracy,
                )
            )
        }
        active.seekTo(checkNotNull(region).startMs)
        return publishBeatTelemetry(
            BeatEffectTelemetry(
                AutoMixEffect.BEAT_LOOP.id, true, true, true, EffectLifecycleState.PREPARED,
                grid?.confidence?.value, beatIndex = region.startBeatIndex,
                loopStartMs = region.startMs, loopEndMs = region.endMs,
                reason = "Loop armed for ${region.beatCount} beats; Media3 seek boundaries are approximate.",
                timingLimitation = started.timingAccuracy,
            )
        )
    }

    fun clearBeatLoop(reason: String = "Beat Loop stopped."): BeatEffectTelemetry {
        return terminateBeatLoop(reason, failed = false)
    }

    private fun terminateBeatLoop(reason: String, failed: Boolean): BeatEffectTelemetry {
        assertThread()
        val previous = beatLoopCoordinator.state()
        val result = if (failed) {
            beatLoopCoordinator.fail(reason, previous.generation)
        } else {
            beatLoopCoordinator.cancel(reason, previous.generation)
        }
        return publishBeatTelemetry(
            BeatEffectTelemetry(
                AutoMixEffect.BEAT_LOOP.id, true, true, previous.region != null,
                when {
                    failed && result.accepted -> EffectLifecycleState.FAILED
                    result.accepted || !previous.ownsTimingResources -> EffectLifecycleState.COMPLETED
                    else -> EffectLifecycleState.FAILED
                },
                beatEffectTelemetry?.gridConfidence,
                loopStartMs = previous.region?.startMs,
                loopEndMs = previous.region?.endMs,
                reason = result.state.reason ?: reason,
                timingLimitation = result.timingAccuracy,
            )
        )
    }

    private fun beatGrid(
        metadata: ResolvedTrackAudioMetadata,
        player: ExoPlayer,
    ): BeatGrid? {
        val existing = metadata.beatGrid
            ?: BeatPhaseAligner.estimate(metadata.bpm, transientSamples(player).toList())
            ?: return null
        if (!existing.confidence.isFinite() || existing.confidence !in 0f..1f ||
            !existing.beatPeriodMs.isFinite() || existing.beatPeriodMs <= 0 ||
            !existing.phaseOffsetMs.isFinite()
        ) return null
        return BeatGrid(
            BeatGridConfidence(existing.confidence),
            nominalPeriodMs = existing.beatPeriodMs,
            phaseOffsetMs = existing.phaseOffsetMs,
        )
    }

    private fun transientSamples(player: ExoPlayer): ArrayDeque<Long> =
        if (player === decks.a) samplesA else samplesB

    private fun publishBeatTelemetry(value: BeatEffectTelemetry): BeatEffectTelemetry {
        beatEffectTelemetry = value
        return value
    }

    fun setNextMediaItem(mediaItem: MediaItem?) {
        assertThread()
        if (nextItem == mediaItem &&
            (preparedQueue == null || preparedQueue == queueSnapshot())
        ) return
        cancelTransition()
        nextItem = mediaItem
        // Start separating as soon as the track is queued so HTDemucs finishes well before the transition window.
        requestStems()
    }

    private fun queueSnapshot(): QueueSnapshot {
        val order = active.shuffleOrder
        val shuffled = ArrayList<Int>(order.length)
        var index = order.firstIndex
        while (index != C.INDEX_UNSET && shuffled.size < order.length) {
            shuffled.add(index)
            index = order.getNextIndex(index)
        }
        return QueueSnapshot(
            (0 until active.mediaItemCount).map(active::getMediaItemAt),
            shuffled, active.shuffleModeEnabled, active.repeatMode, active.nextMediaItemIndex
        )
    }

    fun updateAutomixConfig(
        enabled: Boolean,
        beatmatchEnabled: Boolean,
        durationSec: Int,
        transitionStyle: String = "auto",
        automaticDuration: Boolean = false,
        maxSkipSeconds: Int = 15,
        additionalEffects: Set<String> = emptySet(),
        effectIntensityPercent: Int = 100,
        loopTransitionBeats: Int = LOOP_TRANSITION_BEATS,
        fadeCurveIntensityPercent: Int = FadeCurveSettings.DEFAULT_INTENSITY_PERCENT,
        loudnessMatchingEnabled: Boolean = false,
        agcEnabled: Boolean = false,
        bassBoost: BassBoostSettings = BassBoostSettings.OFF,
        energyMatchingEnabled: Boolean = false,
        stemTransitionsEnabled: Boolean = false,
        minBeatGridConfidence: Float = BeatGridConfidenceSetting.DEFAULT,
        stemVocalEffect: String = StemRouting.SAME,
        stemInstrumentalEffect: String = StemRouting.SAME,
        aiDirector: Boolean = false,
        adaptiveCurves: Boolean = true,
    ) {
        assertThread()
        require(minBeatGridConfidence in 0f..1f)
        require(fadeCurveIntensityPercent in 0..100)
        require(loopTransitionBeats in BeatLoopIntervals.supported)
        require(durationSec in 1..30)
        require(maxSkipSeconds in 0..30)
        require(additionalEffects.all { it in TransitionEffectPlan.selectableIds })
        require(effectIntensityPercent in 0..100)
        require(transitionStyle in setOf(
            "auto", "smooth", "vinyl_brake", "bass_swap", "filter_sweep", "echo_out",
            "high_pass_intro", "reverb_tail", "tremolo_fade", "fade", "rise", "loop_transition",
            "exponential_fade", "s_curve_fade"
        ))
        // Stem mode bypasses conflicting effects at runtime; the stored preferences stay untouched.
        @Suppress("NAME_SHADOWING")
        val transitionStyle = StemConflictPolicy.effectiveStyle(transitionStyle, stemTransitionsEnabled)

        if (this.enabled != enabled || this.beatmatchEnabled != beatmatchEnabled ||
            durationMs != durationSec * 1000L || this.transitionStyle != transitionStyle ||
            this.automaticDuration != automaticDuration || maxSkipMs != maxSkipSeconds * 1000L ||
            this.additionalEffects != additionalEffects || effectIntensity != effectIntensityPercent ||
            this.loopTransitionBeats != loopTransitionBeats ||
            fadeCurveIntensity != fadeCurveIntensityPercent ||
            this.loudnessMatchingEnabled != loudnessMatchingEnabled ||
            this.agcEnabled != agcEnabled ||
            this.energyMatchingEnabled != energyMatchingEnabled ||
            this.stemTransitionsEnabled != stemTransitionsEnabled ||
            this.minBeatGridConfidence != minBeatGridConfidence ||
            this.stemVocalEffect != stemVocalEffect || this.stemInstrumentalEffect != stemInstrumentalEffect ||
            this.aiDirector != aiDirector || this.adaptiveCurves != adaptiveCurves
        ) cancelTransition()
        this.aiDirector = aiDirector
        this.adaptiveCurves = adaptiveCurves
        adaptiveCache.clear()
        adaptiveRequest = null
        this.stemVocalEffect = stemVocalEffect
        this.stemInstrumentalEffect = stemInstrumentalEffect
        this.minBeatGridConfidence = minBeatGridConfidence
        if (this.stemTransitionsEnabled != stemTransitionsEnabled) stemPrefetched.clear()
        this.stemTransitionsEnabled = stemTransitionsEnabled
        this.loudnessMatchingEnabled = loudnessMatchingEnabled
        this.agcEnabled = agcEnabled
        this.bassBoost = bassBoost
        this.energyMatchingEnabled = energyMatchingEnabled
        this.fadeCurveIntensity = fadeCurveIntensityPercent
        this.loopTransitionBeats = loopTransitionBeats
        this.enabled = enabled
        this.beatmatchEnabled = beatmatchEnabled
        durationMs = durationSec * 1000L
        this.transitionStyle = transitionStyle
        this.automaticDuration = automaticDuration
        maxSkipMs = maxSkipSeconds * 1000L
        this.additionalEffects = additionalEffects.toSet()
        effectIntensity = effectIntensityPercent
        applyVolumes()
    }

    override fun setAudioAttributes(audioAttributes: AudioAttributes, handleAudioFocus: Boolean) {
        assertThread()
        require(!handleAudioFocus || audioAttributes.usage == C.USAGE_MEDIA ||
            audioAttributes.usage == C.USAGE_GAME) {
            "Automatic audio focus requires media or game usage"
        }
        abandonFocus()
        handleFocus = handleAudioFocus
        focusRequest = if (handleAudioFocus) AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN)
            .setAudioAttributes(audioAttributes)
            .setOnAudioFocusChangeListener(focusListener, handler)
            .setWillPauseWhenDucked(false)
            .setAcceptsDelayedFocusGain(false)
            .build() else null
        decks.a.setAudioAttributes(audioAttributes, false)
        decks.b.setAudioAttributes(audioAttributes, false)
        focusAllowed = !desiredPlay || requestFocus()
        if (!focusAllowed) {
            desiredPlay = false
            Log.w(TAG, "Audio focus request denied after changing audio attributes")
        }
        syncPlayback()
    }

    override fun setVolume(volume: Float) {
        assertThread()
        require(volume.isFinite() && volume in 0f..1f)
        userVolume = volume
        if (volume > 0f) unmuteVolume = volume
        forwarding.setExposedVolume(volume)
        applyVolumes()
    }

    override fun getVolume(): Float = userVolume
    override fun mute() = setVolume(0f)
    override fun unmute() = setVolume(unmuteVolume)

    override fun play() = setPlayWhenReady(true)
    override fun pause() = setPlayWhenReady(false)

    override fun setPlayWhenReady(playWhenReady: Boolean) {
        assertThread()
        desiredPlay = playWhenReady
        if (playWhenReady) {
            val waitingForFocus = focusRequested && !focusAllowed
            if (!waitingForFocus) focusAllowed = requestFocus()
            if (!focusAllowed && !waitingForFocus) {
                desiredPlay = false
                Log.w(TAG, "Audio focus request denied")
            }
        } else {
            abandonFocus()
            focusAllowed = true
        }
        syncPlayback()
    }

    private fun requestFocus(): Boolean {
        if (!handleFocus || focusRequested) return !handleFocus || focusAllowed
        val request = checkNotNull(focusRequest)
        val granted = AudioManagerCompat.requestAudioFocus(audioManager, request) ==
            AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        focusRequested = granted
        return granted
    }

    private fun abandonFocus() {
        if (focusRequested) {
            focusRequested = false
            AudioManagerCompat.abandonAudioFocusRequest(audioManager, checkNotNull(focusRequest))
        }
        focusVolume = 1f
        applyVolumes()
    }

    private fun syncPlayback() {
        val playing = desiredPlay && focusAllowed
        if (transition.phase == DeckTransition.Phase.FADING) {
            if (!playing) transition.pause(SystemClock.elapsedRealtime())
            standby.playWhenReady = playing
        }
        active.playWhenReady = playing
    }

    override fun prepare() {
        assertThread()
        active.prepare()
    }

    override fun stop() {
        assertThread()
        desiredPlay = false
        cancelTransition()
        active.stop()
        abandonFocus()
    }

    override fun release() {
        if (released) return
        assertThread()
        cancelTransition()
        released = true
        noisyManager.setEnabled(false)
        decks.capture.listener = null
        scope.cancel()
        abandonFocus()
        standby.release()
        forwarding.release()
    }

    override fun seekTo(positionMs: Long) {
        assertThread()
        cancelTransition()
        super.seekTo(positionMs)
    }

    override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
        assertThread()
        cancelTransition()
        if (mediaItemIndex != active.currentMediaItemIndex) {
            mutableTransitionExplanation.value = null
            explanationQueue = null
            nextItem = null
        }
        super.seekTo(mediaItemIndex, positionMs)
    }

    override fun seekToDefaultPosition() {
        assertThread()
        cancelTransition()
        super.seekToDefaultPosition()
    }

    override fun seekToDefaultPosition(mediaItemIndex: Int) {
        assertThread()
        cancelTransition()
        if (mediaItemIndex != active.currentMediaItemIndex) {
            mutableTransitionExplanation.value = null
            explanationQueue = null
            nextItem = null
        }
        super.seekToDefaultPosition(mediaItemIndex)
    }

    override fun seekBack() { assertThread(); cancelTransition(); super.seekBack() }
    override fun seekForward() { assertThread(); cancelTransition(); super.seekForward() }
    override fun seekToNext() { invalidateNext(); super.seekToNext() }
    override fun seekToPrevious() { invalidateNext(); super.seekToPrevious() }
    override fun seekToNextMediaItem() { invalidateNext(); super.seekToNextMediaItem() }
    override fun seekToPreviousMediaItem() { invalidateNext(); super.seekToPreviousMediaItem() }

    override fun setRepeatMode(repeatMode: Int) {
        assertThread()
        cancelTransition()
        mutableTransitionExplanation.value = null
        explanationQueue = null
        nextItem = null
        super.setRepeatMode(repeatMode)
    }

    override fun setShuffleModeEnabled(shuffleModeEnabled: Boolean) {
        assertThread()
        cancelTransition()
        mutableTransitionExplanation.value = null
        explanationQueue = null
        nextItem = null
        super.setShuffleModeEnabled(shuffleModeEnabled)
    }

    private fun invalidateNext() {
        assertThread()
        cancelTransition()
        mutableTransitionExplanation.value = null
        explanationQueue = null
        nextItem = null
    }

    override fun setMediaItems(mediaItems: List<MediaItem>) {
        invalidateNext(); super.setMediaItems(mediaItems)
    }
    override fun setMediaItems(mediaItems: List<MediaItem>, resetPosition: Boolean) {
        invalidateNext(); super.setMediaItems(mediaItems, resetPosition)
    }
    override fun setMediaItems(mediaItems: List<MediaItem>, startIndex: Int, startPositionMs: Long) {
        invalidateNext(); super.setMediaItems(mediaItems, startIndex, startPositionMs)
    }
    override fun setMediaItem(mediaItem: MediaItem) {
        invalidateNext(); super.setMediaItem(mediaItem)
    }
    override fun setMediaItem(mediaItem: MediaItem, startPositionMs: Long) {
        invalidateNext(); super.setMediaItem(mediaItem, startPositionMs)
    }
    override fun setMediaItem(mediaItem: MediaItem, resetPosition: Boolean) {
        invalidateNext(); super.setMediaItem(mediaItem, resetPosition)
    }
    override fun addMediaItem(mediaItem: MediaItem) {
        invalidateNext(); super.addMediaItem(mediaItem)
    }
    override fun addMediaItem(index: Int, mediaItem: MediaItem) {
        invalidateNext(); super.addMediaItem(index, mediaItem)
    }
    override fun addMediaItems(mediaItems: List<MediaItem>) {
        invalidateNext(); super.addMediaItems(mediaItems)
    }
    override fun addMediaItems(index: Int, mediaItems: List<MediaItem>) {
        invalidateNext(); super.addMediaItems(index, mediaItems)
    }
    override fun moveMediaItem(currentIndex: Int, newIndex: Int) {
        invalidateNext(); super.moveMediaItem(currentIndex, newIndex)
    }
    override fun moveMediaItems(fromIndex: Int, toIndex: Int, newIndex: Int) {
        invalidateNext(); super.moveMediaItems(fromIndex, toIndex, newIndex)
    }
    override fun removeMediaItem(index: Int) {
        invalidateNext(); super.removeMediaItem(index)
    }
    override fun removeMediaItems(fromIndex: Int, toIndex: Int) {
        invalidateNext(); super.removeMediaItems(fromIndex, toIndex)
    }
    override fun replaceMediaItem(index: Int, mediaItem: MediaItem) {
        invalidateNext(); super.replaceMediaItem(index, mediaItem)
    }
    override fun replaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>) {
        invalidateNext(); super.replaceMediaItems(fromIndex, toIndex, mediaItems)
    }
    override fun clearMediaItems() { invalidateNext(); super.clearMediaItems() }

    override fun setPlaybackParameters(playbackParameters: PlaybackParameters) {
        assertThread()
        cancelTransition()
        super.setPlaybackParameters(playbackParameters)
    }
    override fun setPlaybackSpeed(speed: Float) {
        assertThread()
        cancelTransition()
        super.setPlaybackSpeed(speed)
    }

    /** Bass Boost is share-weighted by deck gain during overlap so two boosted tracks never stack their lows. */
    private fun applyBassBoost() {
        val activeIsA = transition.activeDeck == DeckTransition.Deck.A
        val fading = transition.phase == DeckTransition.Phase.FADING
        val total = activeGain + standbyGain
        val activeMix = when {
            !enabled || !bassBoost.enabled -> 0f
            fading && total > 1e-4f -> (activeGain / total).coerceIn(0f, 1f)
            else -> 1f
        }
        val standbyMix = if (!enabled || !bassBoost.enabled) 0f
        else if (fading && total > 1e-4f) (standbyGain / total).coerceIn(0f, 1f) else 0f
        for (factory in listOf(decks.factoryA, decks.factoryB)) {
            factory.bassBoostAudioProcessor.configureBoost(bassBoost.gainDb, bassBoost.frequencyHz)
        }
        val activeFactory = if (activeIsA) decks.factoryA else decks.factoryB
        val standbyFactory = if (activeIsA) decks.factoryB else decks.factoryA
        activeFactory.bassBoostAudioProcessor.setMix(activeMix)
        standbyFactory.bassBoostAudioProcessor.setMix(standbyMix)
    }

    private fun applyVolumes() {
        for (factory in listOf(decks.factoryA, decks.factoryB)) {
            factory.agcAudioProcessor.setEnabled(
                enabled && agcEnabled && !loudnessMatchingEnabled &&
                    factory.replayGainAudioProcessor.mode == ReplayGainUtil.Mode.None
            )
        }
        applyBassBoost()
        val outputGain = if (transition.phase == DeckTransition.Phase.FADING) {
            AutomixMath.overlapHeadroom(transitionProgress)
        } else 1f
        decks.factoryA.djTransitionAudioProcessor.setOutputGain(outputGain)
        decks.factoryB.djTransitionAudioProcessor.setOutputGain(outputGain)
        var activeTrim = 1f
        var standbyTrim = 1f
        val plan = loudnessPlan
        if (plan != null && transition.phase == DeckTransition.Phase.FADING) {
            val activeIsOutgoing = (transition.activeDeck == DeckTransition.Deck.A) == loudnessPlanOutgoingIsDeckA
            val outgoingTrim = LoudnessMatcher.outgoingTrim(plan.outgoingGain, transitionProgress)
            val incomingTrim = LoudnessMatcher.incomingTrim(plan.incomingGain, transitionProgress)
            activeTrim = if (activeIsOutgoing) outgoingTrim else incomingTrim
            standbyTrim = if (activeIsOutgoing) incomingTrim else outgoingTrim
        }
        var activeEnvelope = activeGain
        var standbyEnvelope = standbyGain
        if (stemEffect != null && stemPlayer.isRunning) {
            stemPlayer.setVolume(userVolume * focusVolume)
            StemHandOver.deckGains(stemPlayer.framesPlayed, stemPlayer.totalFrames, stemPlayer.edgeFrames)?.let {
                activeEnvelope = it.outgoing
                standbyEnvelope = it.incoming
            }
        }
        active.volume = userVolume * focusVolume * activeEnvelope * activeTrim
        standby.volume = userVolume * focusVolume * standbyEnvelope * standbyTrim
        overlayOutgoingEnvelope = activeEnvelope * activeTrim
        overlayIncomingEnvelope = standbyEnvelope * standbyTrim
    }

    private var overlayOutgoingEnvelope = 1f
    private var overlayIncomingEnvelope = 0f
    private var overlayBase: OverlayTiming? = null
    private var overlayCurve: List<AutomationLevels> = emptyList()

    private fun fadeGainsAt(progress: Float): AutomixMath.Volumes {
        activeDesign?.let {
            val (out, inc) = TransitionDesignMath.volume(it.volume, progress, activeFadeDurationMs, it.clock)
            return AutomixMath.Volumes(out, inc)
        }
        return legacyFadeGainsAt(progress)
    }

    private fun legacyFadeGainsAt(progress: Float): AutomixMath.Volumes = when (activeTransitionStyle) {
        "fade" -> AutomixMath.Volumes(1f - progress, progress)
        "exponential_fade" -> complementaryFadeGains(
            VolumeCurve.Exponential(FadeCurveSettings.exponentialStrength(fadeCurveIntensity)),
            progress
        )
        "s_curve_fade" -> complementaryFadeGains(
            VolumeCurve.SCurve(FadeCurveSettings.sCurveSteepness(fadeCurveIntensity)),
            progress
        )
        "rise" -> AutomixMath.equalPower(progress * progress)
        else -> AutomixMath.equalPower(progress)
    }

    private fun predictedLevels(progress: Float): AutomationLevels {
        activeDesign?.let { return DesignAutomation.levels(it, progress, activeFadeDurationMs) }
        val gains = if (vinylBrakeTransition) {
            val start = vinylBrakeStart()
            AutomixMath.Volumes(1f - ((progress - start) / (1f - start)).coerceIn(0f, 1f), 0f)
        } else fadeGainsAt(progress)
        return LiveAutomation.levels(
            activeEffectPlan.effects, progress,
            gains.outgoing, gains.incoming,
        )
    }

    private fun beginOverlayTiming(
        outgoingGrid: BeatPhaseAligner.Grid?,
        incomingGrid: BeatPhaseAligner.Grid?,
        durationMs: Long,
    ) {
        fun grid(g: BeatPhaseAligner.Grid?) = g?.takeIf { it.beatPeriodMs.isFinite() && it.beatPeriodMs > 0.0 }
            ?.let { OverlayBeatGrid(it.phaseOffsetMs, it.beatPeriodMs) }
        val speed = if (vinylBrakeTransition) 1f else matchedSpeed
        val outStart = active.currentPosition.coerceAtLeast(0L)
        val inStart = standby.currentPosition.coerceAtLeast(0L)
        overlayBase = OverlayTiming(
            outgoingStartMs = outStart,
            outgoingEndMs = outStart + durationMs,
            incomingStartMs = inStart,
            incomingSpanMs = (durationMs * speed).toLong(),
            speed = speed,
            outgoingGrid = grid(outgoingGrid),
            incomingGrid = grid(incomingGrid),
            publishedAtMs = 0L,
            playing = false,
        )
        overlayCurve = List(OVERLAY_CURVE_POINTS) { predictedLevels(it / (OVERLAY_CURVE_POINTS - 1f)) }
    }

    private fun recordTransient(isA: Boolean, event: PcmTransientAudioProcessor.Transient) {
        if (released || event.periodUid == null) return
        val deck = if (isA) decks.a else decks.b
        val timeline = deck.currentTimeline
        val period = deck.currentPeriodIndex
        if (period == C.INDEX_UNSET || period >= timeline.periodCount ||
            timeline.getUidOfPeriod(period) != event.periodUid
        ) return
        val samples = if (isA) samplesA else samplesB
        val oldPeriod = if (isA) samplesPeriodA else samplesPeriodB
        if (oldPeriod != event.periodUid) {
            samples.clear()
            if (isA) samplesPeriodA = event.periodUid else samplesPeriodB = event.periodUid
        }
        if (samples.size == 32) samples.removeFirst()
        samples.addLast(event.positionUs)
    }

    private fun requestBeatGrids() {
        for (item in listOfNotNull(active.currentMediaItem, nextItem)) {
            BeatGridMemoryStore.prefetch(decks.context, item)
        }
    }

    private fun audioMetadata(player: ExoPlayer): ResolvedTrackAudioMetadata {
        val key = player.currentMediaItem?.let(AnalysisKey::from)
        val cached = key?.let { decks.analysisCache?.peekSelected(it) }
        val resolved = TrackAudioMetadataResolver.resolvePlayer(player, cached)
        val native = player.currentMediaItem?.let(BeatGridMemoryStore::gridFor)
        val metadata = if (native != null) {
            resolved.copy(bpm = native.first, beatGrid = native.second)
        } else resolved
        if (native != null) return metadata
        val edges = cached?.edgeAnalysis ?: return metadata
        val edgeGrid = when {
            player.currentPosition in 0..edges.startWindowEndMs -> edges.startGrid
            player.currentPosition in edges.endWindowStartMs..edges.durationMs -> edges.endGrid
            else -> null
        }
        val bpm = metadata.bpm
        val usableGrid = edgeGrid?.takeIf {
            it.confidence >= minBeatGridConfidence && it.beatPeriodMs.isFinite() && it.beatPeriodMs > 0 &&
                (bpm == null || kotlin.math.abs(60_000.0 / it.beatPeriodMs / bpm - 1.0) <= 0.03)
        }
        return if (usableGrid != null) metadata.copy(
            bpm = (60_000.0 / usableGrid.beatPeriodMs).toFloat(),
            beatGrid = usableGrid,
        ) else metadata
    }

    /** A user-edited grid is authoritative: it is never replaced by edge-measured or estimated grids. */
    private fun manualGrid(player: ExoPlayer): BeatPhaseAligner.Grid? {
        val item = player.currentMediaItem ?: return null
        if (BeatGridMemoryStore.analysisFor(item)?.isManualOverride != true) return null
        return BeatGridMemoryStore.gridFor(item)?.second
    }

    private fun observedEdgeGrid(player: ExoPlayer, outgoing: Boolean): BeatPhaseAligner.Grid? {
        val key = player.currentMediaItem?.let(AnalysisKey::from) ?: return null
        return ObservedBeatGrid.edgeGrid(decks.analysisCache?.peekSelected(key)?.edgeAnalysis, outgoing)
    }

    private fun publishTransitionOverlay(progress: Float) {
        val snapshot = mutableTransitionExplanation.value ?: return
        val out = active.currentMediaItem ?: return
        val inc = standby.currentMediaItem ?: return
        fun deck(item: MediaItem, player: ExoPlayer, bpm: Float?, key: String?) = OverlayDeck(
            mediaId = item.mediaId,
            title = item.mediaMetadata.title?.toString(),
            artist = item.mediaMetadata.artist?.toString(),
            artworkUri = item.mediaMetadata.artworkUri,
            uri = com.siw.plug.ui.components.resolveBeatGridUri(item),
            bpm = bpm,
            camelotKey = key,
            durationMs = player.duration.coerceAtLeast(0L),
            positionMs = player.currentPosition.coerceAtLeast(0L),
        )
        TransitionOverlayBus.publish(
            TransitionOverlayState(
                generation = snapshot.generation,
                outgoing = deck(out, active, snapshot.outgoingBpm, snapshot.outgoingKey),
                incoming = deck(inc, standby, snapshot.incomingBpm, snapshot.incomingKey),
                progress = progress,
                transitionMs = snapshot.durationMs,
                bars = TransitionOverlayMath.bars(snapshot.durationMs, snapshot.outgoingBpm),
                effectIds = snapshot.effects
                    .filter { it.selectionStatus == EffectSelectionStatus.SELECTED }
                    .map { it.effectId } + snapshot.transitionStyle,
                timing = overlayBase?.copy(publishedAtMs = SystemClock.elapsedRealtime(), playing = true),
                liveLevels = activeDesign?.let {
                    DesignAutomation.levels(it, progress, activeFadeDurationMs).copy(
                        highsOut = overlayOutgoingEnvelope.coerceIn(0f, 1f),
                        highsIn = overlayIncomingEnvelope.coerceIn(0f, 1f),
                    )
                } ?: LiveAutomation.levels(
                    activeEffectPlan.effects, progress, overlayOutgoingEnvelope, overlayIncomingEnvelope,
                ),
                curve = overlayCurve,
            )
        )
    }

    private fun cancelTransition() {        if (isCrossfading) {
            mutableTransitionExplanation.value = null
            explanationQueue = null
        }
        if (beatLoopCoordinator.ownsTimingResources) {
            clearBeatLoop("Playback operation cancelled the Beat Loop.")
        }
        releaseGainOwnership()
        resetStemTransition()
        activeDesign = null
        loudnessPlan = null
        observedExecutionEffects.clear()
        mutableRuntimeTelemetry.value = null
        TransitionOverlayBus.publish(null)
        decks.factoryA.djTransitionAudioProcessor.bypass()
        decks.factoryB.djTransitionAudioProcessor.bypass()
        if (vinylBrakeTransition) {
            active.playbackParameters = PlaybackParameters(1f, active.playbackParameters.pitch)
        }
        transition.cancel()
        activeEffectPlan = TransitionEffectPlan.create("smooth", emptySet())
        vinylBrakeTransition = false
        activeTransitionBeatmatched = false
        activeFadeDurationMs = 0L
        transitionProgress = 0f
        pendingStartPositionMs = null
        pendingBeatmatchExplanation = null
        pendingBeatJumpTarget = null
        loopTransitionRegion = null
        loopTransitionReplayed = false
        loopTransitionFallbackReason = null
        bpmMatchEvaluation = null
        preparedItem = null
        preparedQueue = null
        standby.playWhenReady = false
        standby.stop()
        standby.shuffleOrder = ShuffleOrder.DefaultShuffleOrder(standby.mediaItemCount)
        standby.clearMediaItems()
        standby.playbackParameters = PlaybackParameters.DEFAULT
        matchedSpeed = 1f
        activeGain = 1f
        standbyGain = 0f
        applyVolumes()
        active.playWhenReady = desiredPlay && focusAllowed
    }

    private fun deckListener(deck: ExoPlayer) = object : Player.Listener {
        override fun onPositionDiscontinuity(
            oldPosition: Player.PositionInfo,
            newPosition: Player.PositionInfo,
            reason: Int,
        ) {
            val target = pendingBeatJumpTarget
            if (!released && deck === active && target != null &&
                reason == Player.DISCONTINUITY_REASON_SEEK
            ) {
                val succeeded = newPosition.positionMs == target
                beatEffectTelemetry?.takeIf { it.effectId == AutoMixEffect.BEAT_JUMP.id }?.let {
                    publishBeatTelemetry(it.copy(
                        state = if (succeeded) EffectLifecycleState.COMPLETED else EffectLifecycleState.FAILED,
                        beatPositionMs = newPosition.positionMs,
                        reason = if (succeeded) {
                            "Media3 reported the requested seek position; device-output audio is not observable."
                        } else {
                            "Media3 reported ${newPosition.positionMs} ms instead of the requested $target ms."
                        },
                    ))
                }
                pendingBeatJumpTarget = null
            }
        }

        override fun onPlayerError(error: androidx.media3.common.PlaybackException) {
            if (released) return
            if (beatLoopCoordinator.ownsTimingResources) {
                terminateBeatLoop("Playback error terminated the Beat Loop.", failed = true)
            }
            if (deck === standby) {
                Log.e(TAG, "Standby deck failed; cancelling crossfade", error)
                cancelTransition()
                nextItem = null
            } else {
                desiredPlay = false
                cancelTransition()
                nextItem = null
                abandonFocus()
            }
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            val snapshot = mutableTransitionExplanation.value
            if (!released && deck === active && snapshot?.status == TransitionExecutionStatus.COMPLETED &&
                (deck.currentMediaItemIndex != snapshot.incomingIndex || mediaItem?.mediaId != snapshot.incomingId)
            ) {
                mutableTransitionExplanation.value = null
                explanationQueue = null
            }
            if (!released && deck === active && preparedItem != null) {
                cancelTransition()
                nextItem = null
            }
        }
    }

    private fun prepareStandby(item: MediaItem) {
        if (active.repeatMode == Player.REPEAT_MODE_ONE) return
        val items = (0 until active.mediaItemCount).map(active::getMediaItemAt).toMutableList()
        val index = active.nextMediaItemIndex
        if (index == C.INDEX_UNSET) {
            Log.w(TAG, "Requested next item is no longer in the active queue")
            nextItem = null
            return
        } else if (items[index] != item) {
            Log.w(TAG, "Requested next item differs from the active queue; skipping crossfade")
            nextItem = null
            return
        }
        transition.beginPreparation()
        preparedItem = item
        preparedQueue = queueSnapshot()
        standbyProcessor.applySettings(activeProcessor.snapshotSettings())
        val edges = AnalysisKey.from(item)?.let { decks.analysisCache?.peekSelected(it)?.edgeAnalysis }
        val startPosition = TrackEdgeAnalyzer.startPosition(edges, maxSkipMs)
        standby.setMediaItems(items, index, startPosition)
        val activeOrder = active.shuffleOrder
        standby.shuffleOrder = if (activeOrder is CircularShuffleOrder) activeOrder.copy() else {
            val indices = IntArray(activeOrder.length)
            var next = activeOrder.firstIndex
            for (i in indices.indices) {
                indices[i] = next
                next = activeOrder.getNextIndex(next)
            }
            ShuffleOrder.DefaultShuffleOrder(indices, Random.nextLong())
        }
        standby.repeatMode = active.repeatMode
        standby.shuffleModeEnabled = active.shuffleModeEnabled
        standby.pauseAtEndOfMediaItems = active.pauseAtEndOfMediaItems
        standby.trackSelectionParameters = active.trackSelectionParameters
        standby.playWhenReady = false
        standby.volume = 0f
        standby.prepare()
    }

    private fun tick() {
        if (released) return
        val loopState = beatLoopCoordinator.state()
        if (loopState.ownsTimingResources) {
            val result = beatLoopCoordinator.onPosition(
                active.currentPosition, active.isPlaying, loopState.generation
            )
            val lifecycle = when (result.state.lifecycle) {
                LoopLifecycleState.ACTIVE -> if (result.state.completedIterations > 0) {
                    EffectLifecycleState.EXECUTING
                } else EffectLifecycleState.PREPARED
                LoopLifecycleState.PAUSED -> EffectLifecycleState.PREPARED
                else -> EffectLifecycleState.COMPLETED
            }
            beatEffectTelemetry?.let { previous ->
                publishBeatTelemetry(previous.copy(
                    state = lifecycle,
                    beatPositionMs = result.seekPositionMs,
                    reason = if (result.seekPositionMs != null) {
                        "Loop boundary reached; seeking to the matching loop position."
                    } else previous.reason,
                ))
            }
            result.seekPositionMs?.let(active::seekTo)
            return
        }
        if (!enabled) return
        requestStems()
        requestBeatGrids()
        if (nextItem == null) return
        if (transition.phase == DeckTransition.Phase.FADING) {
            if (active.pauseAtEndOfMediaItems) {
                cancelTransition()
                return
            }
            if (active.audioSessionId == C.AUDIO_SESSION_ID_UNSET ||
                standby.audioSessionId == C.AUDIO_SESSION_ID_UNSET ||
                active.audioSessionId == standby.audioSessionId) {
                Log.e(TAG, "Automix decks require independent audio sessions")
                cancelTransition()
                nextItem = null
                return
            }
            if (active.playbackState == Player.STATE_ENDED || standby.playbackState == Player.STATE_ENDED) {
                Log.w(TAG, "A deck ended before the crossfade completed")
                cancelTransition()
                nextItem = null
                return
            }
            if (desiredPlay && focusAllowed) {
                active.playWhenReady = standby.playbackState == Player.STATE_READY
                standby.playWhenReady = active.playbackState == Player.STATE_READY
            }
            if (!active.isPlaying || !standby.isPlaying) {
                if (stemPlayer.isRunning) fallBackFromStems("A deck paused or buffered during the stem transition.")
                transition.pause(SystemClock.elapsedRealtime())
                return
            }
            val now = SystemClock.elapsedRealtime()
            transition.resume(now)
            val progress = transition.progress(now)
            transitionProgress = progress
            startStemPlayerIfDue(progress)
            applyEffectPlan(progress)
            if (vinylBrakeTransition) {
                val brakeStart = vinylBrakeStart()
                val brakeProgress = ((progress - brakeStart) / (1f - brakeStart))
                    .coerceIn(0f, 1f)
                val outgoingSpeed = 1f + (VINYL_BRAKE_MIN_SPEED - 1f) * brakeProgress
                activeGain = 1f - brakeProgress
                standbyGain = 0f
                if (kotlin.math.abs(active.playbackParameters.speed - outgoingSpeed) >= SPEED_DEADBAND) {
                    active.playbackParameters = PlaybackParameters(outgoingSpeed, active.playbackParameters.pitch)
                }
            } else {
                val gains = fadeGainsAt(progress)
                activeGain = gains.outgoing
                standbyGain = gains.incoming
                if (activeTransitionStyle == "tremolo_fade") {
                    val seconds = progress * activeFadeDurationMs / 1000f
                    val modulation = (0.75 + 0.25 * kotlin.math.cos(
                        seconds * tremoloBpm / 60.0 * 2.0 * kotlin.math.PI
                    )).toFloat()
                    activeGain *= modulation
                }
                applyStandbySpeed(AutomixMath.rampSpeed(matchedSpeed, progress), now)
            }
            applyVolumes()
            updateEffectExecutionTelemetry()
            publishTransitionOverlay(progress)
            if (progress >= 1f && stemPlayer.isRunning && !stemPlayer.mainDone) {
                if (stemHandoffDeadlineMs == 0L) stemHandoffDeadlineMs = now + STEM_HANDOFF_WAIT_MS
                if (now < stemHandoffDeadlineMs) return
                fallBackFromStems("The stem player did not finish within the hand-over window.")
            }
            if (progress >= 1f) handoff(now)
            return
        }
        if (beatLoopCoordinator.ownsTimingResources) return
        if (!active.isPlaying || active.duration == C.TIME_UNSET ||
            active.playbackParameters.speed != 1f || active.isPlayingAd ||
            active.pauseAtEndOfMediaItems
        ) return
        val remainingToEnd = active.duration - active.currentPosition
        val edges = active.currentMediaItem?.let(AnalysisKey::from)
            ?.let { decks.analysisCache?.peekSelected(it)?.edgeAnalysis }
        val candidateEnd = TrackEdgeAnalyzer.endPosition(edges, active.duration, maxSkipMs)
        val plannedEnd = if (candidateEnd - active.currentPosition > END_MARGIN_MS) {
            candidateEnd
        } else active.duration
        var transitionEnd = plannedEnd
        var remaining = transitionEnd - active.currentPosition
        if (remaining <= 0) return
        if (transition.phase == DeckTransition.Phase.IDLE &&
            remainingToEnd <= maxOf((if (automaticDuration) 30_000L else durationMs) +
                maxSkipMs + PREBUFFER_LEAD_MS, 15_000L)
        ) {
            prepareStandby(nextItem ?: return)
        }
        if (transition.phase == DeckTransition.Phase.PREPARING &&
            standby.playbackState == Player.STATE_READY
        ) transition.markReady()
        if (transition.phase != DeckTransition.Phase.READY) return

        val outgoing = audioMetadata(active)
        val incoming = audioMetadata(standby)
        val outBpm = outgoing.bpm
        val inBpm = incoming.bpm
        val outgoingSamples = if (transition.activeDeck == DeckTransition.Deck.A) samplesA else samplesB
        val incomingSamples = if (transition.standbyDeck == DeckTransition.Deck.A) samplesA else samplesB
        val outgoingGrid = outgoing.beatGrid?.takeIf { it.confidence >= minBeatGridConfidence }
            ?: BeatPhaseAligner.estimate(outBpm, outgoingSamples.toList())
        val incomingGrid = incoming.beatGrid?.takeIf { it.confidence >= minBeatGridConfidence }
            ?: BeatPhaseAligner.estimate(inBpm, incomingSamples.toList())
        val observedOutgoingGrid = manualGrid(active) ?: ObservedBeatGrid.best(outgoingGrid, observedEdgeGrid(active, true))
        val observedIncomingGrid = manualGrid(standby) ?: ObservedBeatGrid.best(incomingGrid, observedEdgeGrid(standby, false))
        bpmMatchEvaluation = BpmMatchEvaluator.evaluate(
            outBpm, inBpm, outgoingGrid, incomingGrid,
            active.currentPosition.toDouble(), standby.currentPosition.toDouble(),
            minimumConfidence = minBeatGridConfidence,
        )
        val phaseAlignment = bpmMatchEvaluation?.selected?.alignment
            ?: BeatPhaseAligner.align(
                outBpm, inBpm, outgoingGrid, incomingGrid,
                active.currentPosition.toDouble(), standby.currentPosition.toDouble(),
                minBeatGridConfidence,
            )
        val automaticDecision = if (transitionStyle == "auto" && !aiDirector) {
            AutomixEffectSelector.decide(
                outBpm, inBpm, phaseAlignment != null,
                outgoing.vocalEnergy, incoming.vocalEnergy
            )
        } else null
        activeTransitionStyle = if (aiDirector) "smooth" else automaticDecision?.style ?: transitionStyle
        vinylBrakeTransition = activeTransitionStyle == "vinyl_brake"
        loopTransitionFallbackReason = null
        if (activeTransitionStyle == "loop_transition") {
            if (loopTransitionRegion == null && !loopTransitionReplayed) {
                loopTransitionRegion = beatGrid(outgoing, active)?.loopRegionEndingBefore(
                    active.currentPosition, plannedEnd, loopTransitionBeats, active.duration
                )
                if (loopTransitionRegion == null) {
                    loopTransitionFallbackReason = EffectDecisionReason.LOOP_GRID_UNAVAILABLE
                    publishBeatTelemetry(
                        BeatEffectTelemetry(
                            AutoMixEffect.LOOP_TRANSITION.id, true, true, false,
                            EffectLifecycleState.REJECTED, outgoingGrid?.confidence,
                            reason = "No confident outgoing loop boundary; using the normal crossfade.",
                            timingLimitation = LoopBoundaryScheduler.TIMING_LIMITATION,
                        )
                    )
                    activeTransitionStyle = "smooth"
                    Log.w(TAG, "Loop Transition has no valid confident loop; using normal crossfade")
                } else {
                    publishBeatTelemetry(
                        BeatEffectTelemetry(
                            AutoMixEffect.LOOP_TRANSITION.id, true, true, true,
                            EffectLifecycleState.PREPARED, outgoingGrid?.confidence,
                            beatIndex = loopTransitionRegion?.startBeatIndex,
                            loopStartMs = loopTransitionRegion?.startMs,
                            loopEndMs = loopTransitionRegion?.endMs,
                            reason = "Prepared a ${loopTransitionBeats}-beat outgoing loop.",
                            timingLimitation = LoopBoundaryScheduler.TIMING_LIMITATION,
                        )
                    )
                }
            }
            val region = loopTransitionRegion
            if (activeTransitionStyle == "loop_transition" && region != null && !loopTransitionReplayed) {
                if (active.currentPosition < region.endMs) return
                loopTransitionReplayed = true
                beatEffectTelemetry?.takeIf {
                    it.effectId == AutoMixEffect.LOOP_TRANSITION.id
                }?.let {
                    publishBeatTelemetry(it.copy(
                        state = EffectLifecycleState.EXECUTING,
                        reason = "Outgoing loop replayed; its final pass is crossfading to the incoming deck.",
                    ))
                }
                active.seekTo(region.startMs)
                return
            }
            if (activeTransitionStyle == "loop_transition") {
                transitionEnd = checkNotNull(loopTransitionRegion).endMs
                remaining = transitionEnd - active.currentPosition
            }
        }
        var requestedFadeDuration = if (automaticDuration) {
            AutomixMath.automaticDurationMs(outBpm)
        } else durationMs
        if (activeTransitionStyle != "loop_transition") {
            requestedFadeDuration = (requestedFadeDuration * currentEnergyScale()).toLong()
        }
        if (activeTransitionStyle == "loop_transition") {
            requestedFadeDuration = requestedFadeDuration.coerceAtMost(
                checkNotNull(loopTransitionRegion).durationMs
            )
        }
        if (standby.duration != C.TIME_UNSET) {
            val incomingRemaining = standby.duration - standby.currentPosition - END_MARGIN_MS
            val speed = if (beatmatchEnabled && !vinylBrakeTransition) {
                phaseAlignment?.incomingSpeed ?: 1f
            } else 1f
            requestedFadeDuration = requestedFadeDuration.coerceAtMost(
                (incomingRemaining / speed.coerceAtLeast(1f)).toLong()
            )
        }
        if (requestedFadeDuration <= 0) {
            Log.w(TAG, "Incoming track is too short to crossfade")
            cancelTransition()
            nextItem = null
            return
        }
        if (aiDirector && adaptiveCurves) {
            val nominalStart = transitionEnd - requestedFadeDuration - END_MARGIN_MS
            val untilStart = nominalStart - active.currentPosition
            if (AdaptiveLookahead.shouldTrigger(untilStart)) {
                val estimate = if (beatmatchEnabled && !vinylBrakeTransition) {
                    BeatPhaseAligner.align(
                        outBpm, inBpm, outgoingGrid, incomingGrid,
                        nominalStart.toDouble(), standby.currentPosition.toDouble(), minBeatGridConfidence,
                    ) ?: phaseAlignment
                } else null
                maybePrecomputeAdaptive(
                    outgoing, incoming, observedOutgoingGrid, nominalStart, requestedFadeDuration, untilStart,
                    estimate?.incomingSpeed ?: 1f, estimate?.startDelayMs?.let { ceil(it).toLong() } ?: 0L,
                )
            }
        }
        if (remaining > requestedFadeDuration + END_MARGIN_MS || remaining <= END_MARGIN_MS) return

        val activeSession = active.audioSessionId
        val standbySession = standby.audioSessionId
        if (activeSession == C.AUDIO_SESSION_ID_UNSET || standbySession == C.AUDIO_SESSION_ID_UNSET) return
        if (activeSession == standbySession) {
            Log.e(TAG, "Automix decks require independent audio sessions; cancelling crossfade")
            cancelTransition()
            nextItem = null
            return
        }

        if (pendingStartPositionMs == null) {
            val alignment = if (beatmatchEnabled && !vinylBrakeTransition) phaseAlignment else null
            matchedSpeed = if (vinylBrakeTransition) 1f else alignment?.incomingSpeed ?: 1f
            activeTransitionBeatmatched = alignment != null
            pendingBeatmatchExplanation = if (beatmatchEnabled && !vinylBrakeTransition) {
                TransitionExplanationEngine.explainBeatmatch(
                    alignment != null, outBpm, inBpm, observedOutgoingGrid, observedIncomingGrid,
                    bpmMatchEvaluation, minBeatGridConfidence,
                )
            } else null
            val delayMs = alignment?.startDelayMs?.let { ceil(it).toLong() } ?: 0L
            pendingStartPositionMs = active.currentPosition +
                delayMs.coerceAtMost(remaining - END_MARGIN_MS - 1)
        }
        if (active.currentPosition < pendingStartPositionMs!!) return
        var fadeDuration = (transitionEnd - active.currentPosition - END_MARGIN_MS)
            .coerceAtMost(requestedFadeDuration)
        if (standby.duration != C.TIME_UNSET) {
            val incomingRemaining = standby.duration - standby.currentPosition - END_MARGIN_MS
            fadeDuration = fadeDuration.coerceAtMost(
                (incomingRemaining / matchedSpeed.coerceAtLeast(1f)).toLong()
            )
        }
        if (fadeDuration <= 0) {
            Log.w(TAG, "Incoming track is too short to crossfade")
            cancelTransition()
            nextItem = null
            return
        }
        activeFadeDurationMs = fadeDuration
        val plannedDesign = if (aiDirector) planDesign(outgoing, incoming, observedOutgoingGrid, fadeDuration) else null
        activeDesign = if (plannedDesign != null && adaptiveCurves) {
            adaptiveCache.take(
                active.currentMediaItem?.mediaId.orEmpty(), standby.currentMediaItem?.mediaId.orEmpty(),
                active.currentPosition, fadeDuration, standby.currentPosition, plannedDesign,
            ) ?: plannedDesign
        } else plannedDesign
        adaptiveCache.clear()
        adaptiveRequest = null
        val stemDecision = decideStemTransition(fadeDuration, outgoing, incoming, observedOutgoingGrid, observedIncomingGrid)
        standby.playbackParameters = PlaybackParameters(
            if (vinylBrakeTransition) 1f else matchedSpeed,
            active.playbackParameters.pitch
        )
        activeEffectPlan = TransitionEffectPlan.create(
            activeTransitionStyle, if (activeDesign != null) emptySet() else additionalEffects, effectIntensity / 100f,
        )
        observedExecutionEffects.clear()
        if (activeEffectPlan.rejected.isNotEmpty()) {
            Log.w(TAG, "Transition filter conflict; skipped ${activeEffectPlan.rejected}")
        }
        echoDelayMs = outBpm?.takeIf { it.isFinite() && it in 30f..300f }?.let {
            60_000f / it * 0.75f
        } ?: DEFAULT_ECHO_DELAY_MS
        if (activeTransitionStyle == "tremolo_fade") {
            tremoloBpm = outBpm?.takeIf { it.isFinite() && it in 30f..300f } ?: 120f
        }
        val loudnessExplanation = planLoudnessMatching()
        val energyExplanation = energyExplanation()
        applyEffectPlan(0f)
        activeFadeDurationMs = fadeDuration
        transitionProgress = 0f
        transition.start(fadeDuration, SystemClock.elapsedRealtime())
        transition.pause(SystemClock.elapsedRealtime())
        beginOverlayTiming(observedOutgoingGrid, observedIncomingGrid, fadeDuration)
        transitionStartActiveFrames = activeDjFilter.runtimeSnapshot().processedFrames
        transitionStartStandbyFrames = standbyDjFilter.runtimeSnapshot().processedFrames
        val outgoingItem = active.currentMediaItem
        val incomingItem = standby.currentMediaItem
        if (outgoingItem != null && incomingItem != null) {
            explanationQueue = queueSnapshot()
            val generation = TransitionGeneration.next()
            val outNative = BeatGridMemoryStore.analysisFor(outgoingItem)?.takeIf { it.hasRhythm }
            val inNative = BeatGridMemoryStore.analysisFor(incomingItem)?.takeIf { it.hasRhythm }
            val outLufs = measuredLufs(outgoingItem) ?: outNative?.integratedLufs
            val inLufs = measuredLufs(incomingItem) ?: inNative?.integratedLufs
            val rmsDifferenceDb = decks.analysisCache?.let { cache ->
                val outKey = AnalysisKey.from(outgoingItem)
                val inKey = AnalysisKey.from(incomingItem)
                if (outKey == null || inKey == null) null
                else EnergyMatcher.plan(cache.peekEnergy(outKey), cache.peekEnergy(inKey)).differenceDb
            }
            mutableTransitionExplanation.value = TransitionAnalysisSnapshot(
                generation = generation,
                outgoingId = outgoingItem.mediaId,
                incomingId = incomingItem.mediaId,
                outgoingIndex = active.currentMediaItemIndex,
                incomingIndex = active.nextMediaItemIndex,
                outgoingTitle = outgoingItem.mediaMetadata.title?.toString(),
                incomingTitle = incomingItem.mediaMetadata.title?.toString(),
                durationMs = fadeDuration,
                transitionStyle = activeTransitionStyle,
                transitionReasons = if (activeDesign != null) emptyList()
                    else automaticDecision?.reasons ?: listOf(EffectDecisionReason.USER_PRESET),
                aiDesignLines = activeDesign?.let { it.summaryLines() + it.reasons } ?: emptyList(),
                selectorDifferencePercent = automaticDecision?.differencePercent,
                selectorThresholdPercent = automaticDecision?.thresholdPercent,
                selectorRisingPercent = automaticDecision?.risingPercent,
                selectorRisingThresholdPercent = automaticDecision?.risingThresholdPercent,
                selectorVocalThreshold = automaticDecision?.vocalThreshold,
                status = TransitionExecutionStatus.ACTIVE,
                analyzer = decks.analysisCache?.selectedAnalyzer,
                outgoingBpm = outBpm,
                incomingBpm = inBpm,
                outgoingGridConfidence = observedOutgoingGrid?.confidence,
                incomingGridConfidence = observedIncomingGrid?.confidence,
                outgoingKey = outgoing.camelotKey,
                incomingKey = incoming.camelotKey,
                outgoingVocalEnergy = outgoing.vocalEnergy,
                incomingVocalEnergy = incoming.vocalEnergy,
                effects = TransitionExplanationEngine.explain(activeEffectPlan, activeTransitionStyle,
                    automaticDecision?.reasons, additionalEffects) +
                    listOfNotNull(pendingBeatmatchExplanation) +
                    listOfNotNull(loopTransitionExplanation(), loudnessExplanation, energyExplanation, stemDecision?.explanation),
                outgoingLufs = outLufs?.toFloat(),
                incomingLufs = inLufs?.toFloat(),
                outgoingStems = stemAvailability(outgoingItem),
                incomingStems = stemAvailability(incomingItem),
                outgoingTempoConfidence = outNative?.tempoConfidence ?: observedOutgoingGrid?.confidence,
                incomingTempoConfidence = inNative?.tempoConfidence ?: observedIncomingGrid?.confidence,
                outgoingGridMode = outNative?.gridMode?.name,
                incomingGridMode = inNative?.gridMode?.name,
                outgoingGridResidualMs = outNative?.gridResidualMs?.toFloat(),
                incomingGridResidualMs = inNative?.gridResidualMs?.toFloat(),
                nativeAnalyzerVersion = if (outNative != null && inNative != null)
                    maxOf(outNative.analyzerVersion, inNative.analyzerVersion) else null,
                energyDifferenceDb = TransitionExplanationEngine.energyDifferenceDb(outLufs, inLufs, rmsDifferenceDb),
            )
            activeDesign?.takeIf { adaptiveCurves && it.adaptive == null }
                ?.let { launchAdaptiveAnalysis(it, outgoingItem, incomingItem) }
            gainOwnershipRegistry.beginGeneration(generation)
            gainOwnershipGeneration = generation
            if (activeTransitionStyle != "vinyl_brake") {
                gainOwnershipRegistry.claim(
                    when (activeTransitionStyle) {
                        "exponential_fade" -> AutoMixEffect.EXPONENTIAL_FADE
                        "s_curve_fade" -> AutoMixEffect.S_CURVE_FADE
                        else -> AutoMixEffect.CROSSFADE
                    }, generation
                )
            } else {
                gainOwnershipRegistry.claim(AutoMixEffect.VINYL_BRAKE, generation)
            }
            if (activeTransitionStyle == "tremolo_fade") {
                gainOwnershipRegistry.claim(AutoMixEffect.TREMOLO_FADE, generation)
            }
            if (activeTransitionBeatmatched) {
                val beatmatchEffect = pendingBeatmatchExplanation?.effectId
                    ?.let(AutoMixEffect::fromId) ?: AutoMixEffect.BEATMATCH
                gainOwnershipRegistry.claim(beatmatchEffect, generation)
            }
            if (activeTransitionStyle == "loop_transition") {
                val selection = AutoMixEffectArbitrator.evaluate(
                    listOf(AutoMixEffect.LOOP_TRANSITION, AutoMixEffect.CROSSFADE),
                    generation = generation,
                )
                check(selection.all { it.state == EffectLifecycleState.SELECTED }) {
                    "Loop Transition is incompatible with the active crossfade."
                }
                gainOwnershipRegistry.claim(AutoMixEffect.LOOP_TRANSITION, generation)
            }
            if (loudnessPlan?.applied == true) {
                gainOwnershipRegistry.claim(AutoMixEffect.LOUDNESS_MATCHING, generation)
            }
            stemEffect?.let { gainOwnershipRegistry.claim(checkNotNull(AutoMixEffect.fromId(it.id)), generation) }
            activeEffectPlan.effects.forEach { scheduled ->
                gainOwnershipRegistry.claim(
                    checkNotNull(AutoMixEffect.fromId(scheduled.effect.id)), generation
                )
            }
            updateEffectExecutionTelemetry(prepared = true)
        }
        applyVolumes()
        standby.playWhenReady = true
    }

    /** Drives both decks' DSP from the AI-selected four-category design (EQ, filter, echo/reverb). */
    private fun applyDesign(design: TransitionDesign, progress: Float) {
        val frame = TransitionDesignMath.frame(design, progress, activeFadeDurationMs)
        val delayMs = design.delayMs()?.coerceIn(1f, 2000f)
        fun apply(deck: DjTransitionAudioProcessor, d: DeckDesign) {
            deck.filterQ = d.filterQ.toDouble()
            deck.setBassGain(d.bass.coerceIn(0f, 1f))
            deck.setTransitionEq(1f, d.mid.coerceIn(0f, 1f), d.high.coerceIn(0f, 1f))
            when {
                d.highPassHz > 0f -> deck.setFilter(DjTransitionAudioProcessor.Type.HIGH_PASS, d.highPassHz)
                d.lowPassHz > 0f -> deck.setFilter(DjTransitionAudioProcessor.Type.LOW_PASS, d.lowPassHz)
                else -> deck.setFilter(DjTransitionAudioProcessor.Type.HIGH_PASS, TransitionDesignMath.MIN_HZ, 0f)
            }
        }
        apply(activeDjFilter, frame.outgoing)
        apply(standbyDjFilter, frame.incoming)
        if (design.time.echo && delayMs != null) {
            activeDjFilter.setEcho(
                delayMs, frame.outgoing.echoFeedback, frame.outgoing.echoWet.coerceIn(0f, 1f),
                frame.outgoing.echoDry.coerceIn(0f, 1f),
            )
        }
        if (design.time.reverb) activeDjFilter.setReverb(frame.outgoing.reverbWet.coerceIn(0f, 1f))
    }

    /**
     * Decodes the exact outgoing/incoming slices in the background and reshapes the curves once the envelopes are
     * ready; until then (and when the setting is off) the preset non-linear curves play.
     */
    private suspend fun computeAdaptive(
        planned: TransitionDesign, outUri: android.net.Uri, inUri: android.net.Uri, outStartMs: Long, inStartMs: Long,
        durationMs: Long, speed: Float,
    ): TransitionDesign {
        fun envelope(bands: WaveformBands, requestedStartMs: Long): SliceEnvelope {
            val skip = ((requestedStartMs - bands.startMs) * WaveformBands.BINS_PER_SECOND / 1000L)
                .toInt().coerceIn(0, bands.size)
            return SliceEnvelope(
                bands.low.copyOfRange(skip, bands.size), bands.mid.copyOfRange(skip, bands.size),
                bands.high.copyOfRange(skip, bands.size),
            )
        }
        val span = (durationMs * speed).toLong()
        val (out, inc) = withContext(Dispatchers.IO) {
            WaveformBandExtractor.bandsFrom(decks.context, outUri, outStartMs, durationMs) to
                WaveformBandExtractor.bandsFrom(decks.context, inUri, inStartMs, span)
        }
        return AdaptiveCurves.adapt(planned, envelope(out, outStartMs), envelope(inc, inStartMs), durationMs, speed)
    }

    /**
     * Runs 2.5-3 s before the scheduled start: decodes the slices and caches the shaped design so it is
     * applied from t = 0. Falls back to [launchAdaptiveAnalysis] when nothing usable is cached at the start.
     */
    private fun maybePrecomputeAdaptive(
        outgoing: ResolvedTrackAudioMetadata,
        incoming: ResolvedTrackAudioMetadata,
        outgoingGrid: BeatPhaseAligner.Grid?,
        nominalStartPos: Long,
        requestedFadeMs: Long,
        untilStartMs: Long,
        speed: Float,
        startDelayMs: Long,
    ) {
        if (!aiDirector || !adaptiveCurves || !AdaptiveLookahead.shouldTrigger(untilStartMs)) return
        val outItem = active.currentMediaItem ?: return
        val inItem = standby.currentMediaItem ?: return
        val outUri = outItem.localConfiguration?.uri ?: return
        val inUri = inItem.localConfiguration?.uri ?: return
        val startMs = nominalStartPos + startDelayMs
        val duration = requestedFadeMs - startDelayMs
        if (duration <= 0L) return
        val last = adaptiveRequest
        if (last != null && last.outgoingId == outItem.mediaId && last.incomingId == inItem.mediaId &&
            kotlin.math.abs(last.transitionStartMs - startMs) <= AdaptiveLookahead.TOLERANCE_MS
        ) return
        val inStart = standby.currentPosition.coerceAtLeast(0L)
        val key = AdaptiveKey(outItem.mediaId, inItem.mediaId, startMs)
        adaptiveRequest = key
        val planned = planDesign(outgoing, incoming, outgoingGrid, duration, startMs)
        scope.launch {
            try {
                val shaped = computeAdaptive(planned, outUri, inUri, startMs, inStart, duration, speed)
                adaptiveCache.put(PrecomputedAdaptive(
                    key, shaped, duration, inStart, shaped.reasons.drop(planned.reasons.size),
                ))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Adaptive pre-computation failed; will analyse at start", e)
            }
        }
    }

    private fun launchAdaptiveAnalysis(planned: TransitionDesign, outItem: MediaItem, inItem: MediaItem) {
        val base = overlayBase ?: return
        val outUri = outItem.localConfiguration?.uri ?: return
        val inUri = inItem.localConfiguration?.uri ?: return
        val duration = activeFadeDurationMs
        scope.launch {
            val shaped = try {
                computeAdaptive(planned, outUri, inUri, base.outgoingStartMs, base.incomingStartMs, duration, base.speed)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Adaptive curve analysis failed; keeping preset curves", e)
                return@launch
            }
            if (activeDesign !== planned) return@launch
            activeDesign = shaped
            overlayCurve = List(OVERLAY_CURVE_POINTS) { predictedLevels(it / (OVERLAY_CURVE_POINTS - 1f)) }
            mutableTransitionExplanation.value = mutableTransitionExplanation.value?.let {
                it.copy(aiDesignLines = shaped.summaryLines() + shaped.reasons)
            }
        }
    }

    private fun designEnergyDeltaDb(): Float? {
        fun lufs(item: androidx.media3.common.MediaItem?): Double? = item?.let {
            measuredLufs(it) ?: BeatGridMemoryStore.analysisFor(it)?.takeIf { a -> a.hasRhythm }?.integratedLufs
        }
        val out = lufs(active.currentMediaItem) ?: return null
        val inc = lufs(standby.currentMediaItem) ?: return null
        return (inc - out).toFloat()
    }

    private fun planDesign(
        outgoing: ResolvedTrackAudioMetadata,
        incoming: ResolvedTrackAudioMetadata,
        outgoingGrid: BeatPhaseAligner.Grid?,
        durationMs: Long,
        outStartMs: Long = active.currentPosition.coerceAtLeast(0L),
    ): TransitionDesign {
        val clock = outgoingGrid?.takeIf { it.beatPeriodMs.isFinite() && it.beatPeriodMs > 0.0 }?.let {
            val outStart = outStartMs.toDouble()
            val first = (((it.phaseOffsetMs - outStart) % it.beatPeriodMs) + it.beatPeriodMs) % it.beatPeriodMs
            BeatClock(first, it.beatPeriodMs)
        }
        return AiTransitionDirector.plan(DirectorInput(
            outgoingBpm = (ObservedBeatGrid.bpm(outgoingGrid) ?: outgoing.bpm),
            incomingBpm = incoming.bpm,
            outgoingKey = outgoing.camelotKey,
            incomingKey = incoming.camelotKey,
            outgoingVocal = outgoing.vocalEnergy,
            incomingVocal = incoming.vocalEnergy,
            energyDeltaDb = designEnergyDeltaDb(),
            durationMs = durationMs,
            clock = clock,
            manualGrid = manualGrid(active) != null,
        ))
    }

    private fun applyEffectPlan(progress: Float) {
        activeDesign?.let { applyDesign(it, progress); return }
        val bassOwned = activeEffectPlan.effects.any { it.effect == TransitionEffect.BASS_SWAP }
        val midOwned = activeEffectPlan.effects.any { it.effect == TransitionEffect.VOCAL_SWAP }
        for (scheduled in activeEffectPlan.effects) {
            val value = scheduled.progress(progress)
            val intensity = scheduled.intensity
            when (scheduled.effect) {
                TransitionEffect.BASS_SWAP -> {
                    activeDjFilter.setBassGain(1f - intensity * value)
                    standbyDjFilter.setBassGain(1f - intensity * (1f - value))
                }
                TransitionEffect.VOCAL_SWAP -> {
                    activeDjFilter.setVocalAttenuation(value * intensity * VOCAL_SWAP_ATTENUATION)
                    standbyDjFilter.setVocalAttenuation((1f - value) * intensity * VOCAL_SWAP_ATTENUATION)
                }
                TransitionEffect.EQ_TRANSITION -> {
                    activeDjFilter.setTransitionEq(
                        if (bassOwned) 1f else 1f - intensity * value,
                        if (midOwned) 1f else 1f - intensity * value * 0.5f,
                        1f - intensity * value * 0.5f,
                    )
                    standbyDjFilter.setTransitionEq(
                        if (bassOwned) 1f else 1f - intensity * (1f - value),
                        if (midOwned) 1f else 1f - intensity * (1f - value) * 0.5f,
                        1f - intensity * (1f - value) * 0.5f,
                    )
                }
                TransitionEffect.FILTER_SWEEP -> {
                    activeDjFilter.setFilter(DjTransitionAudioProcessor.Type.HIGH_PASS,
                        exponentialCutoff(FILTER_OUT_START_HZ, FILTER_OUT_END_HZ, value), intensity)
                    standbyDjFilter.setFilter(DjTransitionAudioProcessor.Type.LOW_PASS,
                        exponentialCutoff(FILTER_IN_START_HZ, FILTER_IN_END_HZ, value), intensity)
                }
                TransitionEffect.HIGH_PASS_INTRO ->
                    standbyDjFilter.setFilter(DjTransitionAudioProcessor.Type.HIGH_PASS,
                        exponentialCutoff(3500f, FILTER_OUT_START_HZ, value), intensity)
                TransitionEffect.RISE ->
                    standbyDjFilter.setFilter(DjTransitionAudioProcessor.Type.LOW_PASS,
                        exponentialCutoff(FILTER_IN_START_HZ, FILTER_IN_END_HZ, value), intensity)
                TransitionEffect.ECHO -> {
                    val dryProgress = ((value - ECHO_OUT_DRY_MUTE_START) /
                        (1f - ECHO_OUT_DRY_MUTE_START)).coerceIn(0f, 1f)
                    val dryMute = dryProgress * dryProgress * (3f - 2f * dryProgress)
                    activeDjFilter.setEcho(echoDelayMs, feedback = ECHO_OUT_FEEDBACK,
                        wetMix = ECHO_OUT_WET_MIX * intensity * value,
                        dryGain = 1f - intensity * dryMute)
                }
                TransitionEffect.REVERB -> activeDjFilter.setReverb(value * intensity * 0.7f)
            }
        }
    }

    private fun handoff(now: Long) {
        if (beatLoopCoordinator.ownsTimingResources) {
            clearBeatLoop("Deck handoff terminated the Beat Loop.")
        }
        val outgoing = active
        val incoming = standby
        lastTransitionStyle = activeTransitionStyle
        lastEffectIds = activeEffectPlan.effects.map { it.effect.id } +
            if (activeTransitionStyle == "loop_transition") {
                listOf(AutoMixEffect.LOOP_TRANSITION.id)
            } else emptyList()
        lastTransitionBeatmatched = activeTransitionBeatmatched
        if (stemStarted && !stemFellBack) stemEffect?.let { lastEffectIds = lastEffectIds + it.id }
        incoming.playbackParameters = PlaybackParameters(
            if (vinylBrakeTransition) 1f else outgoing.playbackParameters.speed,
            outgoing.playbackParameters.pitch
        )
        updateEffectExecutionTelemetry(completed = true)
        beatEffectTelemetry?.takeIf {
            it.effectId == AutoMixEffect.LOOP_TRANSITION.id &&
                it.selected && it.state != EffectLifecycleState.FAILED
        }?.let {
            publishBeatTelemetry(it.copy(
                state = EffectLifecycleState.COMPLETED,
                reason = "Loop Transition completed through the crossfade exit.",
            ))
        }
        transition.complete(now)
        TransitionOverlayBus.publish(null)
        releaseGainOwnership()
        resetStemTransition(keepTail = true)
        activeEffectPlan = TransitionEffectPlan.create("smooth", emptySet())
        activeDesign = null
        decks.factoryA.djTransitionAudioProcessor.bypass()
        decks.factoryB.djTransitionAudioProcessor.bypass()
        activeGain = 1f
        standbyGain = 0f
        nextItem = null
        preparedItem = null
        preparedQueue = null
        pendingStartPositionMs = null
        pendingBeatmatchExplanation = null
        lastHandoffElapsedRealtimeMs = now
        vinylBrakeTransition = false
        activeTransitionBeatmatched = false
        activeFadeDurationMs = 0L
        transitionProgress = 0f
        loopTransitionRegion = null
        loopTransitionReplayed = false
        loopTransitionFallbackReason = null
        bpmMatchEvaluation = null
        loudnessPlan = null
        applyVolumes()
        onActiveDeckChanged?.invoke(outgoing, incoming)
        forwarding.handoff(incoming)
        explanationQueue = queueSnapshot()
        mutableTransitionExplanation.value = mutableTransitionExplanation.value?.copy(
            status = TransitionExecutionStatus.COMPLETED
        )
        outgoing.playWhenReady = false
        outgoing.stop()
        outgoing.shuffleOrder = ShuffleOrder.DefaultShuffleOrder(outgoing.mediaItemCount)
        outgoing.clearMediaItems()
    }

    private fun updateEffectExecutionTelemetry(
        prepared: Boolean = false,
        completed: Boolean = false,
    ) {
        val snapshot = mutableTransitionExplanation.value ?: return
        val identity = mutableTransitionExplanation.value?.identity ?: return
        val activeRuntime = activeDjFilter.runtimeSnapshot()
        val standbyRuntime = standbyDjFilter.runtimeSnapshot()
        val runtimeById = snapshot.effects.mapNotNull { effect ->
            if (effect.selectionStatus != EffectSelectionStatus.SELECTED) return@mapNotNull null
            val autoMixEffect = AutoMixEffect.fromId(effect.effectId) ?: return@mapNotNull null
            if (autoMixEffect in stemTransitionEffects) {
                val state = when {
                    stemFellBack -> EffectLifecycleState.FAILED
                    stemPlayer.isRunning && stemPlayer.framesPlayed > 0 -> {
                        observedExecutionEffects += autoMixEffect
                        EffectLifecycleState.EXECUTING
                    }
                    completed -> if (autoMixEffect in observedExecutionEffects) EffectLifecycleState.COMPLETED
                        else EffectLifecycleState.PREPARED
                    prepared || stemEffect != null -> EffectLifecycleState.PREPARED
                    else -> return@mapNotNull null
                }
                return@mapNotNull effect.effectId to EffectRuntimeTelemetry(
                    effect = autoMixEffect,
                    state = state,
                    processedFrames = stemPlayer.framesPlayed,
                    sampleRate = StemMath.SAMPLE_RATE,
                    activeGain = 1f,
                    targetGain = 1f,
                    detail = stemDetail ?: if (state == EffectLifecycleState.EXECUTING) {
                        "${stemPlayer.lastActiveSources} of 4 stem sources were mixed in the last block; " +
                            "device output is not observable."
                    } else null,
                )
            }
            val processorEffects = processorEffects(effect.effectId)
            val activeSeen = processorEffects.any { it in activeRuntime.activeEffects }
            val standbySeen = processorEffects.any { it in standbyRuntime.activeEffects }
            val seen = activeSeen || standbySeen
            val beatmatchEffect = effect.effectId == "beatmatch" ||
                effect.effectId == AutoMixEffect.HALF_TIME_DOUBLE_TIME.id
            val tempoControlSeen = beatmatchEffect && activeTransitionBeatmatched &&
                standby.isPlaying && kotlin.math.abs(
                    standby.playbackParameters.speed -
                        AutomixMath.rampSpeed(matchedSpeed, transitionProgress)
                ) < SPEED_DEADBAND + 0.02f
            val envelopeEffect = effect.effectId == "crossfade" ||
                (effect.effectId == AutoMixEffect.LOUDNESS_MATCHING.id && loudnessPlan?.applied == true) ||
                (effect.effectId == activeTransitionStyle &&
                    effect.effectId in setOf("exponential_fade", "s_curve_fade")) ||
                (effect.effectId == AutoMixEffect.LOOP_TRANSITION.id &&
                    activeTransitionStyle == "loop_transition") ||
                (effect.effectId == "rise" && activeTransitionStyle == "rise")
            if (seen || tempoControlSeen || (envelopeEffect && transitionProgress > 0f)) {
                observedExecutionEffects += autoMixEffect
            }
            val executionObserved = autoMixEffect in observedExecutionEffects
            val state = when {
                completed && executionObserved -> EffectLifecycleState.COMPLETED
                completed -> EffectLifecycleState.PREPARED
                prepared -> EffectLifecycleState.PREPARED
                tempoControlSeen -> EffectLifecycleState.EXECUTING
                envelopeEffect ->
                    if (transitionProgress > 0f) EffectLifecycleState.EXECUTING else EffectLifecycleState.PREPARED
                seen -> EffectLifecycleState.EXECUTING
                else -> return@mapNotNull null
            }
            val processor = if (activeSeen) activeRuntime else standbyRuntime
            val baselineFrames = if (activeSeen) transitionStartActiveFrames
                else transitionStartStandbyFrames
            effect.effectId to EffectRuntimeTelemetry(
                effect = autoMixEffect,
                state = state,
                processedFrames = (processor.processedFrames - baselineFrames).coerceAtLeast(0L),
                sampleRate = processor.sampleRate,
                activeGain = if (activeSeen) activeGain else standbyGain,
                targetGain = if (activeSeen) activeGain else standbyGain,
                detail = when {
                    completed && !executionObserved -> "No execution evidence was observed."
                    tempoControlSeen ->
                        "Media3 playback parameters were applied; device-output audio is not observable."
                    !processor.configured && processorEffects.isNotEmpty() ->
                        "Audio processor is not configured."
                    else -> null
                },
            )
        }.toMap()
        TransitionExplanationEngine.updateExecution(snapshot, identity, runtimeById)?.let {
            if (!TransitionGeneration.isCurrent(it.identity, mutableTransitionExplanation.value?.identity)) {
                return
            }
            mutableTransitionExplanation.value = it
            mutableRuntimeTelemetry.value = TransitionRuntimeTelemetry(
                identity, transitionProgress.coerceIn(0f, 1f), runtimeById.values.toList()
            )
        }
    }

    private fun processorEffects(effectId: String): Set<TransitionProcessorEffect> = when (effectId) {
        "bass_swap" -> setOf(TransitionProcessorEffect.BASS)
        "vocal_swap" -> setOf(TransitionProcessorEffect.VOCAL)
        "eq_transition" -> setOf(TransitionProcessorEffect.EQ)
        "filter_sweep" -> setOf(
            TransitionProcessorEffect.FILTER_HIGH_PASS, TransitionProcessorEffect.FILTER_LOW_PASS
        )
        "high_pass_intro" -> setOf(TransitionProcessorEffect.FILTER_HIGH_PASS)
        "rise" -> setOf(TransitionProcessorEffect.FILTER_LOW_PASS)
        "echo_out" -> setOf(TransitionProcessorEffect.ECHO)
        "reverb_tail" -> setOf(TransitionProcessorEffect.REVERB)
        else -> emptySet()
    }

    private fun trackLoudness(player: ExoPlayer, deckIsA: Boolean): TrackLoudness {
        val key = player.currentMediaItem?.let(AnalysisKey::from)
        val measured = key?.let { decks.analysisCache?.peekLoudness(it) }
        val processor = if (deckIsA) decks.factoryA.replayGainAudioProcessor
            else decks.factoryB.replayGainAudioProcessor
        return TrackLoudness(measured = measured, replayGainAppliedDb = processor.appliedGainDb)
    }

    /** Plans loudness matching for the transition that is starting; returns its explanation entry. */
    private fun planLoudnessMatching(): EffectSelectionExplanation? {
        loudnessPlan = null
        if (!loudnessMatchingEnabled) return null
        val outgoingIsA = transition.activeDeck == DeckTransition.Deck.A
        val plan = LoudnessMatcher.plan(
            trackLoudness(active, outgoingIsA), trackLoudness(standby, !outgoingIsA),
            LoudnessMatchConfig(allowMetadataFallback = false)
        )
        val format = java.text.DecimalFormat("0.0")
        val detail = if (plan.outgoingEffectiveLufs != null && plan.incomingEffectiveLufs != null) {
            "Outgoing " + format.format(plan.outgoingEffectiveLufs) + " LUFS, incoming " +
                format.format(plan.incomingEffectiveLufs) + " LUFS (60 s middle window, after applied ReplayGain); " +
                "attenuation " + format.format(plan.appliedCorrectionDb) + " dB"
        } else null
        val reason = when (plan.reason) {
            LoudnessMatchReason.APPLIED, LoudnessMatchReason.CLAMPED_TO_MAX_CORRECTION ->
                EffectDecisionReason.LOUDNESS_MATCH_APPLIED
            LoudnessMatchReason.WITHIN_DEADBAND -> EffectDecisionReason.LOUDNESS_WITHIN_DEADBAND
            LoudnessMatchReason.SOURCES_NOT_COMPARABLE -> EffectDecisionReason.LOUDNESS_SOURCES_NOT_COMPARABLE
            LoudnessMatchReason.OUTGOING_UNAVAILABLE, LoudnessMatchReason.INCOMING_UNAVAILABLE ->
                EffectDecisionReason.LOUDNESS_DATA_UNAVAILABLE
        }
        if (plan.applied) {
            loudnessPlan = plan
            loudnessPlanOutgoingIsDeckA = outgoingIsA
        }
        return EffectSelectionExplanation(
            AutoMixEffect.LOUDNESS_MATCHING.id,
            if (plan.applied) EffectSelectionStatus.SELECTED else EffectSelectionStatus.SKIPPED,
            listOf(reason),
            if (plan.applied) EffectExecutionStatus.PLANNED else null,
            executionDetail = detail,
        )
    }

    /** Energy plan for the current outgoing/incoming pair; memoised so the 25 ms tick stays cheap. */
    private fun energyPlanFor(): EnergyMatchPlan? {
        if (!energyMatchingEnabled) return null
        val outKey = active.currentMediaItem?.let(AnalysisKey::from)
        val inKey = standby.currentMediaItem?.let(AnalysisKey::from)
        if (outKey == null || inKey == null) return null
        val pair = outKey.mediaId to inKey.mediaId
        val cached = energyPlan
        if (energyPlanKey == pair && cached != null && cached.reason != EnergyMatchReason.OUTGOING_UNAVAILABLE &&
            cached.reason != EnergyMatchReason.INCOMING_UNAVAILABLE) return cached
        val cache = decks.analysisCache ?: return null
        val plan = EnergyMatcher.plan(cache.peekEnergy(outKey), cache.peekEnergy(inKey))
        energyPlanKey = pair
        energyPlan = plan
        return plan
    }

    private fun currentEnergyScale(): Float = energyPlanFor()?.durationScale ?: 1f

    private fun energyExplanation(): EffectSelectionExplanation? {
        if (!energyMatchingEnabled) return null
        val plan = energyPlanFor() ?: return null
        val reason = when (plan.reason) {
            EnergyMatchReason.EXTENDED_FOR_RISE, EnergyMatchReason.EXTENDED_FOR_DROP ->
                EffectDecisionReason.ENERGY_MATCH_APPLIED
            EnergyMatchReason.WITHIN_THRESHOLD -> EffectDecisionReason.ENERGY_WITHIN_THRESHOLD
            EnergyMatchReason.LOW_CONFIDENCE, EnergyMatchReason.SOURCES_NOT_COMPARABLE,
            EnergyMatchReason.OUTGOING_UNAVAILABLE, EnergyMatchReason.INCOMING_UNAVAILABLE ->
                EffectDecisionReason.ENERGY_DATA_UNAVAILABLE
        }
        val format = java.text.DecimalFormat("0.0")
        val detail = plan.differenceDb?.let {
            "Incoming minus outgoing unweighted RMS: " + format.format(it) + " dB (not perceived loudness); " +
                "transition length x" + format.format(plan.durationScale)
        }
        return EffectSelectionExplanation(
            AutoMixEffect.ENERGY_MATCHING.id,
            if (plan.applied) EffectSelectionStatus.SELECTED else EffectSelectionStatus.SKIPPED,
            listOf(reason),
            if (plan.applied) EffectExecutionStatus.PLANNED else null,
            executionDetail = detail,
        )
    }

    private fun loopTransitionExplanation(): EffectSelectionExplanation? {
        val region = loopTransitionRegion
        if (activeTransitionStyle == "loop_transition" && region != null) {
            return EffectSelectionExplanation(
                AutoMixEffect.LOOP_TRANSITION.id,
                EffectSelectionStatus.SELECTED,
                listOf(EffectDecisionReason.LOOP_TRANSITION_READY),
                EffectExecutionStatus.PREPARED,
                loopStartMs = region.startMs,
                loopEndMs = region.endMs,
                timingLimitation = LoopBoundaryScheduler.TIMING_LIMITATION,
            )
        }
        val reason = loopTransitionFallbackReason ?: return null
        return EffectSelectionExplanation(
            AutoMixEffect.LOOP_TRANSITION.id,
            EffectSelectionStatus.SKIPPED,
            listOf(reason, EffectDecisionReason.LOOP_FALLBACK_CROSSFADE),
            null,
            timingLimitation = LoopBoundaryScheduler.TIMING_LIMITATION,
        )
    }

    private class StemDecision(val effect: StemEffect?, val explanation: EffectSelectionExplanation)

    /**
     * Requests background separation for the playing and upcoming tracks. The manager ignores tracks that are queued
     * or ready, so re-asking every [STEM_REQUEST_INTERVAL_MS] only retries failures such as a model installed later.
     */
    private fun requestStems() {
        if (!stemTransitionsEnabled) return
        val source = decks.stemSource ?: return
        val now = SystemClock.elapsedRealtime()
        for (item in listOfNotNull(active.currentMediaItem, nextItem)) {
            val uri = item.localConfiguration?.uri?.toString() ?: continue
            val last = stemPrefetched[item.mediaId]
            if (last == null || now - last >= STEM_REQUEST_INTERVAL_MS) {
                stemPrefetched[item.mediaId] = now
                source.prefetch(item.mediaId, uri)
            }
        }
    }

    private fun measuredLufs(item: MediaItem?): Double? {
        val key = item?.let(AnalysisKey::from) ?: return null
        val measured = decks.analysisCache?.peekLoudness(key) ?: return null
        return measured.integratedLufs?.takeIf { measured.measuredSeconds >= 20f }?.toDouble()
    }

    private fun stemAvailability(item: MediaItem?): StemAvailability? {
        if (!stemTransitionsEnabled) return StemAvailability.DISABLED
        val source = decks.stemSource ?: return null
        return item?.let { source.availability(it.mediaId) }
    }

    private fun replayGainLinear(isDeckA: Boolean): Float {
        val db = (if (isDeckA) decks.factoryA else decks.factoryB).replayGainAudioProcessor.appliedGainDb
        return if (db.isFinite()) 10f.pow(db / 20f) else 1f
    }

    /**
     * Decides whether this transition is rendered from stems. Every unmet condition falls back to the ordinary
     * two-deck crossfade; stems are never faked, and the deck envelope keeps running underneath as the fallback.
     */
    private fun decideStemTransition(
        fadeDuration: Long,
        outgoing: ResolvedTrackAudioMetadata,
        incoming: ResolvedTrackAudioMetadata,
        outgoingGrid: BeatPhaseAligner.Grid?,
        incomingGrid: BeatPhaseAligner.Grid?,
    ): StemDecision? {
        fun skipped(detail: String) = StemDecision(null, EffectSelectionExplanation(
            AutoMixEffect.STEM_AUTOMIX.id, EffectSelectionStatus.SKIPPED,
            listOf(EffectDecisionReason.STEM_TRANSITION_NOT_APPLIED), null, executionDetail = detail,
        ))
        if (!stemTransitionsEnabled) return skipped("Stem transitions are turned off in AutoMix settings.")
        val source = decks.stemSource ?: return skipped("No stem pipeline is available in this player.")
        val outgoingItem = active.currentMediaItem
        val incomingItem = standby.currentMediaItem
        if (outgoingItem == null || incomingItem == null) return skipped("Track identity unavailable.")
        val outgoingEntry = source.readyEntry(outgoingItem.mediaId)
        val incomingEntry = source.readyEntry(incomingItem.mediaId)
        val energy = decks.analysisCache?.let { cache ->
            val outKey = AnalysisKey.from(outgoingItem)
            val inKey = AnalysisKey.from(incomingItem)
            if (outKey == null || inKey == null) null else EnergyMatcher.plan(cache.peekEnergy(outKey), cache.peekEnergy(inKey))
        }?.takeIf {
            it.reason == EnergyMatchReason.WITHIN_THRESHOLD || it.reason == EnergyMatchReason.EXTENDED_FOR_RISE ||
                it.reason == EnergyMatchReason.EXTENDED_FOR_DROP
        }?.differenceDb?.toDouble()
        val plan = StemAutoMixPlanner.plan(StemPlanInput(
            outgoing = StemTrackEvidence(outgoingEntry != null, measuredLufs(outgoingItem),
                (ObservedBeatGrid.bpm(outgoingGrid) ?: outgoing.bpm)?.toDouble(), outgoingGrid?.confidence, outgoing.camelotKey),
            incoming = StemTrackEvidence(incomingEntry != null, measuredLufs(incomingItem),
                (ObservedBeatGrid.bpm(incomingGrid) ?: incoming.bpm)?.toDouble(), incomingGrid?.confidence, incoming.camelotKey),
            transitionMs = fadeDuration,
            energyDeltaDb = energy,
            deviceEligible = source.deviceEligible,
            enabled = true,
            incomingSpeed = matchedSpeed.toDouble(),
            vinylBrake = vinylBrakeTransition,
        ))
        val effect = plan.effect
        if (effect == null || outgoingEntry == null || incomingEntry == null) return skipped(plan.detail)
        val baseFade = when (activeTransitionStyle) {
            "exponential_fade" -> AutoMixEffect.EXPONENTIAL_FADE
            "s_curve_fade" -> AutoMixEffect.S_CURVE_FADE
            else -> AutoMixEffect.CROSSFADE
        }
        val stemAutoMixEffect = checkNotNull(AutoMixEffect.fromId(effect.id))
        val routes = if (vinylBrakeTransition) StemRoutes.NONE else activeDesign?.let { design ->
            // Colour-to-stem routing: white (time FX) rings the vocal stem; the rest is rendered by the design curves.
            StemRoutes(
                vocal = when {
                    design.time.echo -> StemRoute.ECHO_OUT
                    design.time.reverb -> StemRoute.REVERB_TAIL
                    else -> StemRoute.NONE
                }.takeIf { design.time.rings } ?: StemRoute.NONE,
                instrumental = StemRoute.NONE,
            )
        } ?: StemRouting.resolve(
            activeTransitionStyle, additionalEffects, stemVocalEffect, stemInstrumentalEffect,
        )
        val requested = if (effect == StemEffect.VINYL_BRAKE) listOf(stemAutoMixEffect) else {
            val loop = if (activeTransitionStyle == "loop_transition") listOf(AutoMixEffect.LOOP_TRANSITION) else emptyList()
            val routed = listOf(routes.vocal, routes.instrumental).distinct().filter { it != StemRoute.NONE }
                .mapNotNull { AutoMixEffect.fromId(it.id) }
            listOf(baseFade, stemAutoMixEffect) + loop + routed
        }
        val arbitration = AutoMixEffectArbitrator.evaluate(requested)
        if (arbitration.any { it.state == EffectLifecycleState.REJECTED || it.state == EffectLifecycleState.UNAVAILABLE }) {
            return skipped("Effect arbitration rejected the stem transition.")
        }
        stemEffect = effect
        stemRoutes = routes
        stemBpm = (ObservedBeatGrid.bpm(outgoingGrid) ?: outgoing.bpm)?.takeIf { it.isFinite() } ?: 120f
        stemEntries = outgoingEntry to incomingEntry
        stemStarted = false
        stemFellBack = false
        stemDetail = null
        stemHandoffDeadlineMs = 0L
        stemLoudnessPlan = loudnessPlan
        stemOutgoingReplayGain = replayGainLinear(transition.activeDeck == DeckTransition.Deck.A)
        stemIncomingReplayGain = replayGainLinear(transition.standbyDeck == DeckTransition.Deck.A)
        return StemDecision(effect, EffectSelectionExplanation(
            effect.id, EffectSelectionStatus.SELECTED, listOf(EffectDecisionReason.STEM_TRANSITION_APPLIED),
            EffectExecutionStatus.PLANNED, executionDetail = plan.detail,
        ))
    }

    private fun vinylBrakeStart(): Float {
        val brakeDuration = minOf(VINYL_BRAKE_DURATION_MS, activeFadeDurationMs).coerceAtLeast(800L)
        return ((activeFadeDurationMs - brakeDuration).toFloat() / activeFadeDurationMs).coerceIn(0f, 1f)
    }

    private fun startStemPlayerIfDue(progress: Float) {
        val effect = stemEffect ?: return
        val entries = stemEntries ?: return
        if (stemStarted || stemFellBack) return
        val durationFrames = activeFadeDurationMs * StemMath.SAMPLE_RATE / 1000L
        val progressFrames = (progress * durationFrames).toLong()
        if (durationFrames - progressFrames < 3 * stemPlayer.edgeFrames) {
            fallBackFromStems("The transition was already too far along to start the stem player.")
            return
        }
        val plan = stemLoudnessPlan
        val outgoingReplayGain = stemOutgoingReplayGain
        val incomingReplayGain = stemIncomingReplayGain
        try {
            stemPlayer.setVolume(userVolume * focusVolume)
            stemPlayer.start(
                outgoing = entries.first, incoming = entries.second, effect = effect,
                outgoingStartFrame = active.currentPosition * StemMath.SAMPLE_RATE / 1000L,
                incomingStartFrame = standby.currentPosition * StemMath.SAMPLE_RATE / 1000L,
                durationFrames = durationFrames,
                progressAtSampleFrames = progressFrames,
                incomingSpeed = { p -> AutomixMath.rampSpeed(matchedSpeed, p) },
                routes = stemRoutes, bpm = stemBpm, effectIntensity = effectIntensity / 100f,
                brakeStart = vinylBrakeStart(),
                design = activeDesign?.let { { p: Float -> TransitionDesignMath.frame(activeDesign ?: it, p, activeFadeDurationMs) } },
                designBeatFraction = activeDesign?.time?.beatFraction?.takeIf { it > 0f } ?: 0.5f,
                outgoingTrim = { p ->
                    outgoingReplayGain * (plan?.let { LoudnessMatcher.outgoingTrim(it.outgoingGain, p) } ?: 1f)
                },
                incomingTrim = { p ->
                    incomingReplayGain * (plan?.let { LoudnessMatcher.incomingTrim(it.incomingGain, p) } ?: 1f)
                },
                onFinished = {},
            )
            stemStarted = true
        } catch (e: Exception) {
            Log.w(TAG, "Stem player could not start", e)
            fallBackFromStems("The stem player could not start: ${e.message}")
        }
    }

    private fun onStemFailed(error: Throwable) {
        if (released || stemEffect == null) return
        Log.w(TAG, "Stem player failed", error)
        fallBackFromStems("The stem player failed: ${error.message}")
    }

    /** Stops the stem player; the decks' ordinary crossfade envelope then carries the rest of the transition. */
    private fun fallBackFromStems(detail: String) {
        stemPlayer.stop()
        if (stemEffect != null) {
            stemFellBack = true
            stemDetail = detail
        }
        applyVolumes()
    }

    private fun resetStemTransition(keepTail: Boolean = false) {
        if (keepTail) stemPlayer.stopUnlessTail() else stemPlayer.stop()
        stemRoutes = StemRoutes.NONE
        stemEffect = null
        stemEntries = null
        stemStarted = false
        stemFellBack = false
        stemDetail = null
        stemHandoffDeadlineMs = 0L
        stemLoudnessPlan = null
    }
    private fun releaseGainOwnership() {
        gainOwnershipGeneration?.let(gainOwnershipRegistry::releaseGeneration)
        gainOwnershipGeneration = null
    }

    private fun exponentialCutoff(startHz: Float, endHz: Float, progress: Float): Float =
        startHz * (endHz / startHz).toDouble().pow(progress.coerceIn(0f, 1f).toDouble()).toFloat()
}

/**
 * Swappable event-forwarding layer for a future dual-deck player. The caller must fully prepare
 * the replacement and transfer its queue before handoff.
 */
internal class SwappableDeckPlayer(initialPlayer: Player) :
    ForwardingSimpleBasePlayer(initialPlayer) {
    private var automaticHandoff = false
    private var exposedVolume = initialPlayer.volume

    override fun getState(): State {
        val state = super.getState().buildUpon().setVolume(exposedVolume)
        if (automaticHandoff) {
            state.setPositionDiscontinuity(
                Player.DISCONTINUITY_REASON_AUTO_TRANSITION, player.currentPosition
            )
        }
        return state.build()
    }

    fun setExposedVolume(volume: Float) {
        require(volume.isFinite() && volume in 0f..1f)
        exposedVolume = volume
        invalidateState()
    }

    fun handoff(replacement: Player) {
        require(replacement !== player) { "A handoff requires a different player" }
        require(replacement.applicationLooper == applicationLooper) {
            "Both decks must use the same application looper"
        }
        // Initialize the old state even when no getter has been called before the first handoff.
        currentTimeline
        automaticHandoff = true
        try {
            setPlayer(replacement)
        } finally {
            automaticHandoff = false
        }
    }
}
