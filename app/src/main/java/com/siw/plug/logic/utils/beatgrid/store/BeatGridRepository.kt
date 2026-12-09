package com.siw.plug.logic.utils.beatgrid.store

import android.content.Context
import android.net.Uri
import com.siw.plug.logic.utils.beatgrid.BeatGridAnalysis
import com.siw.plug.logic.utils.beatgrid.BeatGridAnalyzer
import com.siw.plug.logic.utils.beatgrid.BeatGridPostProcessor
import com.siw.plug.logic.utils.beatgrid.asManualOverride
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.security.MessageDigest

/** Cache-first access to beat grids: a track is analysed once per file content and algorithm version. */
class BeatGridRepository(
    private val context: Context,
    private val dao: BeatGridDao = BeatGridDatabase.get(context).dao(),
    private val analyzer: BeatGridAnalyzer = BeatGridAnalyzer(context),
    private val clock: () -> Long = System::currentTimeMillis,
) {
    val canAnalyze: Boolean get() = analyzer.isAvailable

    suspend fun cached(audioId: String, uri: Uri): BeatGridAnalysis? {
        dao.findManual(audioId)?.let { return it.toAnalysis() }
        val hash = fingerprint(uri)
        return dao.findValid(audioId, hash, BeatGridPostProcessor.ANALYZER_VERSION)?.toAnalysis()
    }

    suspend fun isCached(audioId: String, uri: Uri): Boolean = cached(audioId, uri) != null

    suspend fun getOrAnalyze(audioId: String, uri: Uri): BeatGridAnalysis {
        dao.findManual(audioId)?.let { return it.toAnalysis() }
        val hash = fingerprint(uri)
        val version = BeatGridPostProcessor.ANALYZER_VERSION
        dao.findValid(audioId, hash, version)?.let { return it.toAnalysis() }
        dao.findByHash(hash, version)?.let { twin ->
            return dao.saveAutomatic(twin.copy(audioId = audioId, analyzedAtMs = clock())).toAnalysis()
        }
        val analysis = analyzer.analyze(uri)
        return dao.saveAutomatic(BeatGridEntity.from(audioId, hash, analysis, clock())).toAnalysis()
    }

    /** Persists a user-edited grid; automatic analysis never replaces it. */
    suspend fun saveManual(audioId: String, uri: Uri, analysis: BeatGridAnalysis): BeatGridAnalysis {
        val manual = analysis.asManualOverride()
        dao.upsert(BeatGridEntity.from(audioId, fingerprint(uri), manual, clock()))
        return manual
    }

    /** Drops a manual edit and re-runs the native analyzer; the single row per track is replaced by the fresh result. */
    suspend fun resetToAuto(audioId: String, uri: Uri): BeatGridAnalysis {
        if (dao.findManual(audioId) != null) dao.delete(audioId)
        return getOrAnalyze(audioId, uri)
    }

    /**
     * Content fingerprint: SHA-256 over the file length plus its first, middle and last 64 KiB.
     * Cheap on multi-hundred-MB lossless files yet changes whenever the audio is re-encoded or edited.
     */
    suspend fun fingerprint(uri: Uri): String = withContext(Dispatchers.IO) {
        val digest = MessageDigest.getInstance("SHA-256")
        val resolver = context.contentResolver
        val length = resolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        digest.update(length.toString().toByteArray())
        val block = ByteArray(BLOCK)
        resolver.openInputStream(uri)?.use { input ->
            var position = 0L
            val offsets = if (length > BLOCK * 3L) longArrayOf(0L, length / 2 - BLOCK / 2, length - BLOCK) else longArrayOf(0L)
            for (offset in offsets) {
                skipTo(input, position, offset)
                position = offset
                val read = readFully(input, block)
                digest.update(block, 0, read)
                position += read
            }
        } ?: throw IOException("Cannot open $uri")
        digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun skipTo(input: java.io.InputStream, from: Long, to: Long) {
        var remaining = to - from
        while (remaining > 0) {
            val skipped = input.skip(remaining)
            if (skipped <= 0) {
                if (input.read() < 0) return
                remaining--
            } else {
                remaining -= skipped
            }
        }
    }

    private fun readFully(input: java.io.InputStream, buffer: ByteArray): Int {
        var total = 0
        while (total < buffer.size) {
            val n = input.read(buffer, total, buffer.size - total)
            if (n < 0) break
            total += n
        }
        return total
    }

    private companion object {
        const val BLOCK = 64 * 1024
    }
}
