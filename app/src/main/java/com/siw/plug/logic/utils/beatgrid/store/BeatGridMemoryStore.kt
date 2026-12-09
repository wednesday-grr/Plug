package com.siw.plug.logic.utils.beatgrid.store

import android.content.Context
import android.util.Log
import androidx.media3.common.MediaItem
import com.siw.plug.logic.utils.automix.BeatPhaseAligner
import com.siw.plug.logic.utils.beatgrid.BeatGridAnalysis
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

/**
 * Lock-free, in-memory view of beat grids for tracks about to play, so the playback thread never
 * touches Room. [prefetch] fills it from the Room cache (analysing once if missing) on a background
 * thread; [gridFor] is a plain map read.
 */
object BeatGridMemoryStore {
    private const val TAG = "BeatGridStore"
    private const val MAX_ENTRIES = 16

    private val grids = ConcurrentHashMap<String, BeatGridAnalysis>()
    private val inFlight = ConcurrentHashMap.newKeySet<String>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private fun keyOf(item: MediaItem) = item.localConfiguration?.uri?.toString()

    fun analysisFor(item: MediaItem): BeatGridAnalysis? = keyOf(item)?.let(grids::get)

    fun analysisFor(uri: android.net.Uri): BeatGridAnalysis? = grids[uri.toString()]

    /** Publishes [analysis] for [uri] immediately, e.g. right after a manual edit is saved. */
    fun put(uri: android.net.Uri, analysis: BeatGridAnalysis) {
        val key = uri.toString()
        if (!grids.containsKey(key) && grids.size >= MAX_ENTRIES) grids.entries.firstOrNull { !it.value.isManualOverride }?.let { grids.remove(it.key) }
        grids[key] = analysis
    }

    /** Grid in the shape [com.siw.plug.logic.utils.automix.AutomixPlayer] already consumes. */
    fun gridFor(item: MediaItem): Pair<Float, BeatPhaseAligner.Grid>? {
        val analysis = analysisFor(item)?.takeIf { it.hasRhythm && it.bpm > 0.0 } ?: return null
        val bpm = analysis.bpm.toFloat()
        val period = 60_000.0 / bpm
        val phase = ((analysis.firstBeatMs % period) + period) % period
        return bpm to BeatPhaseAligner.Grid(period, phase, analysis.tempoConfidence.coerceIn(0f, 1f))
    }

    fun put(item: MediaItem, analysis: BeatGridAnalysis) {
        val uri = item.localConfiguration?.uri ?: return
        put(uri, analysis)
    }

    fun prefetch(context: Context, item: MediaItem) {
        val uri = item.localConfiguration?.uri ?: return
        val key = uri.toString()
        if (grids.containsKey(key) || !inFlight.add(key)) return
        val app = context.applicationContext
        scope.launch {
            try {
                val repository = BeatGridRepository(app)
                if (!repository.canAnalyze) return@launch
                put(item, repository.getOrAnalyze(item.mediaId, uri))
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Beat grid unavailable for ${item.mediaId}", e)
            } finally {
                inFlight.remove(key)
            }
        }
    }
}
