package com.siw.plug

import com.siw.plug.logic.utils.automix.AdaptiveCurves
import com.siw.plug.logic.utils.automix.AdaptiveDesignCache
import com.siw.plug.logic.utils.automix.AdaptiveKey
import com.siw.plug.logic.utils.automix.AdaptiveLookahead
import com.siw.plug.logic.utils.automix.PrecomputedAdaptive
import com.siw.plug.logic.utils.automix.SliceEnvelope
import com.siw.plug.logic.utils.automix.AiTransitionDirector
import com.siw.plug.logic.utils.automix.BeatClock
import com.siw.plug.logic.utils.automix.CamelotKeys
import com.siw.plug.logic.utils.automix.DirectorInput
import com.siw.plug.logic.utils.automix.EqMode
import com.siw.plug.logic.utils.automix.FilterMode
import com.siw.plug.logic.utils.automix.TimeMode
import com.siw.plug.logic.utils.automix.TransitionDesign
import com.siw.plug.logic.utils.automix.TransitionDesignMath
import com.siw.plug.logic.utils.automix.VolumeMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class TransitionDesignTest {
    private val clock = BeatClock(firstBeatMs = 0.0, periodMs = 500.0)

    private fun input(
        out: Float = 120f, inc: Float = 120f, outKey: String? = "8A", inKey: String? = "8A",
        vOut: Float = 0f, vIn: Float = 0f, delta: Float? = 0f, grid: BeatClock? = clock,
    ) = DirectorInput(out, inc, outKey, inKey, vOut, vIn, delta, 16_000L, grid)

    @Test
    fun smoothCurveIsEqualPower() {
        for (i in 0..20) {
            val (o, n) = TransitionDesignMath.volume(VolumeMode.SMOOTH, i / 20f, 16_000L, null)
            assertEquals(1f, o * o + n * n, 0.001f)
        }
    }

    @Test
    fun downbeatCutHoldsThenCutsAtBarBoundary() {
        val d = 16_000L
        val before = TransitionDesignMath.volume(VolumeMode.DOWNBEAT_CUT, 7_900f / d, d, clock).first
        val after = TransitionDesignMath.volume(VolumeMode.DOWNBEAT_CUT, 8_020f / d, d, clock).first
        assertEquals(1f, before, 0.01f)
        assertEquals(0f, after, 0.01f)
    }

    @Test
    fun barSteppedRisesInDiscreteSteps() {
        val d = 16_000L
        val a = TransitionDesignMath.volume(VolumeMode.BAR_STEPPED, 2_100f / d, d, clock).second
        val b = TransitionDesignMath.volume(VolumeMode.BAR_STEPPED, 3_900f / d, d, clock).second
        val c = TransitionDesignMath.volume(VolumeMode.BAR_STEPPED, 4_100f / d, d, clock).second
        assertEquals(a, b, 0.01f)
        assertTrue(c > b + 0.05f)
    }

    @Test
    fun filterSweepIsExponentialWithinAudibleRange() {
        assertEquals(20f, TransitionDesignMath.cutoff(20f, 20_000f, 0f), 0.5f)
        assertEquals(20_000f, TransitionDesignMath.cutoff(20f, 20_000f, 1f), 5f)
        assertEquals(632f, TransitionDesignMath.cutoff(20f, 20_000f, 0.5f), 5f)
    }

    @Test
    fun echoDelayIsBeatSynced() {
        val design = TransitionDesign(VolumeMode.SMOOTH, EqMode.NONE, FilterMode.NONE, TimeMode.ECHO_HALF_OUT, bpm = 120f)
        assertEquals(250f, design.delayMs()!!, 0.5f)
        assertNull(design.copy(bpm = null).delayMs())
    }

    @Test
    fun fastTrackGetsQuantizedVolumeAndCenterBassSwap() {
        val plan = AiTransitionDirector.plan(input(out = 128f, inc = 128f))
        assertEquals(VolumeMode.BAR_STEPPED, plan.volume)
        assertEquals(EqMode.CENTER_SWAP, plan.eq)
    }

    @Test
    fun strongRiseUsesDownbeatCut() {
        val plan = AiTransitionDirector.plan(input(out = 126f, inc = 126f, delta = 4f))
        assertEquals(VolumeMode.DOWNBEAT_CUT, plan.volume)
    }

    @Test
    fun slowVocalTrackGetsSmoothCurves() {
        val plan = AiTransitionDirector.plan(input(out = 90f, inc = 92f, vOut = 0.8f))
        assertEquals(VolumeMode.SMOOTH, plan.volume)
        assertEquals(EqMode.SMOOTH_3BAND, plan.eq)
    }

    @Test
    fun keyClashAddsTimeEffectAndFilter() {
        val plan = AiTransitionDirector.plan(input(out = 128f, inc = 128f, outKey = "8A", inKey = "3B"))
        assertTrue(plan.time.echo || plan.time.reverb)
        assertFalse(plan.filter == FilterMode.NONE)
        assertTrue(plan.reasons.isNotEmpty())
    }

    @Test
    fun noGridFallsBackToSmooth() {
        val plan = AiTransitionDirector.plan(input(out = 130f, inc = 130f, grid = null))
        assertEquals(VolumeMode.SMOOTH, plan.volume)
    }

    @Test
    fun camelotCompatibility() {
        assertEquals(true, CamelotKeys.compatible("8A", "9A"))
        assertEquals(true, CamelotKeys.compatible("8A", "8B"))
        assertEquals(false, CamelotKeys.compatible("8A", "3B"))
        assertNull(CamelotKeys.compatible(null, "8A"))
    }

    @Test
    fun adaptiveCurvesArePrecomputedAheadAndReadyAtFrameZero() {
        assertTrue(AdaptiveLookahead.shouldTrigger(3000L))
        assertTrue(AdaptiveLookahead.shouldTrigger(2600L))
        assertFalse(AdaptiveLookahead.shouldTrigger(3001L))
        assertFalse(AdaptiveLookahead.shouldTrigger(0L))

        val bins = 800
        val outEnv = SliceEnvelope(FloatArray(bins) { 0.4f }, FloatArray(bins) { 0.6f }, FloatArray(bins) { 0.3f })
        val inEnv = SliceEnvelope(
            FloatArray(bins) { if (it >= 400) 0.9f else 0.1f }, FloatArray(bins) { if (it >= 100) 0.8f else 0f },
            FloatArray(bins) { 0.5f },
        )
        val planned = AiTransitionDirector.plan(input(out = 128f, inc = 128f))
        val cache = AdaptiveDesignCache()
        // Lookahead: ~3 s before a transition scheduled at 100 000 ms.
        val shaped = AdaptiveCurves.adapt(planned, outEnv, inEnv, 16_000L, 1f)
        cache.put(PrecomputedAdaptive(
            AdaptiveKey("a", "b", 100_000L), shaped, 16_000L, 30_000L, shaped.reasons.drop(planned.reasons.size),
        ))
        // Start: slightly different timing, exact fresh plan.
        val atStart = cache.take("a", "b", 100_080L, 16_050L, 30_000L, planned)
        assertNotNull(atStart)
        assertNotNull(atStart!!.adaptive)
        val plain = TransitionDesignMath.frame(planned, 0.15f, 16_000L).outgoing.volume
        assertTrue(TransitionDesignMath.frame(atStart, 0.15f, 16_000L).outgoing.volume <= plain)
        assertTrue(atStart.reasons.size >= planned.reasons.size)

        // Short notice or mismatched pair: nothing cached, caller falls back to async analysis.
        cache.put(PrecomputedAdaptive(AdaptiveKey("a", "b", 100_000L), shaped, 16_000L, 30_000L, emptyList()))
        assertNull(cache.take("a", "c", 100_000L, 16_000L, 30_000L, planned))
        assertNull(cache.take("a", "b", 104_000L, 16_000L, 30_000L, planned))
    }

    @Test
    fun adaptiveShapeDucksAnchorsAndStaysOffWhenAbsent() {
        val bins = 800 // 16 s at 50 bins/s
        val outEnv = SliceEnvelope(FloatArray(bins) { 0.4f }, FloatArray(bins) { 0.6f }, FloatArray(bins) { 0.3f })
        // Incoming vocal enters at 25% and bass jumps at the bar at 8 s (50%).
        val inLow = FloatArray(bins) { if (it >= 400) 0.9f else 0.1f }
        val inMid = FloatArray(bins) { if (it >= 200) 0.8f else 0.0f }
        val inEnv = SliceEnvelope(inLow, inMid, FloatArray(bins) { 0.5f })
        val base = AiTransitionDirector.plan(input(out = 128f, inc = 128f)).copy(filter = FilterMode.HP_OUT)
        assertNull(base.adaptive)
        val shaped = AdaptiveCurves.adapt(base, outEnv, inEnv, 16_000L, 1f)
        val shape = shaped.adaptive!!
        assertNotNull(shape.duckStart)
        assertEquals(0.5f, shape.bassAnchor!!, 0.01f)
        val plain = TransitionDesignMath.frame(base, 0.3f, 16_000L).outgoing.volume
        val ducked = TransitionDesignMath.frame(shaped, 0.3f, 16_000L).outgoing.volume
        assertTrue(ducked < plain)
        val swapPlain = TransitionDesignMath.frame(base, 0.5f, 16_000L).incoming.bass
        assertTrue(TransitionDesignMath.frame(shaped, 0.5f, 16_000L).incoming.bass != swapPlain ||
            shape.bassAnchor == 0.5f)
    }

    @Test
    fun frameGainsStayWithinUnitRange() {
        val plan = AiTransitionDirector.plan(input(out = 128f, inc = 128f, outKey = "8A", inKey = "3B"))
        for (i in 0..100) {
            val f = TransitionDesignMath.frame(plan, i / 100f, 16_000L)
            assertNotNull(f)
            assertTrue(abs(f.outgoing.volume) <= 1.001f && abs(f.incoming.volume) <= 1.001f)
        }
    }
}
