package com.siw.plug.logic.utils.automix.stems

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Lightweight DJ-effect chain for one stereo stem. Everything is pre-allocated in the constructor and [process]
 * works in place on interleaved stereo floats, so the render thread never allocates.
 *
 * Signal flow: high-pass -> low-pass -> bass cut -> tremolo = `y`; the output is
 * `dry * y + echoWet * echo(send * y) + reverbWet * reverb(send * y)`. Dry, send and wet levels are ramped linearly
 * across each call, so per-chunk parameter updates never click.
 */
class StemEffectProcessor(private val sampleRate: Int = StemMath.SAMPLE_RATE) {
    var highPassHz = 0f
    var lowPassHz = 0f
    /** 1 leaves the bass untouched, 0 removes everything below [BASS_SPLIT_HZ]. */
    var bassKeep = 1f
    var tremoloDepth = 0f
    var tremoloHz = 0f
    var dry = 1f
    var send = 1f
    var echoWet = 0f
    var echoFeedback = 0f
    var echoDelayFrames = 0
    var reverbWet = 0f

    private class Biquad {
        var b0 = 1f; var b1 = 0f; var b2 = 0f; var a1 = 0f; var a2 = 0f
        var z1l = 0f; var z2l = 0f; var z1r = 0f; var z2r = 0f
        var freq = -1f

        fun design(hz: Float, rate: Int, highPass: Boolean) {
            if (kotlin.math.abs(hz - freq) < 0.5f) return
            freq = hz
            val f = hz.coerceIn(10f, rate * 0.45f)
            val w0 = 2.0 * PI * f / rate
            val c = cos(w0).toFloat()
            val alpha = (sin(w0) / (2.0 * 0.7071)).toFloat()
            val a0 = 1f + alpha
            if (highPass) { b0 = (1f + c) / 2f / a0; b1 = -(1f + c) / a0 } else { b0 = (1f - c) / 2f / a0; b1 = (1f - c) / a0 }
            b2 = b0
            a1 = -2f * c / a0
            a2 = (1f - alpha) / a0
        }

        fun left(x: Float): Float { val y = b0 * x + z1l; z1l = b1 * x - a1 * y + z2l; z2l = b2 * x - a2 * y; return y }
        fun right(x: Float): Float { val y = b0 * x + z1r; z1r = b1 * x - a1 * y + z2r; z2r = b2 * x - a2 * y; return y }

        fun clear() { z1l = 0f; z2l = 0f; z1r = 0f; z2r = 0f; freq = -1f }
    }

    private val hp = Biquad()
    private val lp = Biquad()
    private var bassLpL = 0f
    private var bassLpR = 0f
    private val bassCoef = (1.0 - kotlin.math.exp(-2.0 * PI * BASS_SPLIT_HZ / sampleRate)).toFloat()
    private var tremPhase = 0.0

    private val echoSize = sampleRate * MAX_ECHO_SECONDS + 2
    private val echoL = FloatArray(echoSize)
    private val echoR = FloatArray(echoSize)
    private var echoPos = 0

    private val combLengths = IntArray(COMBS) { (sampleRate * COMB_SECONDS[it]).toInt() }
    private val combL = Array(COMBS) { FloatArray(combLengths[it]) }
    private val combR = Array(COMBS) { FloatArray(combLengths[it] + STEREO_SPREAD) }
    private val combPos = IntArray(COMBS)
    private val combPosR = IntArray(COMBS)
    private val combLpL = FloatArray(COMBS)
    private val combLpR = FloatArray(COMBS)

    private var primed = false
    private var prevDry = 1f
    private var prevSend = 1f
    private var prevEchoWet = 0f
    private var prevReverbWet = 0f

    fun reset() {
        hp.clear(); lp.clear()
        bassLpL = 0f; bassLpR = 0f; tremPhase = 0.0
        echoL.fill(0f); echoR.fill(0f); echoPos = 0
        for (i in 0 until COMBS) { combL[i].fill(0f); combR[i].fill(0f); combPos[i] = 0; combPosR[i] = 0; combLpL[i] = 0f; combLpR[i] = 0f }
        primed = false
    }

    /** True when every stage is neutral, so the buffer can pass through untouched. */
    val isNeutral: Boolean
        get() = highPassHz <= 0f && lowPassHz <= 0f && bassKeep >= 1f && tremoloDepth <= 0f &&
            echoWet <= 0f && reverbWet <= 0f && prevEchoWet <= 0f && prevReverbWet <= 0f && dry == 1f && prevDry == 1f

    fun process(buf: FloatArray, frames: Int) {
        if (!primed) { prevDry = dry; prevSend = send; prevEchoWet = echoWet; prevReverbWet = reverbWet; primed = true }
        if (isNeutral) return
        val useHp = highPassHz > 0f
        val useLp = lowPassHz > 0f && lowPassHz < sampleRate * 0.45f
        if (useHp) hp.design(highPassHz, sampleRate, true)
        if (useLp) lp.design(lowPassHz, sampleRate, false)
        val cut = 1f - bassKeep
        val delay = echoDelayFrames.coerceIn(1, echoSize - 1)
        val feedback = echoFeedback.coerceIn(0f, 0.9f)
        val trem = tremoloDepth > 0f
        val phaseStep = 2.0 * PI * tremoloHz / sampleRate
        val inv = 1f / frames
        val dDry = (dry - prevDry) * inv
        val dSend = (send - prevSend) * inv
        val dEcho = (echoWet - prevEchoWet) * inv
        val dRev = (reverbWet - prevReverbWet) * inv
        var curDry = prevDry
        var curSend = prevSend
        var curEcho = prevEchoWet
        var curRev = prevReverbWet
        val useEcho = echoWet > 0f || prevEchoWet > 0f
        val useReverb = reverbWet > 0f || prevReverbWet > 0f
        for (n in 0 until frames) {
            val i = n * 2
            var l = buf[i]
            var r = buf[i + 1]
            if (useHp) { l = hp.left(l); r = hp.right(r) }
            if (useLp) { l = lp.left(l); r = lp.right(r) }
            if (cut > 0f) {
                bassLpL += bassCoef * (l - bassLpL)
                bassLpR += bassCoef * (r - bassLpR)
                l -= cut * bassLpL
                r -= cut * bassLpR
            }
            if (trem) {
                val g = (1f - tremoloDepth) + tremoloDepth * cos(tremPhase).toFloat()
                l *= g; r *= g
                tremPhase += phaseStep
                if (tremPhase > 2.0 * PI) tremPhase -= 2.0 * PI
            }
            var outL = curDry * l
            var outR = curDry * r
            val sl = curSend * l
            val sr = curSend * r
            if (useEcho) {
                var rp = echoPos - delay
                if (rp < 0) rp += echoSize
                val dl = echoL[rp]
                val dr = echoR[rp]
                echoL[echoPos] = sl + dl * feedback
                echoR[echoPos] = sr + dr * feedback
                echoPos = if (echoPos + 1 == echoSize) 0 else echoPos + 1
                outL += curEcho * dl
                outR += curEcho * dr
            }
            if (useReverb) {
                val m = (sl + sr) * 0.5f * REVERB_INPUT
                var wl = 0f
                var wr = 0f
                for (c in 0 until COMBS) {
                    val bl = combL[c]
                    val pl = combPos[c]
                    val yl = bl[pl]
                    combLpL[c] = yl + (combLpL[c] - yl) * REVERB_DAMP
                    bl[pl] = m + combLpL[c] * REVERB_FEEDBACK
                    combPos[c] = if (pl + 1 == bl.size) 0 else pl + 1
                    wl += yl
                    val br = combR[c]
                    val pr = combPosR[c]
                    val yr = br[pr]
                    combLpR[c] = yr + (combLpR[c] - yr) * REVERB_DAMP
                    br[pr] = m + combLpR[c] * REVERB_FEEDBACK
                    combPosR[c] = if (pr + 1 == br.size) 0 else pr + 1
                    wr += yr
                }
                outL += curRev * wl
                outR += curRev * wr
            }
            buf[i] = outL
            buf[i + 1] = outR
            curDry += dDry; curSend += dSend; curEcho += dEcho; curRev += dRev
        }
        prevDry = dry; prevSend = send; prevEchoWet = echoWet; prevReverbWet = reverbWet
    }

    companion object {
        const val BASS_SPLIT_HZ = 250f
        const val MAX_ECHO_SECONDS = 2
        private const val COMBS = 4
        private val COMB_SECONDS = doubleArrayOf(0.0297, 0.0371, 0.0411, 0.0437)
        private const val STEREO_SPREAD = 23
        private const val REVERB_FEEDBACK = 0.82f
        private const val REVERB_DAMP = 0.35f
        private const val REVERB_INPUT = 0.5f
    }
}
