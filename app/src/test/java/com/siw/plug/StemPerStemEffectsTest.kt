package com.siw.plug

import com.siw.plug.logic.utils.automix.stems.ProcessedStemSource
import com.siw.plug.logic.utils.automix.stems.StemAutoMixPlanner
import com.siw.plug.logic.utils.automix.stems.StemEffect
import com.siw.plug.logic.utils.automix.stems.StemEffectConfigurator
import com.siw.plug.logic.utils.automix.stems.StemEffectProcessor
import com.siw.plug.logic.utils.automix.stems.StemMixer
import com.siw.plug.logic.utils.automix.stems.StemPlanInput
import com.siw.plug.logic.utils.automix.stems.StemPlanReason
import com.siw.plug.logic.utils.automix.stems.StemRoute
import com.siw.plug.logic.utils.automix.stems.StemRoutes
import com.siw.plug.logic.utils.automix.stems.StemRouting
import com.siw.plug.logic.utils.automix.stems.StemSource
import com.siw.plug.logic.utils.automix.stems.StemTrackEvidence
import com.siw.plug.logic.utils.automix.stems.StemTransitionMath
import com.siw.plug.logic.utils.automix.stems.VariableRateSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertEquals as assertEq
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class StemPerStemEffectsTest {
    private class Sine(private val hz: Double = 440.0, private val amp: Float = 0.5f) : StemSource {
        var pos = 0L
        override fun read(out: FloatArray, frames: Int): Int {
            for (i in 0 until frames) {
                val v = (amp * sin(2 * PI * hz * pos / 44100.0)).toFloat()
                out[i * 2] = v; out[i * 2 + 1] = v; pos++
            }
            return frames
        }
    }

    private fun peak(buf: FloatArray, frames: Int): Float {
        var p = 0f
        for (i in 0 until frames * 2) { assertTrue(buf[i].isFinite()); p = maxOf(p, abs(buf[i])) }
        return p
    }

    @Test fun everyRouteProducesFiniteBoundedOutput() {
        for (route in StemRoute.entries) for (outgoing in listOf(true, false)) {
            val proc = StemEffectProcessor()
            val src = ProcessedStemSource(Sine(), proc, StemEffectConfigurator { p, frame ->
                StemRouting.configure(p, route, outgoing, (frame / 88200f).coerceIn(0f, 1f), 1f, 120f)
            })
            val buf = FloatArray(4096 * 2)
            repeat(50) { src.read(buf, 4096); assertTrue(peak(buf, 4096) < 4f) }
        }
    }

    @Test fun neutralProcessorIsPassThrough() {
        val proc = StemEffectProcessor()
        assertTrue(proc.isNeutral)
        val buf = FloatArray(256 * 2) { (it % 17) / 17f }
        val copy = buf.copyOf()
        proc.process(buf, 256)
        assertTrue(buf.contentEquals(copy))
    }

    @Test fun echoTailRingsThenDecays() {
        val proc = StemEffectProcessor()
        proc.dry = 1f; proc.send = 1f; proc.echoWet = 0.8f; proc.echoFeedback = 0.5f; proc.echoDelayFrames = 4410
        val burst = FloatArray(1024 * 2) { 0.5f }
        proc.process(burst, 1024)
        proc.send = 0f; proc.dry = 0f
        var first = 0f
        var last = 0f
        repeat(40) { i ->
            val silent = FloatArray(4410 * 2)
            proc.process(silent, 4410)
            val p = peak(silent, 4410)
            if (i == 1) first = p
            last = p
        }
        assertTrue("echo should ring: $first", first > 0.01f)
        assertTrue("echo should decay: $last < $first", last < first)
    }

    @Test fun highPassRemovesLowToneMoreThanHighTone() {
        fun rms(hz: Double): Double {
            val p = StemEffectProcessor(); p.highPassHz = 2000f
            val s = Sine(hz); val b = FloatArray(8192 * 2)
            s.read(b, 8192); p.process(b, 8192); s.read(b, 8192); p.process(b, 8192)
            return b.map { it * it.toDouble() }.average()
        }
        assertTrue(rms(100.0) < rms(8000.0) * 0.1)
    }

    @Test fun variableRateIdentityAndStretch() {
        val ref = FloatArray(1000 * 2); Sine().read(ref, 1000)
        val id = VariableRateSource(Sine()) { 1f }
        val got = FloatArray(1000 * 2); id.read(got, 1000)
        for (i in 0 until 800 * 2) assertEquals(ref[i].toDouble(), got[i].toDouble(), 1e-3)

        val inner = Sine()
        val half = VariableRateSource(inner) { 0.5f }
        half.read(FloatArray(2000 * 2), 2000)
        assertTrue("consumed ${inner.pos}", inner.pos in 900L..1400L)
    }

    @Test fun routingResolvesSameNoneAndOverrides() {
        assertEquals(StemRoutes(StemRoute.ECHO_OUT, StemRoute.ECHO_OUT),
            StemRouting.resolve("echo_out", emptySet(), StemRouting.SAME, StemRouting.SAME))
        assertEquals(StemRoutes(StemRoute.ECHO_OUT, StemRoute.BASS_SWAP),
            StemRouting.resolve("smooth", emptySet(), "echo_out", "bass_swap"))
        assertEquals(StemRoutes(StemRoute.NONE, StemRoute.FILTER_SWEEP),
            StemRouting.resolve("filter_sweep", emptySet(), "none", StemRouting.SAME))
        assertEquals(StemRoutes(StemRoute.REVERB_TAIL, StemRoute.REVERB_TAIL),
            StemRouting.resolve("smooth", setOf("reverb_tail"), StemRouting.SAME, StemRouting.SAME))
        assertFalse(StemRouting.resolve("smooth", emptySet(), StemRouting.SAME, StemRouting.SAME).anyActive)
    }

    @Test fun tailIsTwoBeatsCappedAtTwoSeconds() {
        val rings = StemRoutes(StemRoute.ECHO_OUT, StemRoute.NONE)
        assertEquals(44100L, StemRouting.tailFrames(rings, 120f))
        assertEquals(88200L, StemRouting.tailFrames(rings, 40f))
        assertEquals(0L, StemRouting.tailFrames(StemRoutes(StemRoute.BASS_SWAP, StemRoute.BASS_SWAP), 120f))
    }

    @Test fun vinylBrakeGainsAndRate() {
        val start = StemTransitionMath.gains(StemEffect.VINYL_BRAKE, 0.5f)
        assertEq(1.0, start.aVocal.toDouble(), 1e-4)
        assertEq(0.0, start.bVocal.toDouble(), 1e-4)
        val end = StemTransitionMath.gains(StemEffect.VINYL_BRAKE, 1f)
        assertEq(0.0, end.aVocal.toDouble() + end.aInstrumental, 1e-4)
        assertTrue(StemTransitionMath.brakeRate(0f, 0.8f) > StemTransitionMath.brakeRate(1f, 0.8f))
        assertTrue(StemTransitionMath.brakeRate(1f, 0.8f) >= StemTransitionMath.BRAKE_MIN_RATE - 1e-5f)
    }

    @Test fun plannerVinylBypassesTempoAndKeyEvidence() {
        val a = StemTrackEvidence(true, -14.0, 90.0, 0.9f, "1A")
        val b = StemTrackEvidence(true, -14.0, 150.0, 0.9f, "7B")
        val normal = StemAutoMixPlanner.plan(StemPlanInput(a, b, 8000, null, true, true))
        assertTrue(normal.effect == null)
        val vinyl = StemAutoMixPlanner.plan(StemPlanInput(a, b, 8000, null, true, true, vinylBrake = true))
        assertEquals(StemEffect.VINYL_BRAKE, vinyl.effect)
        assertEquals(StemPlanReason.SELECTED, vinyl.reason)
    }

    @Test fun headroomTrimIsAboutMinus3point5Db() {
        assertEquals(10.0.let { Math.pow(it, -3.5 / 20.0) }, StemTransitionMath.HEADROOM_TRIM.toDouble(), 1e-3)
    }
}
