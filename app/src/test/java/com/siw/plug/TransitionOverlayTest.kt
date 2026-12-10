package com.siw.plug

import com.siw.plug.logic.utils.automix.AutomationCurves
import com.siw.plug.logic.utils.automix.TransitionOverlayMath
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TransitionOverlayTest {
    @Test
    fun barsRoundTransitionLengthAtOutgoingTempo() {
        // 120 bpm => one bar is 2 s
        assertEquals(4, TransitionOverlayMath.bars(8_000, 120f))
        assertEquals(8, TransitionOverlayMath.bars(16_000, 120f))
        assertEquals(1, TransitionOverlayMath.bars(500, 120f))
        assertEquals(0, TransitionOverlayMath.bars(8_000, null))
    }

    @Test
    fun bassSwapStepsAtMidpoint() {
        val early = AutomationCurves.levels(listOf("bass_swap"), 0.4f)
        val late = AutomationCurves.levels(listOf("bass_swap"), 0.6f)
        assertEquals(1f, early.bassOut, 0f)
        assertEquals(0f, late.bassOut, 0f)
        assertEquals(1f, late.bassIn, 0f)
    }

    @Test
    fun plainFadeIsComplementary() {
        val levels = AutomationCurves.levels(emptyList(), 0.25f)
        assertEquals(1f, levels.highsOut + levels.highsIn, 1e-6f)
        assertTrue(levels.midsOut > levels.midsIn)
    }
}
