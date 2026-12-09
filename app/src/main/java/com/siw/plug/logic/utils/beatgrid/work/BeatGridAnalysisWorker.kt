package com.siw.plug.logic.utils.beatgrid.work

import android.content.ContentUris
import android.content.Context
import android.media.AudioManager
import android.net.Uri
import android.os.PowerManager
import android.provider.MediaStore
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.siw.plug.logic.utils.beatgrid.store.BeatGridRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

/**
 * Scans MediaStore and fills the beat-grid cache for tracks that have none. Cooperative by design:
 * it stops while anything is playing (so decoding never competes with the audio thread) or while
 * Battery Saver is on, and resumes on the next run. Already-cached tracks cost one fingerprint read.
 * The cache key is the MediaStore `_ID` as a string.
 */
class BeatGridAnalysisWorker(
    context: Context,
    params: WorkerParameters,
) : CoroutineWorker(context, params) {

    override suspend fun doWork(): Result {
        val repository = BeatGridRepository(applicationContext)
        if (!repository.canAnalyze) return Result.success()

        val tracks = try {
            queryTracks()
        } catch (_: SecurityException) {
            return Result.success()
        }

        var analyzed = 0
        var failed = 0
        for (track in tracks) {
            currentCoroutineContext().ensureActive()
            if (shouldYield()) return Result.retry()
            try {
                val didWork = withContext(Dispatchers.Default) {
                    Thread.currentThread().priority = Thread.MIN_PRIORITY
                    if (repository.isCached(track.audioId, track.uri)) {
                        false
                    } else {
                        repository.getOrAnalyze(track.audioId, track.uri)
                        true
                    }
                }
                if (didWork) {
                    analyzed++
                    delay(PAUSE_BETWEEN_TRACKS_MS)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failed++
            }
        }
        return Result.success(workDataOf(KEY_ANALYZED to analyzed, KEY_FAILED to failed))
    }

    private fun shouldYield(): Boolean {
        val audio = applicationContext.getSystemService(AudioManager::class.java)
        val power = applicationContext.getSystemService(PowerManager::class.java)
        return audio.isMusicActive || power.isPowerSaveMode
    }

    private class Track(val audioId: String, val uri: Uri)

    private fun queryTracks(): List<Track> {
        val collection = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val out = ArrayList<Track>()
        applicationContext.contentResolver.query(
            collection,
            arrayOf(MediaStore.Audio.Media._ID),
            "${MediaStore.Audio.Media.IS_MUSIC} != 0",
            null,
            "${MediaStore.Audio.Media.DATE_ADDED} DESC",
        )?.use { cursor ->
            val idColumn = cursor.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            while (cursor.moveToNext()) {
                val id = cursor.getLong(idColumn)
                out += Track(id.toString(), ContentUris.withAppendedId(collection, id))
            }
        }
        return out
    }

    companion object {
        const val UNIQUE_PERIODIC = "beatgrid_library_scan"
        const val UNIQUE_NOW = "beatgrid_library_scan_now"
        const val KEY_ANALYZED = "analyzed"
        const val KEY_FAILED = "failed"
        private const val PAUSE_BETWEEN_TRACKS_MS = 250L

        private fun constraints() = Constraints.Builder()
            .setRequiresBatteryNotLow(true)
            .setRequiresStorageNotLow(true)
            .build()

        /** Daily background scan; safe to call on every app start. */
        fun schedule(context: Context) {
            val request = PeriodicWorkRequestBuilder<BeatGridAnalysisWorker>(1, TimeUnit.DAYS)
                .setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniquePeriodicWork(UNIQUE_PERIODIC, ExistingPeriodicWorkPolicy.KEEP, request)
        }

        /** Starts a scan promptly (still constraint-gated); a scan already queued is kept. */
        fun scanNow(context: Context) {
            val request = OneTimeWorkRequestBuilder<BeatGridAnalysisWorker>()
                .setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 5, TimeUnit.MINUTES)
                .build()
            WorkManager.getInstance(context)
                .enqueueUniqueWork(UNIQUE_NOW, ExistingWorkPolicy.KEEP, request)
        }

        fun cancel(context: Context) {
            val manager = WorkManager.getInstance(context)
            manager.cancelUniqueWork(UNIQUE_PERIODIC)
            manager.cancelUniqueWork(UNIQUE_NOW)
        }
    }
}
