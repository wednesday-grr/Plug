package com.siw.plug

import android.app.Application
import android.content.Context
import com.siw.plug.logic.utils.automix.AutomixMath
import com.siw.plug.logic.utils.automix.AutomixSettingsStore
import com.siw.plug.logic.utils.automix.BassBoostSettings
import com.siw.plug.logic.utils.automix.BeatPhaseAligner
import com.siw.plug.logic.utils.automix.BpmInterpretation
import com.siw.plug.logic.utils.automix.BpmMatchEvaluator
import com.siw.plug.logic.utils.automix.StemConflictPolicy
import com.siw.plug.logic.utils.automix.stems.*
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, sdk = [29])
class StemTempoSyncTest {
    private fun effectiveBpm(incoming: Double, matched: Double, progress: Float) =
        incoming * AutomixMath.rampSpeed(matched.toFloat(), progress)

    @Test fun rampHoldsOutgoingTempoThenRestoresNativeBpm() {
        val out = 120.0
        val incoming = 128.0
        val speed = StemAutoMixPlanner.matchingSpeed(out, incoming)!!
        for (p in listOf(0f, 0.25f, 0.5f)) assertEquals(out, effectiveBpm(incoming, speed, p), 0.01)
        assertEquals(incoming, effectiveBpm(incoming, speed, 1f), 0.01)
        var prev = effectiveBpm(incoming, speed, 0.5f)
        for (i in 51..100) {
            val bpm = effectiveBpm(incoming, speed, i / 100f)
            assertTrue(bpm >= prev - 1e-9)
            prev = bpm
        }
    }

    @Test fun stretchLimitAndHalfDoubleTime() {
        assertNotNull(StemAutoMixPlanner.matchingSpeed(120.0, 128.0))
        assertNull(StemAutoMixPlanner.matchingSpeed(120.0, 140.0))
        assertEquals(1.0, StemAutoMixPlanner.matchingSpeed(140.0, 70.0)!!, 1e-9) // double-time reading
        assertEquals(0.96, StemAutoMixPlanner.matchingSpeed(120.0, 250.0)!!, 1e-9) // half-time reading
        assertTrue(StemAutoMixPlanner.residualTempoError(120.0, 128.0, 120.0 / 128.0) < 1e-9)
        assertTrue(StemAutoMixPlanner.residualTempoError(120.0, 128.0, 1.0) > StemAutoMixPlanner.MAX_TEMPO_RATIO_ERROR)
        assertEquals(Double.MAX_VALUE, StemAutoMixPlanner.residualTempoError(100.0, 130.0, 100.0 / 130.0), 0.0)
    }

    @Test fun evaluatorUsesTwelvePercentLimit() {
        val grid = { bpm: Float -> BeatPhaseAligner.Grid(60_000.0 / bpm, 0.0, 0.95f) }
        val ok = BpmMatchEvaluator.evaluate(120f, 128f, grid(120f), grid(128f), 0.0, 0.0)
        assertEquals(BpmInterpretation.NORMAL, ok.selected?.interpretation)
        assertEquals(120f / 128f, ok.selected!!.incomingSpeed, 1e-4f)
        assertNull(BpmMatchEvaluator.evaluate(120f, 140f, grid(120f), grid(140f), 0.0, 0.0).selected?.takeIf {
            it.interpretation == BpmInterpretation.NORMAL
        })
    }

    private fun plan(out: Double, inc: Double, speed: Double) = StemAutoMixPlanner.plan(StemPlanInput(
        StemTrackEvidence(true, -14.0, out, 0.9f, "8A"), StemTrackEvidence(true, -14.0, inc, 0.9f, "8A"),
        8000, null, true, true, speed,
    ))

    @Test fun plannerAcceptsStretchedTempoButNotUnmatched() {
        assertEquals(StemPlanReason.SELECTED, plan(120.0, 128.0, 120.0 / 128.0).reason)
        assertEquals(StemPlanReason.TEMPO_MISMATCH, plan(120.0, 128.0, 1.0).reason)
        assertEquals(StemPlanReason.SELECTED, plan(140.0, 70.0, 1.0).reason)
    }

    private fun sineFile(dir: File, name: String, hz: Double, seconds: Int): File {
        val frames = StemMath.SAMPLE_RATE * seconds
        val b = ByteArray(frames * 4)
        for (i in 0 until frames) {
            val s = (sin(2 * PI * hz * i / StemMath.SAMPLE_RATE) * 12000).toInt().toShort().toInt()
            for (c in 0..1) { b[i * 4 + c * 2] = s.toByte(); b[i * 4 + c * 2 + 1] = (s shr 8).toByte() }
        }
        return File(dir, name).also { it.writeBytes(b) }
    }

    @Test fun stretcherPreservesPitchAndKeepsStemsLocked() {
        val dir = java.nio.file.Files.createTempDirectory("tempo").toFile()
        try {
            val v = StemPcmReader(sineFile(dir, "v.pcm16", 440.0, 3))
            val a = StemPcmReader(sineFile(dir, "a.pcm16", 440.0, 3))
            val st = StemTempoStretcher(v, a) { 0.92f }
            val block = 1024
            val vo = FloatArray(block * 2)
            val ao = FloatArray(block * 2)
            var crossings = 0
            var frames = 0
            var last = 0f
            repeat(60) { n ->
                st.vocals.read(vo, block); st.accompaniment.read(ao, block)
                assertTrue(vo.contentEquals(ao))
                if (n >= 4) for (i in 0 until block) {
                    val s = vo[i * 2]
                    if (last < 0f && s >= 0f) crossings++
                    last = s
                    frames++
                }
            }
            val hz = crossings * StemMath.SAMPLE_RATE.toDouble() / frames
            assertEquals(440.0, hz, 440.0 * 0.04)
            assertEquals(0.92 * 60 * block, st.inputPosition, 0.01 * 0.92 * 60 * block)
            v.close(); a.close()
        } finally { dir.deleteRecursively() }
    }

    @Test fun stemPlayerRendersWithNonUnitIncomingSpeed() {
        val dir = java.nio.file.Files.createTempDirectory("sp2").toFile()
        try {
            val a = StemEntry(StemKey("t", "c", "m", "1"), dir, 5 * 44100L, 44100, 2, "", "", 0L, 0L, 0L)
            sineFile(dir, "vocals.pcm16", 330.0, 5); sineFile(dir, "accompaniment.pcm16", 220.0, 5)
            val total = AtomicLong()
            var peak = 0f
            val done = CountDownLatch(1)
            val out = object : StemAudioOutput {
                override fun write(samples: FloatArray, frames: Int): Int {
                    for (i in 0 until frames * 2) { assertFalse(samples[i].isNaN()); peak = maxOf(peak, abs(samples[i])) }
                    total.addAndGet(frames.toLong()); return frames
                }
                override fun start() {}
                override fun release() {}
                override fun setVolume(volume: Float) {}
                override fun playedFrames() = total.get()
            }
            val speeds = mutableListOf<Float>()
            StemPlayer({ out }, { throw AssertionError(it) }).start(
                a, a, StemEffect.INSTRUMENTAL_FADE, 0, 0, 3 * 44100L,
                incomingSpeed = { p -> AutomixMath.rampSpeed(0.92f, p).also { synchronized(speeds) { speeds += it } } },
            ) { done.countDown() }
            assertTrue(done.await(10, TimeUnit.SECONDS))
            assertTrue("written ${total.get()}", total.get() > 3 * 44100L - 2000)
            assertTrue(peak > 0.1f && peak <= 1f)
            synchronized(speeds) {
                assertEquals(0.92f, speeds.first(), 0.01f)
                assertEquals(1f, speeds.last(), 0.01f)
            }
        } finally { dir.deleteRecursively() }
    }

    @Test fun lockingNeverMutatesStoredPreferences() {
        val prefs = RuntimeEnvironment.getApplication().getSharedPreferences("stem_lock", Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean("automix_enabled", true).putBoolean("automix_agc", true)
            .putBoolean("automix_bass_boost", true).putInt("automix_bass_boost_gain_db", 6)
            .putString("automix_transition_style", "bass_swap")
            .putStringSet("automix_additional_effects", setOf("filter_sweep")).commit()
        val before = prefs.all.toMap()
        val store = AutomixSettingsStore(prefs)
        val raw = store.settings.value
        assertTrue(raw.agcEnabled && raw.bassBoost.enabled)

        prefs.edit().putBoolean("automix_stem_transitions", true).commit()
        store.onPreferenceChanged("automix_stem_transitions")
        val locked = StemConflictPolicy.apply(store.settings.value)
        assertTrue(locked.agcEnabled)
        assertEquals(raw.bassBoost, locked.bassBoost)
        assertTrue(locked.additionalEffects.isEmpty())
        assertEquals("bass_swap", locked.transitionStyle)
        assertTrue(store.settings.value.agcEnabled && store.settings.value.additionalEffects.isNotEmpty())
        for (key in StemConflictPolicy.LOCKED_KEYS) {
            assertTrue(StemConflictPolicy.isLocked(key, true))
            assertFalse(StemConflictPolicy.isEnabled(key, true, true))
            assertTrue(StemConflictPolicy.isEnabled(key, true, false))
            assertFalse(StemConflictPolicy.isEnabled(key, false, false))
        }

        prefs.edit().putBoolean("automix_stem_transitions", false).commit()
        store.onPreferenceChanged("automix_stem_transitions")
        assertEquals(raw, store.settings.value)
        assertEquals(raw, StemConflictPolicy.apply(store.settings.value))
        assertEquals(before + ("automix_stem_transitions" to false), prefs.all.toMap())
    }

    @Test fun compatibleStylesAreKeptWhileStemsOn() {
        assertEquals("exponential_fade", StemConflictPolicy.effectiveStyle("exponential_fade", true))
        assertEquals("smooth", StemConflictPolicy.effectiveStyle("auto", true))
        assertEquals("loop_transition", StemConflictPolicy.effectiveStyle("loop_transition", true))
        assertEquals("auto", StemConflictPolicy.effectiveStyle("auto", false))
    }
}
