package com.siw.plug.logic.utils.beatgrid

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.CancellationException

/** Decode -> native beat tracking -> post-processing for one track. */
class BeatGridAnalyzer(
    context: Context,
    private val sampleRate: Int = StreamingPcmDecoder.DEFAULT_SAMPLE_RATE,
) {
    private val decoder = StreamingPcmDecoder(context.applicationContext, sampleRate)

    val isAvailable: Boolean get() = BeatGridNative.isAvailable

    @Throws(CancellationException::class)
    suspend fun analyze(uri: Uri): BeatGridAnalysis {
        check(BeatGridNative.isAvailable) { "libplug_beatgrid is not available on this device" }
        val raw = BeatGridNative.open(sampleRate).use { session ->
            decoder.decode(uri) { chunk, frames -> session.feed(chunk, frames) }
            session.finish()
        }
        return BeatGridPostProcessor.process(raw)
    }
}
