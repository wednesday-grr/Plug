package com.siw.plug

import com.siw.plug.logic.utils.automix.AnalysisQueueOrder
import com.siw.plug.logic.utils.automix.BeatPhaseAligner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AnalysisQueueOrderTest {
    private val sequential = { i: Int -> i + 1 }

    @Test
    fun currentTrackIsAnalysedBeforeUpcomingTracks() {
        assertEquals(listOf(2, 3, 4, 5), AnalysisQueueOrder.indices(2, 6, false, sequential))
    }

    @Test
    fun onlyTheCurrentTrackIsQueuedOnTheLastTrack() {
        assertEquals(listOf(5), AnalysisQueueOrder.indices(5, 6, false, sequential))
    }

    @Test
    fun repeatOneQueuesOnlyTheCurrentTrack() {
        assertEquals(listOf(1), AnalysisQueueOrder.indices(1, 4, true, sequential))
    }

    @Test
    fun shuffleOrderIsFollowedAndWrapAroundTerminates() {
        val shuffled = mapOf(0 to 2, 2 to 1, 1 to 3, 3 to 0)
        assertEquals(listOf(1, 3, 0, 2), AnalysisQueueOrder.indices(1, 4, false) { shuffled[it] ?: -1 })
    }

    @Test
    fun emptyOrInvalidCurrentIndexYieldsNothing() {
        assertEquals(emptyList<Int>(), AnalysisQueueOrder.indices(-1, 0, false, sequential))
        assertEquals(emptyList<Int>(), AnalysisQueueOrder.indices(-1, 3, false, sequential))
    }
}

class BeatGridHonestyTest {
    private fun transients(periodMs: Double, offsetMs: Double, count: Int) =
        List(count) { ((offsetMs + it * periodMs) * 1000).toLong() }

    @Test
    fun regularTransientsProduceConfidentGridAtTheirPhase() {
        val grid = BeatPhaseAligner.estimate(120f, transients(500.0, 120.0, 16))
        assertNotNull(grid)
        assertEquals(120.0, grid!!.phaseOffsetMs, 1.0)
        assertEquals(1f, grid.confidence, 0.01f)
    }

    @Test
    fun irregularTransientsDoNotReachTheMinimumConfidence() {
        val irregular = listOf(0L, 130_000L, 410_000L, 520_000L, 900_000L, 1_180_000L, 1_500_000L, 1_640_000L,
            2_100_000L, 2_260_000L)
        val grid = BeatPhaseAligner.estimate(120f, irregular)
        assertNotNull(grid)
        assert(grid!!.confidence < BeatPhaseAligner.DEFAULT_MINIMUM_CONFIDENCE)
    }

    @Test
    fun missingTempoOrTooFewTransientsGiveNoGrid() {
        assertNull(BeatPhaseAligner.estimate(null as Float?, transients(500.0, 0.0, 16)))
        assertNull(BeatPhaseAligner.estimate(120f, transients(500.0, 0.0, 3)))
    }

    @Test
    fun lowConfidenceGridIsNeverAligned() {
        val weak = BeatPhaseAligner.Grid(500.0, 0.0, 0.3f)
        val strong = BeatPhaseAligner.Grid(500.0, 0.0, 0.95f)
        assertNull(BeatPhaseAligner.align(120f, 120f, weak, strong, 1000.0, 0.0))
        assertNull(BeatPhaseAligner.align(120f, 120f, null, strong, 1000.0, 0.0))
    }

    @Test
    fun alignmentAgreesWithBothGridPhases() {
        val outgoing = BeatPhaseAligner.Grid(500.0, 100.0, 0.95f)
        val incoming = BeatPhaseAligner.Grid(500.0, 300.0, 0.95f)
        val alignment = BeatPhaseAligner.align(120f, 120f, outgoing, incoming, 1000.0, 1000.0)!!
        // Next outgoing beat in 100 ms; next incoming beat in 300 ms, so the incoming deck starts 300 ms
        // after its beat would otherwise land: delay = (100 - 300) mod 500.
        assertEquals(300.0, alignment.startDelayMs, 1e-6)
        assertEquals(1f, alignment.incomingSpeed, 1e-6f)
    }
}
