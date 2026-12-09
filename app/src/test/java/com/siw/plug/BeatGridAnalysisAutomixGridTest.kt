package com.siw.plug

import com.siw.plug.logic.utils.beatgrid.BeatGridAnalysis
import com.siw.plug.logic.utils.beatgrid.GridMode
import com.siw.plug.logic.utils.beatgrid.TempoRelation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatGridAnalysisAutomixGridTest {
    private fun analysis(
        hasRhythm: Boolean = true,
        bpm: Double = 120.0,
        confidence: Float = 0.9f,
        beats: DoubleArray = DoubleArray(16) { 250.0 + it * 500.0 },
        downbeatMs: Double = 250.0 + 2 * 500.0,
        barBeats: Int = 4,
    ) = BeatGridAnalysis(
        hasRhythm = hasRhythm, rawBpm = bpm, bpm = bpm, tempoRelation = TempoRelation.NATIVE,
        tempoConfidence = confidence, barBeats = barBeats, firstBeatMs = beats.firstOrNull() ?: 0.0,
        firstDownbeatMs = downbeatMs, downbeatConfidence = 0.5f, gridMode = GridMode.UNIFORM,
        gridResidualMs = 0.0, beatsMs = beats, phraseBeats = 16, introEndMs = null,
        outroStartMs = null, integratedLufs = -14.0, durationMs = 10_000,
    )

    @Test
    fun mapsPeriodPhaseAndConfidence() {
        val grid = analysis().toAutomixBeatGrid()!!
        assertEquals(500.0, grid.nominalPeriodMs!!, 1e-9)
        assertEquals(250.0, grid.phaseOffsetMs!!, 1e-9)
        assertEquals(0.9f, grid.confidence.value, 1e-6f)
        assertEquals(4, grid.beatsPerBar)
        assertEquals(16, grid.positions.size)
        assertEquals(250.0, grid.positions.first().timeMs, 1e-9)
    }

    @Test
    fun marksDownbeatsEveryBarFromTheDownbeatIndex() {
        val downbeats = analysis().toAutomixBeatGrid()!!.positions.filter { it.isDownbeat }.map { it.beatIndex }
        assertEquals(listOf(2L, 6L, 10L, 14L), downbeats)
    }

    @Test
    fun clampsConfidenceIntoValidRange() {
        assertEquals(1f, analysis(confidence = 1.7f).toAutomixBeatGrid()!!.confidence.value, 0f)
        assertEquals(0f, analysis(confidence = -0.2f).toAutomixBeatGrid()!!.confidence.value, 0f)
    }

    @Test
    fun lowConfidenceGridIsStillProducedForThresholdToDecide() {
        val grid = analysis(confidence = 0.32f).toAutomixBeatGrid()
        assertNotNull(grid)
        assertTrue(grid!!.confidence.value >= 0.30f)
    }

    @Test
    fun returnsNullWithoutRhythmOrEnoughBeats() {
        assertNull(analysis(hasRhythm = false).toAutomixBeatGrid())
        assertNull(analysis(beats = doubleArrayOf(100.0)).toAutomixBeatGrid())
    }
}
