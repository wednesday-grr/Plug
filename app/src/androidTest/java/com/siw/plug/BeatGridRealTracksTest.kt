package com.siw.plug

import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Debug
import android.util.Log
import androidx.media3.common.MediaItem
import androidx.test.platform.app.InstrumentationRegistry
import com.siw.plug.logic.utils.beatgrid.store.BeatGridDatabase
import com.siw.plug.logic.utils.beatgrid.store.BeatGridMemoryStore
import com.siw.plug.logic.utils.beatgrid.store.BeatGridRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Analyses real tracks staged in `<externalFilesDir>/real`; results go to logcat tag RealTracks. */
class BeatGridRealTracksTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun peakRssKb(): Long =
        File("/proc/self/status").readLines().first { it.startsWith("VmHWM") }.filter { it.isDigit() }.toLong()

    private fun rssKb(): Long =
        File("/proc/self/status").readLines().first { it.startsWith("VmRSS") }.filter { it.isDigit() }.toLong()

    @Test
    fun analyzeRealTracks() = runBlocking {
        val dir = listOf(File(context.filesDir, "real"), File(context.getExternalFilesDir(null), "real"))
            .first { it.listFiles()?.isNotEmpty() == true }
        val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.name }.orEmpty()
        assertTrue("No tracks in $dir", files.isNotEmpty())
        val repo = BeatGridRepository(context, BeatGridDatabase.get(context).dao())
        for (file in files) {
            val uri = Uri.fromFile(file)
            val id = "real:" + file.name
            val durationMs = MediaMetadataRetriever().run {
                setDataSource(file.absolutePath)
                val d = extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)!!.toLong()
                release(); d
            }
            val rssBefore = rssKb()
            val startNs = System.nanoTime()
            val analysis = repo.getOrAnalyze(id, uri)
            val elapsedMs = (System.nanoTime() - startNs) / 1e6
            val rssAfter = rssKb()
            val peak = peakRssKb()
            val nativeMb = Debug.getNativeHeapAllocatedSize() / 1048576.0
            val startCached = System.nanoTime()
            val again = repo.getOrAnalyze(id, uri)
            val cachedMs = (System.nanoTime() - startCached) / 1e6
            assertEquals(analysis.bpm, again.bpm, 0.0)

            val item = MediaItem.Builder().setMediaId(id).setUri(uri).build()
            BeatGridMemoryStore.put(item, again)
            val grid = BeatGridMemoryStore.gridFor(item)
            assertNotNull("store must expose a grid for ${file.name}", grid)

            Log.i(
                "RealTracks",
                "RESULT file=${file.name} durMs=$durationMs bpm=${analysis.bpm} rawBpm=${analysis.rawBpm} " +
                    "rel=${analysis.tempoRelation} firstBeatMs=${analysis.firstBeatMs} " +
                    "firstDownbeatMs=${analysis.firstDownbeatMs} beats=${analysis.beatsMs.size} " +
                    "lufs=${analysis.integratedLufs} intro=${analysis.introEndMs} outro=${analysis.outroStartMs} " +
                    "analysisMs=${"%.0f".format(elapsedMs)} realtimeX=${"%.1f".format(durationMs / elapsedMs)} " +
                    "rssDeltaMb=${"%.1f".format((rssAfter - rssBefore) / 1024.0)} peakRssMb=${"%.1f".format(peak / 1024.0)} " +
                    "nativeHeapMb=${"%.1f".format(nativeMb)} cacheHitMs=${"%.1f".format(cachedMs)} " +
                    "automixGrid=${grid!!.second}",
            )
        }
    }
}
