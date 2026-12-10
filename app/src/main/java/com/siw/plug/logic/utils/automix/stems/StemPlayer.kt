package com.siw.plug.logic.utils.automix.stems

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import com.siw.plug.logic.utils.automix.DesignFrame
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Sink for mixed PCM; abstracted so the render loop is testable without Android. */
interface StemAudioOutput {
    /** Blocks until accepted; returns frames written or a negative value on error. */
    fun write(samples: FloatArray, frames: Int): Int
    fun start()
    fun release()
    fun setVolume(volume: Float)
    /** Frames the hardware has played since [start]. */
    fun playedFrames(): Long
}

class AudioTrackStemOutput(sessionId: Int = AudioTrack.ERROR) : StemAudioOutput {
    private val track: AudioTrack

    init {
        val minBytes = AudioTrack.getMinBufferSize(StemMath.SAMPLE_RATE, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_FLOAT)
        require(minBytes > 0) { "AudioTrack float stereo unsupported" }
        val builder = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setSampleRate(StemMath.SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
            .setBufferSizeInBytes(minBytes * 2)
            .setTransferMode(AudioTrack.MODE_STREAM)
        track = builder.build()
        check(track.state == AudioTrack.STATE_INITIALIZED) { "AudioTrack not initialised" }
    }

    override fun write(samples: FloatArray, frames: Int) = track.write(samples, 0, frames * 2, AudioTrack.WRITE_BLOCKING) / 2
    override fun start() = track.play()
    override fun setVolume(volume: Float) { track.setVolume(volume) }
    override fun playedFrames() = track.playbackHeadPosition.toLong() and 0xFFFFFFFFL
    override fun release() { runCatching { track.stop() }; track.release() }
}

object StemMath {
    const val SAMPLE_RATE = 44_100
}

/**
 * Renders a stem transition on its own audio-priority thread. All heavy lifting happened earlier (cached stems);
 * this only reads PCM files, mixes four sources and writes to the output. Any failure calls [onFailed] exactly once
 * so the caller can restore the ordinary deck crossfade.
 */
class StemPlayer(
    private val outputFactory: () -> StemAudioOutput,
    private val onFailed: (Throwable) -> Unit,
) {
    @Volatile private var current = AtomicBoolean(false)
    @Volatile private var thread: Thread? = null
    @Volatile var framesRendered = 0L
        private set
    @Volatile var lastActiveSources = 0
        private set

    /**
     * Starts rendering [effect]. [durationFrames] is the whole transition; the caller sampled deck positions
     * ([outgoingStartFrame], [incomingStartFrame], 44.1 kHz frames) at [sampledAtNanos] when the transition had
     * progressed [progressAtSampleFrames] frames. Thread start-up and file opening are compensated by advancing
     * both stems and the gain curves by the elapsed time. [onFinished] runs once the tail has been played out.
     */
    fun start(
        outgoing: StemEntry, incoming: StemEntry, effect: StemEffect,
        outgoingStartFrame: Long, incomingStartFrame: Long, durationFrames: Long,
        progressAtSampleFrames: Long = 0L, sampledAtNanos: Long = System.nanoTime(),
        outgoingTrim: (Float) -> Float = { 1f }, incomingTrim: (Float) -> Float = { 1f },
        incomingSpeed: ((progress: Float) -> Float)? = null,
        routes: StemRoutes = StemRoutes.NONE,
        bpm: Float = 120f,
        effectIntensity: Float = 1f,
        brakeStart: Float = StemTransitionMath.DEFAULT_BRAKE_START,
        design: ((progress: Float) -> DesignFrame)? = null,
        designBeatFraction: Float = 0.5f,
        onFinished: () -> Unit,
    ) {
        check(!current.get()) { "StemPlayer already running" }
        val running = AtomicBoolean(true)
        current = running
        framesPlayed = 0
        framesRendered = 0
        totalFrames = 0
        mainDone = false
        tailRinging = false
        val t = Thread({
            var readers: List<StemPcmReader> = emptyList()
            var out: StemAudioOutput? = null
            try {
                readers = (outgoing.files + incoming.files).map { StemPcmReader(it) }
                out = outputFactory()
                out.setVolume(volume)
                val elapsedFrames = ((System.nanoTime() - sampledAtNanos).coerceAtLeast(0L) * StemMath.SAMPLE_RATE / 1_000_000_000L) +
                    SETUP_SLACK_FRAMES
                val base = progressAtSampleFrames + elapsedFrames
                val startSpeed = incomingSpeed?.invoke((base.toFloat() / durationFrames).coerceIn(0f, 1f)) ?: 1f
                for (k in 0..3) readers[k].seekToFrame(outgoingStartFrame + elapsedFrames)
                // The incoming deck has been stretched, so it has advanced through the file faster than wall time.
                val incomingFrame = incomingStartFrame + (elapsedFrames * startSpeed).toLong()
                for (k in 4..7) readers[k].seekToFrame(incomingFrame)
                val total = durationFrames - base
                if (total <= 0) { mainDone = true; running.set(false); onFinished(); return@Thread }
                totalFrames = total
                val vinyl = effect == StemEffect.VINYL_BRAKE
                val activeRoutes = if (vinyl) StemRoutes.NONE else routes
                val tail = StemRouting.tailFrames(activeRoutes, bpm)
                val tailFade = minOf(TAIL_FADE_FRAMES, maxOf(tail, 1L))
                // Stem files are ordered vocals, drums, bass, other; the instrumental bed is drums + other.
                val bassSwap = activeRoutes.instrumental == StemRoute.BASS_SWAP
                val instrumentalRoute = if (bassSwap) StemRoute.NONE else activeRoutes.instrumental
                val bassRoute = if (bassSwap) StemRoute.NONE else activeRoutes.instrumental
                val stretcher = incomingSpeed?.let { speed ->
                    StemTempoStretcher(readers[4], SumStemSource(readers[5], readers[7]), readers[6]) { f ->
                        speed(((base + f).toFloat() / durationFrames).coerceIn(0f, 1f))
                    }
                }
                val brakeRate = StemRate { f ->
                    StemTransitionMath.brakeRate(((base + f).toFloat() / durationFrames).coerceIn(0f, 1f), brakeStart)
                }
                var aVocal: StemSource = readers[0]
                var aInst: StemSource = SumStemSource(readers[1], readers[3])
                var aBass: StemSource = readers[2]
                var bVocal: StemSource = stretcher?.vocals ?: readers[4]
                var bInst: StemSource = stretcher?.accompaniment ?: SumStemSource(readers[5], readers[7])
                var bBass: StemSource = stretcher?.bass ?: readers[6]
                if (vinyl) {
                    aVocal = VariableRateSource(aVocal, brakeRate)
                    aInst = VariableRateSource(aInst, brakeRate)
                    aBass = VariableRateSource(aBass, brakeRate)
                }
                val ringVocal = activeRoutes.vocal.rings
                val ringInstrumental = activeRoutes.instrumental.rings
                fun leadIn(f: Long) = (f.toFloat() / EDGE_FRAMES).coerceIn(0f, 1f)
                fun leadOut(f: Long) = ((total - f).toFloat() / EDGE_FRAMES).coerceIn(0f, 1f)
                fun progressAt(f: Long) = ((base + f).toFloat() / durationFrames).coerceIn(0f, 1f)
                fun rawGains(f: Long): StemGains {
                    val progress = progressAt(f)
                    val frame = design?.invoke(progress)
                    var g = if (frame != null) {
                        // AI design: volume curve on vocals and bed, EQ curve on the isolated bass stem.
                        val o = frame.outgoing
                        val n = frame.incoming
                        StemGains(o.volume, o.volume, n.volume, n.volume, o.volume * o.bass, n.volume * n.bass)
                    } else StemTransitionMath.gains(effect, progress, brakeStart)
                    if (bassSwap) g = StemTransitionMath.bassSwap(g, progress, effectIntensity, durationFrames)
                    val o = outgoingTrim(progress) * leadIn(f)
                    val i = incomingTrim(progress) * leadOut(f)
                    return StemGains(
                        g.aVocal * o, g.aInstrumental * o, g.bVocal * i, g.bInstrumental * i,
                        g.aBass * o, g.bBass * i,
                    )
                }
                if (activeRoutes.anyActive && design == null) {
                    // Ringing stems feed the effect with an un-gained send so the echo/reverb tail outlives the dry fade.
                    fun wrap(src: StemSource, route: StemRoute, isOutgoing: Boolean, pick: (StemGains) -> Float): StemSource {
                        if (route == StemRoute.NONE) return src
                        val ring = isOutgoing && route.rings
                        return ProcessedStemSource(src, StemEffectProcessor(), StemEffectConfigurator { p, f ->
                            val progress = progressAt(f)
                            StemRouting.configure(p, route, isOutgoing, progress, effectIntensity, bpm)
                            if (ring) {
                                p.dry = pick(rawGains(f))
                                p.send = leadIn(f) * (1f - ((progress - 0.75f) / 0.25f).coerceIn(0f, 1f))
                            }
                        })
                    }
                    aVocal = wrap(aVocal, activeRoutes.vocal, true) { it.aVocal }
                    aInst = wrap(aInst, instrumentalRoute, true) { it.aInstrumental }
                    aBass = wrap(aBass, bassRoute, true) { it.aBass }
                    bVocal = wrap(bVocal, activeRoutes.vocal, false) { it.bVocal }
                    bInst = wrap(bInst, instrumentalRoute, false) { it.bInstrumental }
                    bBass = wrap(bBass, bassRoute, false) { it.bBass }
                }
                if (design != null && !vinyl) {
                    // Colour-to-stem routing: white (time FX) on the outgoing vocal, magenta (filter) on the instrumental bed.
                    val safeBpm = bpm.takeIf { it.isFinite() && it in 30f..300f } ?: 120f
                    aVocal = ProcessedStemSource(aVocal, StemEffectProcessor(), StemEffectConfigurator { p, f ->
                        val progress = progressAt(f)
                        val d = design(progress).outgoing
                        p.highPassHz = 0f; p.lowPassHz = 0f; p.bassKeep = 1f; p.tremoloDepth = 0f
                        p.echoWet = d.echoWet; p.reverbWet = d.reverbWet; p.dry = 1f; p.send = 1f
                        if (d.echoWet > 0f) {
                            p.echoDelayFrames = (60_000f / safeBpm * designBeatFraction * StemMath.SAMPLE_RATE / 1000f).toInt()
                            p.echoFeedback = d.echoFeedback
                        }
                        if (ringVocal) {
                            p.dry = rawGains(f).aVocal
                            p.send = leadIn(f) * (1f - ((progress - 0.75f) / 0.25f).coerceIn(0f, 1f))
                        }
                    })
                    fun bed(src: StemSource, outgoingDeck: Boolean) =
                        ProcessedStemSource(src, StemEffectProcessor(), StemEffectConfigurator { p, f ->
                            val frame = design(progressAt(f))
                            val d = if (outgoingDeck) frame.outgoing else frame.incoming
                            p.highPassHz = d.highPassHz; p.lowPassHz = d.lowPassHz; p.bassKeep = 1f; p.tremoloDepth = 0f
                            p.echoWet = 0f; p.reverbWet = 0f; p.dry = 1f; p.send = 1f
                        })
                    aInst = bed(aInst, true)
                    bInst = bed(bInst, false)
                }
                val mixer = StemMixer(aVocal, aInst, aBass, bVocal, bInst, bBass) { f ->
                    val g = rawGains(f)
                    // Permanent -4.5 dB summing headroom, eased to unity at the deck hand-over edges.
                    val h = StemTransitionMath.headroom(if (tail > 0) leadIn(f) else minOf(leadIn(f), leadOut(f)))
                    val env = if (f < total) 1f else ((total + tail - f).toFloat() / tailFade).coerceIn(0f, 1f)
                    StemGains(
                        (if (ringVocal) env else g.aVocal) * h, (if (ringInstrumental) env else g.aInstrumental) * h,
                        g.bVocal * h, g.bInstrumental * h,
                        (if (ringInstrumental) env else g.aBass) * h, g.bBass * h,
                    )
                }
                val buf = FloatArray(BLOCK_FRAMES * 2)
                val renderFrames = total + tail
                tailRinging = tail > 0
                var written = 0L
                var started = false
                while (running.get() && written < renderFrames) {
                    val n = minOf(BLOCK_FRAMES.toLong(), renderFrames - written).toInt()
                    mixer.mix(buf, n)
                    lastActiveSources = mixer.lastActiveSources
                    val w = out.write(buf, n)
                    if (w < 0) throw IllegalStateException("AudioTrack write error $w")
                    written += n
                    framesRendered = written
                    if (!started && written >= PREFILL_FRAMES) { out.start(); started = true }
                    if (started) {
                        framesPlayed = out.playedFrames()
                        if (framesPlayed >= total) mainDone = true
                    }
                }
                mainDone = true
                if (!started && running.get()) { out.start(); started = true }
                val drainDeadline = System.nanoTime() + DRAIN_TIMEOUT_NANOS
                while (running.get() && out.playedFrames() < written && System.nanoTime() < drainDeadline) {
                    framesPlayed = out.playedFrames()
                    Thread.sleep(5)
                }
                framesPlayed = written
                val finished = running.get()
                // Clear before the callback so it may start another transition.
                running.set(false)
                if (finished) onFinished()
            } catch (_: InterruptedException) {
            } catch (t: Throwable) {
                if (running.getAndSet(false)) onFailed(t)
            } finally {
                outputRef = null
                runCatching { out?.release() }
                readers.forEach { runCatching { it.close() } }
                running.set(false)
            }
        }, "StemPlayer")
        t.priority = Thread.MAX_PRIORITY
        thread = t
        t.start()
    }

    /** Output frames the hardware has actually played since start (drives deck/stem hand-over gains). */
    @Volatile var framesPlayed = 0L
        private set
    /** Frames this player will write in total; 0 until started. */
    @Volatile var totalFrames = 0L
        private set
    @Volatile private var volume = 1f
    @Volatile private var outputRef: StemAudioOutput? = null

    fun setVolume(v: Float) { volume = v; outputRef?.setVolume(v) }
    val isRunning: Boolean get() = current.get()
    /** True once the crossfade portion has been played; an effect tail may still be ringing out. */
    @Volatile var mainDone = false
        private set
    /** True while only the effect tail (past the crossfade end) is still rendering. */
    val isInTail: Boolean get() = current.get() && totalFrames > 0 && framesRendered >= totalFrames
    val edgeFrames: Long get() = EDGE_FRAMES

    /** Like [stop], but lets a ringing effect tail finish after the crossfade portion has been played. */
    fun stopUnlessTail() {
        if (!(mainDone && isInTail && tailRinging)) stop()
    }

    @Volatile private var tailRinging = false

    /** Stops promptly; safe from any thread. The render thread releases the output. */
    fun stop() {
        current.set(false)
        thread?.interrupt()
    }

    private companion object {
        const val BLOCK_FRAMES = 1024
        const val PREFILL_FRAMES = 4096L
        /** Length of the deck-to-stem and stem-to-deck hand-over ramps (300 ms). */
        const val EDGE_FRAMES = 13_230L
        const val SETUP_SLACK_FRAMES = 220L
        const val DRAIN_TIMEOUT_NANOS = 1_000_000_000L
        const val TAIL_FADE_FRAMES = 4_410L
    }
}
