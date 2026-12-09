package com.siw.plug

import android.content.Context
import android.net.Uri
import androidx.test.platform.app.InstrumentationRegistry
import com.siw.plug.logic.utils.beatgrid.BeatGridAnalyzer
import com.siw.plug.logic.utils.beatgrid.GridMode
import com.siw.plug.logic.utils.beatgrid.TempoRelation
import com.siw.plug.logic.utils.beatgrid.store.BeatGridDatabase
import com.siw.plug.logic.utils.beatgrid.store.BeatGridRepository
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin
import kotlin.random.Random

/** End to end on a real device: WAV -> MediaCodec -> native engine -> post-processing -> Room. */
class BeatGridEndToEndTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun writeKickWav(file: File, bpm: Double, seconds: Int, sampleRate: Int = 44_100, channels: Int = 2) {
        val frames = seconds * sampleRate
        val period = 60.0 / bpm * sampleRate
        val random = Random(7)
        val data = ByteBuffer.allocate(frames * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val sinceBeat = i % period
            val env = exp(-sinceBeat / (0.05 * sampleRate))
            val kick = sin(2 * PI * 60.0 * sinceBeat / sampleRate) * env
            val hat = if ((i / (period / 2)).toInt() % 2 == 1) random.nextDouble(-1.0, 1.0) * 0.1 * exp(-(sinceBeat % (period / 2)) / (0.01 * sampleRate)) else 0.0
            val value = ((kick * 0.8 + hat) * 32767).toInt().coerceIn(-32768, 32767).toShort()
            repeat(channels) { data.putShort(value) }
        }
        RandomAccessFile(file, "rw").use { out ->
            out.setLength(0)
            val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
            header.put("RIFF".toByteArray()).putInt(36 + data.capacity()).put("WAVE".toByteArray())
            header.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(channels.toShort())
            header.putInt(sampleRate).putInt(sampleRate * channels * 2).putShort((channels * 2).toShort()).putShort(16)
            header.put("data".toByteArray()).putInt(data.capacity())
            out.write(header.array())
            out.write(data.array())
        }
    }

    @Test fun analyzesGeneratedWavAndCaches() = runBlocking {
        val wav = File(context.cacheDir, "beatgrid_e2e_128.wav")
        writeKickWav(wav, bpm = 128.0, seconds = 60)
        val analyzer = BeatGridAnalyzer(context)
        assertTrue("libplug_beatgrid must load", analyzer.isAvailable)

        val started = System.nanoTime()
        val result = analyzer.analyze(Uri.fromFile(wav))
        val elapsedMs = (System.nanoTime() - started) / 1e6
        assertTrue("20x realtime required, took ${elapsedMs}ms for 60s", elapsedMs < 3000)

        assertTrue(result.hasRhythm)
        assertEquals(128.0, result.bpm, 0.1)
        assertEquals(TempoRelation.NATIVE, result.tempoRelation)
        assertEquals(GridMode.UNIFORM, result.gridMode)
        assertTrue("beats ${result.beatsMs.size} bpm ${result.bpm} mode ${result.gridMode} dur ${result.durationMs} first ${result.firstBeatMs} last ${result.beatsMs.lastOrNull()}", result.beatsMs.size in 100..130)
        assertNotNull(result.integratedLufs)

        val db = BeatGridDatabase.inMemory(context)
        try {
            val repository = BeatGridRepository(context, db.dao(), analyzer)
            val uri = Uri.fromFile(wav)
            val first = repository.getOrAnalyze("e2e", uri)
            assertTrue(repository.isCached("e2e", uri))
            val second = repository.getOrAnalyze("e2e", uri)
            assertEquals(first.bpm, second.bpm, 0.0)
            assertTrue(abs(first.beatsMs[10] - second.beatsMs[10]) < 1e-9)
        } finally {
            db.close()
            wav.delete()
        }
    }

    @Test fun resolvesSlowTempoToDoubleTime() = runBlocking {
        val wav = File(context.cacheDir, "beatgrid_e2e_70.wav")
        writeKickWav(wav, bpm = 70.0, seconds = 60, sampleRate = 48_000, channels = 1)
        try {
            val result = BeatGridAnalyzer(context).analyze(Uri.fromFile(wav))
            assertTrue("bpm ${result.bpm}", result.bpm in 79.9..160.1)
            assertTrue("raw ${result.rawBpm}", abs(result.rawBpm - 70.0) < 0.2 || abs(result.rawBpm - 140.0) < 0.3)
        } finally {
            wav.delete()
        }
    }
}
