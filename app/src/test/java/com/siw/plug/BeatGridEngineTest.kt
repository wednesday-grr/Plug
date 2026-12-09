package com.siw.plug

import android.content.Context
import com.siw.plug.logic.utils.beatgrid.BeatGridNative
import com.siw.plug.logic.utils.beatgrid.BeatGridPostProcessor
import com.siw.plug.logic.utils.beatgrid.GridMode
import com.siw.plug.logic.utils.beatgrid.RawBeatGrid
import com.siw.plug.logic.utils.beatgrid.StreamingMonoResampler
import com.siw.plug.logic.utils.beatgrid.TempoRelation
import com.siw.plug.logic.utils.beatgrid.store.BeatGridDatabase
import com.siw.plug.logic.utils.beatgrid.store.BeatGridEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import kotlin.math.abs
import kotlin.math.sin

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [29])
class BeatGridEngineTest {

    private fun raw(
        bpm: Double,
        beatCount: Int = 128,
        jitterMs: (Int) -> Double = { 0.0 },
        warp: (Int) -> Double = { 0.0 },
        phase: Int = 0,
    ): RawBeatGrid {
        val period = 60_000.0 / bpm
        val beats = DoubleArray(beatCount) { 500.0 + it * period + jitterMs(it) + warp(it) }
        return RawBeatGrid(
            hasRhythm = true, bpm = bpm, tempoConfidence = 0.9, downbeatPhase = phase,
            downbeatConfidence = 0.8, firstBeatMs = beats[0], firstDownbeatMs = beats[phase],
            integratedLufs = -12.0, durationMs = beats.last() + 2000.0, introEndMs = beats[beatCount / 4],
            outroStartMs = beats[beatCount * 3 / 4], phraseBeats = 32, gridResidualMs = 0.0,
            candidates = emptyList(), beatsMs = beats,
        )
    }

    @Test fun nativeTempoInRangeIsUntouched() {
        val result = BeatGridPostProcessor.process(raw(128.0))
        assertEquals(TempoRelation.NATIVE, result.tempoRelation)
        assertEquals(128.0, result.bpm, 0.005)
        assertEquals(4, result.barBeats)
        assertEquals(128, result.beatsMs.size)
    }

    @Test fun slowTempoIsDoubledAndSubdivided() {
        val result = BeatGridPostProcessor.process(raw(70.0, beatCount = 64))
        assertEquals(TempoRelation.DOUBLED, result.tempoRelation)
        assertEquals(70.0, result.rawBpm, 0.005)
        assertEquals(140.0, result.bpm, 0.01)
        assertEquals(8, result.barBeats)
        assertEquals(127, result.beatsMs.size)
        assertEquals(60_000.0 / 140.0, result.beatsMs[1] - result.beatsMs[0], 0.01)
        assertEquals(listOf(70.0, 140.0, 280.0), result.equivalentBpms)
    }

    @Test fun fastTempoIsHalvedAndKeepsDownbeat() {
        val result = BeatGridPostProcessor.process(raw(180.0, beatCount = 128, phase = 1))
        assertEquals(TempoRelation.HALVED, result.tempoRelation)
        assertEquals(90.0, result.bpm, 0.01)
        assertEquals(2, result.barBeats)
        assertEquals(64, result.beatsMs.size)
        assertTrue(result.beatsMs.any { abs(it - result.firstDownbeatMs) < 0.001 })
    }

    @Test fun foldedTempoAlwaysWithinStandardRange() {
        for (bpm in listOf(55.0, 70.0, 79.9, 80.0, 100.0, 159.9, 160.0, 174.0, 210.0)) {
            val result = BeatGridPostProcessor.process(raw(bpm, beatCount = 64))
            assertTrue("bpm ${result.bpm} for $bpm", result.bpm >= 79.9 && result.bpm <= 160.1)
        }
    }

    @Test fun jitteryElectronicTrackSnapsToUniformGrid() {
        val result = BeatGridPostProcessor.process(raw(124.0, jitterMs = { if (it % 2 == 0) 4.0 else -4.0 }))
        assertEquals(GridMode.UNIFORM, result.gridMode)
        assertEquals(124.0, result.bpm, 0.01)
        val steps = result.beatsMs.toList().zipWithNext { a, b -> b - a }
        assertTrue(steps.all { abs(it - steps[0]) < 1e-6 })
    }

    @Test fun driftingLiveTrackUsesAdaptiveGridAndFollowsDrift() {
        val result = BeatGridPostProcessor.process(raw(120.0, warp = { 0.05 * it * it }))
        assertEquals(GridMode.ADAPTIVE, result.gridMode)
        val early = result.beatsMs[11] - result.beatsMs[10]
        val late = result.beatsMs[121] - result.beatsMs[120]
        assertTrue("late interval should exceed early interval", late > early + 5.0)
    }

    @Test fun phraseMarkersSnapToGridBeats() {
        val input = raw(128.0)
        val result = BeatGridPostProcessor.process(input)
        for (marker in listOfNotNull(result.introEndMs, result.outroStartMs)) {
            assertTrue(result.beatsMs.any { abs(it - marker) < 0.001 })
        }
    }

    @Test fun silentTrackYieldsNoGrid() {
        val none = RawBeatGrid(false, 0.0, 0.0, 0, 0.0, 0.0, 0.0, null, 1000.0, null, null, 16, 0.0, emptyList(), DoubleArray(0))
        val result = BeatGridPostProcessor.process(none)
        assertTrue(!result.hasRhythm)
        assertNull(result.toAutomixBeatGrid())
    }

    @Test fun convertsToAutomixBeatGridWithDownbeats() {
        val grid = BeatGridPostProcessor.process(raw(128.0, phase = 2)).toAutomixBeatGrid()
        assertNotNull(grid)
        val downbeats = grid!!.positions.filter { it.isDownbeat }.map { it.beatIndex }
        assertEquals(listOf(2L, 6L, 10L), downbeats.take(3))
        assertEquals(4, grid.beatsPerBar)
        assertEquals(60_000.0 / 128.0, grid.nominalPeriodMs!!, 0.01)
    }

    @Test fun parsesNativeResultLayout() {
        val header = DoubleArray(16)
        header[0] = 1.0; header[1] = 1.0; header[2] = 128.0; header[3] = 0.9; header[4] = 2.0
        header[8] = -9.5; header[9] = 60_000.0; header[10] = -1.0; header[11] = 50_000.0
        header[12] = 32.0; header[14] = 1.0; header[15] = 3.0
        val values = header + doubleArrayOf(64.0, 0.3) + doubleArrayOf(100.0, 568.75, 1037.5)
        val parsed = BeatGridNative.parse(values)
        assertEquals(128.0, parsed.bpm, 0.0)
        assertEquals(-9.5, parsed.integratedLufs!!, 0.0)
        assertNull(parsed.introEndMs)
        assertEquals(50_000.0, parsed.outroStartMs!!, 0.0)
        assertEquals(1, parsed.candidates.size)
        assertArrayEquals(doubleArrayOf(100.0, 568.75, 1037.5), parsed.beatsMs, 0.0)
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsInconsistentNativeResult() {
        BeatGridNative.parse(DoubleArray(16).also { it[15] = 5.0 })
    }

    @Test fun resamplerPreservesToneEnergyWhenDecimating() {
        val sourceRate = 48_000
        val resampler = StreamingMonoResampler(sourceRate, 44_100)
        val out = ArrayList<Float>()
        val input = FloatArray(sourceRate) { sin(2.0 * Math.PI * 1000.0 * it / sourceRate).toFloat() }
        for (sample in input) resampler.push(sample) { out += it }
        assertTrue("expected ~44100 samples, got ${out.size}", abs(out.size - 44_100) <= 4)
        val rms = kotlin.math.sqrt(out.drop(2000).map { it * it }.average())
        assertEquals(1.0 / kotlin.math.sqrt(2.0), rms, 0.03)
    }

    @Test fun roomRoundTripKeepsBeatsAndInvalidatesOnHashOrVersionChange() = runBlocking {
        val context = org.robolectric.RuntimeEnvironment.getApplication() as Context
        val db = BeatGridDatabase.inMemory(context)
        try {
            val dao = db.dao()
            val analysis = BeatGridPostProcessor.process(raw(70.0, beatCount = 64))
            dao.upsert(BeatGridEntity.from("42", "hash-a", analysis, 1L))
            val version = BeatGridPostProcessor.ANALYZER_VERSION

            val hit = dao.findValid("42", "hash-a", version)!!.toAnalysis()
            assertArrayEquals(analysis.beatsMs, hit.beatsMs, 0.0)
            assertEquals(TempoRelation.DOUBLED, hit.tempoRelation)
            assertEquals(analysis.introEndMs, hit.introEndMs)
            assertNull(dao.findValid("42", "hash-b", version))
            assertNull(dao.findValid("42", "hash-a", version + 1))
            assertEquals("42", dao.findByHash("hash-a", version)!!.audioId)
        } finally {
            db.close()
        }
    }
}
