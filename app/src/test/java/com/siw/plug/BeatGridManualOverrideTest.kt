package com.siw.plug

import android.content.Context
import com.siw.plug.logic.utils.beatgrid.EditableBeatGrid
import com.siw.plug.logic.utils.beatgrid.store.BeatGridDatabase
import com.siw.plug.logic.utils.beatgrid.store.BeatGridEntity
import com.siw.plug.logic.utils.beatgrid.BeatGridPostProcessor
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class, sdk = [29])
class BeatGridManualOverrideTest {
    private val version = BeatGridPostProcessor.ANALYZER_VERSION

    private fun analysis(bpm: Double, manual: Boolean) =
        EditableBeatGrid(bpm, 0.0).toAnalysis(EditableBeatGrid.emptyAnalysis(60_000)).let {
            if (manual) it else com.siw.plug.logic.utils.beatgrid.BeatGridAnalysis(
                it.hasRhythm, it.rawBpm, it.bpm, it.tempoRelation, 0.7f, it.barBeats, it.firstBeatMs,
                it.firstDownbeatMs, 0.5f, it.gridMode, 5.0, it.beatsMs, it.phraseBeats, null, null, null,
                it.durationMs,
            )
        }

    @Test
    fun automaticAnalysisNeverOverwritesAManualGrid() = runBlocking {
        val db = BeatGridDatabase.inMemory(org.robolectric.RuntimeEnvironment.getApplication() as Context)
        try {
            val dao = db.dao()
            dao.upsert(BeatGridEntity.from("7", "hash", analysis(128.0, manual = true), 1L))

            val kept = dao.saveAutomatic(BeatGridEntity.from("7", "hash2", analysis(90.0, manual = false), 2L))
            assertTrue(kept.isManualOverride)
            val stored = dao.find("7")!!
            assertTrue(stored.isManualOverride)
            assertEquals(128.0, stored.bpm, 1e-9)
            assertEquals(1.0f, stored.tempoConfidence, 0f)
            assertEquals("hash", stored.fileHash)
        } finally {
            db.close()
        }
    }

    @Test
    fun automaticResultsAreStoredWhenNoManualRowExists() = runBlocking {
        val db = BeatGridDatabase.inMemory(org.robolectric.RuntimeEnvironment.getApplication() as Context)
        try {
            val dao = db.dao()
            dao.saveAutomatic(BeatGridEntity.from("8", "h", analysis(100.0, manual = false), 1L))
            assertFalse(dao.find("8")!!.isManualOverride)
            assertNull(dao.findManual("8"))
            dao.saveAutomatic(BeatGridEntity.from("8", "h", analysis(110.0, manual = false), 2L))
            assertEquals(110.0, dao.find("8")!!.bpm, 1e-9)
        } finally {
            db.close()
        }
    }

    @Test
    fun manualRowsAreNotClonedToOtherAudioIds() = runBlocking {
        val db = BeatGridDatabase.inMemory(org.robolectric.RuntimeEnvironment.getApplication() as Context)
        try {
            val dao = db.dao()
            dao.upsert(BeatGridEntity.from("9", "same", analysis(128.0, manual = true), 1L))
            assertNull(dao.findByHash("same", version))
            assertEquals(128.0, dao.findManual("9")!!.toAnalysis().bpm, 1e-9)
        } finally {
            db.close()
        }
    }
}
