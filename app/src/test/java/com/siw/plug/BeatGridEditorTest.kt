package com.siw.plug

import com.siw.plug.logic.utils.automix.BeatGridConfidenceSetting
import com.siw.plug.logic.utils.automix.BeatPhaseAligner
import com.siw.plug.logic.utils.automix.EffectDecisionReason
import com.siw.plug.logic.utils.automix.TransitionExplanationEngine
import com.siw.plug.logic.utils.beatgrid.EditableBeatGrid
import com.siw.plug.logic.utils.beatgrid.TapTempo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BeatGridEditorTest {
    @Test
    fun bpmControlsAdjustAndOctaveShift() {
        val grid = EditableBeatGrid(120.0, 100.0)
        assertEquals(120.05, grid.adjustBpm(0.05).bpm, 1e-9)
        assertEquals(119.95, grid.adjustBpm(-0.05).bpm, 1e-9)
        assertEquals(240.0, grid.doubled().bpm, 1e-9)
        assertEquals(60.0, grid.halved().bpm, 1e-9)
        assertEquals(EditableBeatGrid.MAX_BPM, EditableBeatGrid(250.0, 0.0).doubled().bpm, 1e-9)
        assertEquals(100.0, grid.doubled().firstBeatMs, 1e-9)
    }

    @Test
    fun offsetNudgeAndSetFirstBeat() {
        val grid = EditableBeatGrid(120.0, 100.0)
        assertEquals(110.0, grid.nudge(10.0).firstBeatMs, 1e-9)
        assertEquals(90.0, grid.nudge(-10.0).firstBeatMs, 1e-9)
        assertEquals(4321.0, grid.setFirstBeat(4321.0).firstBeatMs, 1e-9)
    }

    @Test
    fun downbeatsLandEveryFourBeatsAndGridExtendsBackwards() {
        val grid = EditableBeatGrid(120.0, 1000.0)
        val beats = grid.beatsBetween(0.0, 4000.0)
        assertEquals(listOf(0.0, 500.0, 1000.0, 1500.0, 2000.0, 2500.0, 3000.0, 3500.0, 4000.0), beats.map { it.timeMs })
        val downbeats = beats.filter { it.isDownbeat }.map { it.timeMs }
        assertEquals(listOf(1000.0, 3000.0), downbeats)
        assertTrue(beats.first { it.timeMs == 1000.0 }.isDownbeat)
        assertFalse(beats.first { it.timeMs == 1500.0 }.isDownbeat)
    }

    @Test
    fun manualAnalysisIsFullConfidenceUniformAndAnchored() {
        val base = EditableBeatGrid.emptyAnalysis(10_000)
        val analysis = EditableBeatGrid(120.0, 1250.0).toAnalysis(base)
        assertTrue(analysis.isManualOverride)
        assertEquals(1.0f, analysis.tempoConfidence, 0f)
        assertEquals(250.0, analysis.firstBeatMs, 1e-9)
        assertEquals(250.0, analysis.beatsMs.first(), 1e-9)
        assertEquals(1250.0, analysis.firstDownbeatMs, 1e-9)
        assertEquals(1.0f, analysis.toAutomixBeatGrid()!!.confidence.value, 0f)
        assertTrue(analysis.beatsMs.last() <= 10_000.0)
    }

    @Test
    fun tapTempoAveragesAndResetsAfterPause() {
        val tap = TapTempo(resetAfterMs = 2000)
        assertNull(tap.tap(0))
        assertEquals(120.0, tap.tap(500)!!, 1e-9)
        assertEquals(120.0, tap.tap(1000)!!, 1e-9)
        assertNull(tap.tap(10_000))
    }

    @Test
    fun confidenceSettingClampsAndFormats() {
        assertEquals(0.30f, BeatGridConfidenceSetting.DEFAULT, 0f)
        assertEquals(0.10f, BeatGridConfidenceSetting.fromPercent(0), 0f)
        assertEquals(0.95f, BeatGridConfidenceSetting.fromPercent(500), 0f)
        assertEquals("0.35", BeatGridConfidenceSetting.format(35))
    }

    @Test
    fun explanationUsesTheConfiguredThreshold() {
        val grid = BeatPhaseAligner.Grid(500.0, 0.0, 0.5f)
        val strict = TransitionExplanationEngine.explainBeatmatch(false, 120f, 120f, grid, grid, null, 0.6f)
        assertEquals(EffectDecisionReason.BEAT_GRID_LOW_CONFIDENCE, strict.reasons.single())
        assertEquals(0.6f, strict.beatmatchEvidence!!.minimumGridConfidence, 0f)
        val lenient = TransitionExplanationEngine.explainBeatmatch(false, 120f, 120f, grid, grid, null, 0.3f)
        assertFalse(lenient.reasons.contains(EffectDecisionReason.BEAT_GRID_LOW_CONFIDENCE))
    }
}
