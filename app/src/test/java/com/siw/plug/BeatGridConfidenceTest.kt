package com.siw.plug

import com.siw.plug.logic.utils.automix.TrackDspAnalyzer
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/** Beat-grid confidence on musically shaped synthetic signals, not just bare pulse trains. */
class BeatGridConfidenceTest {
    private val rate = TrackDspAnalyzer.SAMPLE_RATE

    /** Four-on-the-floor kick, snare on 2 and 4, off-beat hats, a sustained chord pad and mild level jitter. */
    private fun dance(bpm: Double, seconds: Int, syncopated: Boolean = false): FloatArray {
        val random = Random(7)
        val period = 60.0 / bpm
        val out = FloatArray(rate * seconds)
        val pad = doubleArrayOf(220.0, 277.18, 329.63)
        for (i in out.indices) {
            val t = i.toDouble() / rate
            out[i] += pad.sumOf { sin(2 * PI * it * t) }.toFloat() * 0.08f
        }
        fun add(start: Double, length: Double, amp: Double, tone: (Double) -> Double) {
            val from = (start * rate).toInt()
            val n = (length * rate).toInt()
            for (k in 0 until n) {
                val idx = from + k
                if (idx !in out.indices) break
                out[idx] += (amp * tone(k.toDouble() / rate)).toFloat()
            }
        }
        var beat = 0
        var t = 0.0
        while (t < seconds) {
            val jitter = 0.85 + 0.3 * random.nextDouble()
            if (!syncopated || beat % 4 != 2) {
                add(t, 0.18, 0.7 * jitter) { x -> sin(2 * PI * (50 + 90 * exp(-x * 30)) * x) * exp(-x * 14) }
            }
            if (beat % 2 == 1) add(t, 0.12, 0.35 * jitter) { x -> (random.nextDouble() * 2 - 1) * exp(-x * 30) }
            add(t + period / 2, 0.04, 0.2 * jitter) { x -> (random.nextDouble() * 2 - 1) * exp(-x * 120) }
            if (syncopated && beat % 4 == 3) add(t + period * 0.75, 0.15, 0.5) { x -> sin(2 * PI * 60 * x) * exp(-x * 20) }
            t += period
            beat++
        }
        return out
    }

    @Test
    fun rhythmicTracksReachTheStemConfidenceThreshold() = runBlocking {
        for (bpm in listOf(100.0, 124.0, 140.0)) {
            val result = TrackDspAnalyzer.analyze(dance(bpm, 30), 0)
            assertEquals("Tempo $bpm", bpm.toFloat(), result.bpm!!, 3f)
            assertTrue("Confidence ${result.confidence} at $bpm BPM", result.confidence >= 0.5f)
        }
    }

    @Test
    fun syncopatedTrackKeepsItsTempoButIsNotOverstated() = runBlocking {
        val result = TrackDspAnalyzer.analyze(dance(120.0, 30, syncopated = true), 0)
        assertEquals(120f, result.bpm!!, 3f)
        assertTrue("Confidence ${result.confidence} must not be inflated", result.confidence < 0.5f)
    }

    @Test
    fun beatlessDroneAndNoiseStayBelowTheThreshold() = runBlocking {
        val random = Random(3)
        val drone = FloatArray(rate * 30) { i ->
            val t = i.toDouble() / rate
            (0.3 * sin(2 * PI * 110 * t) + 0.2 * sin(2 * PI * 164.8 * t) + 0.02 * (random.nextDouble() * 2 - 1)).toFloat()
        }
        val noise = FloatArray(rate * 30) { (0.3 * (random.nextDouble() * 2 - 1)).toFloat() }
        for (signal in listOf(drone, noise)) {
            val result = TrackDspAnalyzer.analyze(signal, 0)
            assertTrue("Confidence ${result.confidence}", result.bpm == null || result.confidence < 0.3f)
        }
    }

    @Test
    fun silenceHasNoGrid() = runBlocking {
        assertNull(TrackDspAnalyzer.analyze(FloatArray(rate * 30), 0).bpm)
    }
}
