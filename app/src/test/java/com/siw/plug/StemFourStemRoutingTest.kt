package com.siw.plug

import com.siw.plug.logic.utils.automix.stems.StemEntry
import com.siw.plug.logic.utils.automix.stems.StemGains
import com.siw.plug.logic.utils.automix.stems.StemMixer
import com.siw.plug.logic.utils.automix.stems.StemRate
import com.siw.plug.logic.utils.automix.stems.StemSoftLimiter
import com.siw.plug.logic.utils.automix.stems.StemSource
import com.siw.plug.logic.utils.automix.stems.StemTransitionMath
import com.siw.plug.logic.utils.automix.stems.SumStemSource
import com.siw.plug.logic.utils.automix.stems.VariableRateSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class StemFourStemRoutingTest {
    private fun constant(v: Float) = object : StemSource {
        override fun read(out: FloatArray, frames: Int): Int { out.fill(v, 0, frames * 2); return frames }
    }

    private val d = 44_100L * 10

    @Test fun bassSwapKeepsOutgoingBassUntilTheMiddleThenHandsOver() {
        val base = StemTransitionMath.gains(com.siw.plug.logic.utils.automix.stems.StemEffect.INSTRUMENTAL_FADE, 0.1f)
        val early = StemTransitionMath.bassSwap(base, 0.1f, 1f, d)
        assertEquals(1f, early.aBass, 1e-4f); assertEquals(0f, early.bBass, 1e-4f)
        val late = StemTransitionMath.bassSwap(base, 0.9f, 1f, d)
        assertEquals(0f, late.aBass, 1e-4f); assertEquals(1f, late.bBass, 1e-4f)
        // the drums + other bed keeps the effect's own curve
        assertEquals(base.aInstrumental, early.aInstrumental, 0f)
        assertEquals(base.bInstrumental, late.bInstrumental, 0f)
    }

    @Test fun bassSwapRampIsNeverShorterThanTwentyMilliseconds() {
        val duration = 44_100L * 2
        var prev = StemTransitionMath.bassSwap(StemGains(1f, 1f, 0f, 0f), 0f, 1f, duration).aBass
        var maxStep = 0f
        val steps = duration.toInt()
        for (f in 1..steps) {
            val g = StemTransitionMath.bassSwap(StemGains(1f, 1f, 0f, 0f), f / steps.toFloat(), 1f, duration).aBass
            maxStep = maxOf(maxStep, abs(g - prev)); prev = g
        }
        // a 20 ms ramp at 44.1 kHz is 882 samples, so no single-sample step may exceed ~2/882
        assertTrue("max step $maxStep", maxStep < 2f / 882f)
    }

    @Test fun zeroIntensityLeavesBassOnTheEffectCurve() {
        val base = StemGains(0.2f, 0.3f, 0.4f, 0.5f)
        assertEquals(base, StemTransitionMath.bassSwap(base, 0.5f, 0f, d))
    }

    @Test fun mixerSumsSixSourcesAndSoftLimitsTheResult() {
        val mixer = StemMixer(constant(0.1f), constant(0.2f), constant(0.3f), constant(0.4f), constant(0.5f), constant(0.6f)) {
            StemGains(1f, 1f, 1f, 1f, 1f, 1f)
        }
        val out = FloatArray(256)
        mixer.mix(out, 128)
        // raw sum 2.1 is far above full scale: the limiter must keep every sample at or below 1.0
        assertTrue(out.all { abs(it) <= 1f })
        assertTrue(out[0] > 0.9f)
    }

    @Test fun limiterIsTransparentBelowTheKneeAndBoundedAbove() {
        assertEquals(0.5f, StemSoftLimiter.process(0.5f), 0f)
        assertTrue(StemSoftLimiter.process(10f) <= 1f)
        assertTrue(StemSoftLimiter.process(-10f) >= -1f)
    }

    @Test fun sumSourceAddsDrumsAndOther() {
        val out = FloatArray(8)
        SumStemSource(constant(0.25f), constant(0.5f)).read(out, 4)
        assertTrue(out.all { abs(it - 0.75f) < 1e-6f })
    }

    @Test fun catmullRomIsExactAtNodesAndInterpolatesSinesAccurately() {
        assertEquals(2f, VariableRateSource.cubic(1f, 2f, 3f, 4f, 0f), 1e-6f)
        assertEquals(3f, VariableRateSource.cubic(1f, 2f, 3f, 4f, 1f), 1e-6f)
        assertEquals(2.5f, VariableRateSource.cubic(1f, 2f, 3f, 4f, 0.5f), 1e-6f)
        val hz = 1000.0
        val src = object : StemSource {
            var n = 0
            override fun read(out: FloatArray, frames: Int): Int {
                for (i in 0 until frames) {
                    val v = sin(2 * PI * hz * n++ / 44_100.0).toFloat()
                    out[i * 2] = v; out[i * 2 + 1] = v
                }
                return frames
            }
        }
        // rate 0.5 resamples at half-sample positions; cubic error on a 1 kHz tone is far below linear's
        val vr = VariableRateSource(src, StemRate { 0.5f })
        val out = FloatArray(2 * 2000)
        vr.read(out, 2000)
        var worst = 0.0
        for (n in 8 until 1990) {
            val expected = sin(2 * PI * hz * (n * 0.5) / 44_100.0)
            worst = maxOf(worst, abs(out[n * 2] - expected))
        }
        assertTrue("worst error $worst", worst < 2e-3)
    }

    @Test fun stemEntryExposesFourFilesInOrder() {
        val dir = java.io.File("x")
        val e = StemEntry(com.siw.plug.logic.utils.automix.stems.StemKey("t", "c", "m", "v"), dir, 1, 44100, 2, List(4) { "" }, 0, 0, 0)
        assertEquals(listOf("vocals.pcm16", "drums.pcm16", "bass.pcm16", "other.pcm16"), e.files.map { it.name })
    }
}
