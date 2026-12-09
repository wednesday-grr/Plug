package com.siw.plug

import com.siw.plug.logic.utils.beatgrid.BeatGridAnalysis
import com.siw.plug.logic.utils.beatgrid.EditableBeatGrid
import com.siw.plug.logic.utils.beatgrid.GridMode
import com.siw.plug.logic.utils.beatgrid.TempoRelation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ManualGridIntegrationTest {
    @Test
    fun editedGridSnapsPhraseMarkersToItsOwnBarLines() {
        val base = BeatGridAnalysis(
            hasRhythm = true, rawBpm = 120.0, bpm = 120.0, tempoRelation = TempoRelation.NATIVE, tempoConfidence = 0.5f,
            barBeats = 4, firstBeatMs = 0.0, firstDownbeatMs = 0.0, downbeatConfidence = 0.5f,
            gridMode = GridMode.UNIFORM, gridResidualMs = 0.0, beatsMs = DoubleArray(0), phraseBeats = 16,
            introEndMs = 15_000.0, outroStartMs = 180_000.0, integratedLufs = null, durationMs = 200_000,
        )
        val edited = EditableBeatGrid(120.0, 1_234.0).toAnalysis(base)
        val bar = 2_000.0
        val downbeat = edited.firstDownbeatMs
        for (marker in listOf(edited.introEndMs, edited.outroStartMs)) {
            assertNotNull(marker)
            assertEquals(0.0, ((marker!! - downbeat) % bar + bar) % bar, 1e-6)
        }
        assertTrue(edited.isManualOverride)
        assertEquals(1.0f, edited.tempoConfidence, 0f)
    }

    @Test
    fun nullPhraseMarkersStayNull() {
        val edited = EditableBeatGrid(128.0, 0.0).toAnalysis(EditableBeatGrid.emptyAnalysis(100_000))
        assertEquals(null, edited.introEndMs)
        assertEquals(null, edited.outroStartMs)
    }
}