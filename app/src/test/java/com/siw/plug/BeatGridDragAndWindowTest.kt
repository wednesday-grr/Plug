package com.siw.plug

import com.siw.plug.logic.utils.beatgrid.DragOffsetAccumulator
import com.siw.plug.logic.utils.beatgrid.WaveformPeaks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatGridDragAndWindowTest {
    @Test
    fun accumulatorCarriesSubMillisecondRemainder() {
        val acc = DragOffsetAccumulator()
        var total = 0.0
        repeat(10) { total += acc.add(1f, 0.35f) }
        assertEquals(3.0, total, 0.0)
    }

    @Test
    fun accumulatorResetDropsRemainder() {
        val acc = DragOffsetAccumulator()
        acc.add(1f, 0.6f)
        acc.reset()
        assertEquals(0.0, acc.add(1f, 0.6f), 0.0)
    }

    @Test
    fun windowReloadsNearEdges() {
        val w = WaveformPeaks(FloatArray(50 * 30) { 0.5f }, 0L)
        assertFalse(w.needsReload(15_000, 200_000, 6000))
        assertTrue(w.needsReload(28_000, 200_000, 6000))
    }
}
