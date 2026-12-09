package com.siw.plug

import com.siw.plug.logic.utils.automix.BeatPhaseAligner
import com.siw.plug.logic.utils.automix.ObservedBeatGrid
import com.siw.plug.logic.utils.automix.TrackEdges
import com.siw.plug.logic.utils.automix.stems.StemAutoMixPlanner
import com.siw.plug.logic.utils.automix.stems.StemPlanInput
import com.siw.plug.logic.utils.automix.stems.StemPlanReason
import com.siw.plug.logic.utils.automix.stems.StemTrackEvidence
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StemPlannerReasonTest {
    private fun ev(
        lufs: Double? = -14.0, bpm: Double? = 120.0, conf: Float? = 0.9f, key: String? = "8A",
    ) = StemTrackEvidence(true, lufs, bpm, conf, key)

    private fun plan(a: StemTrackEvidence, b: StemTrackEvidence) =
        StemAutoMixPlanner.plan(StemPlanInput(a, b, 8000, null, true, true))

    @Test
    fun lowOutgoingConfidenceShowsMeasuredValueAndThreshold() {
        val plan = plan(ev(conf = 0.2f), ev())
        assertEquals(StemPlanReason.BEAT_EVIDENCE_MISSING, plan.reason)
        assertEquals("Skipped: Outgoing beat grid confidence 0.20 < 0.30 minimum", plan.detail)
    }

    @Test
    fun missingIncomingGridIsReportedAsPendingNotAsLowConfidence() {
        val plan = plan(ev(), ev(bpm = null, conf = null))
        assertEquals("Skipped: Incoming beat grid analysis pending or unavailable", plan.detail)
    }

    @Test
    fun bothBeatProblemsAreListed() {
        val plan = plan(ev(conf = 0.2f), ev(bpm = null, conf = null))
        assertEquals(
            "Skipped: Outgoing beat grid confidence 0.20 < 0.30 minimum; " +
                "Incoming beat grid analysis pending or unavailable", plan.detail,
        )
    }

    @Test
    fun keyClashIsNowAllowedAndNamed() {
        val plan = plan(ev(key = "10B"), ev(key = "7B"))
        assertEquals(StemPlanReason.SELECTED, plan.reason)
        assertTrue(plan.detail, "10B" in plan.detail && "7B" in plan.detail)
    }

    @Test
    fun loudnessAndTempoReasonsCarryNumbers() {
        val loud = plan(ev(lufs = -9.39), ev(lufs = -20.0))
        assertEquals(StemPlanReason.LOUDNESS_MISMATCH, loud.reason)
        assertTrue(loud.detail, "10.61 LU > 9.00 LU maximum" in loud.detail && "-9.39" in loud.detail)
        val tempo = plan(ev(bpm = 120.0), ev(bpm = 130.0))
        assertEquals(StemPlanReason.TEMPO_MISMATCH, tempo.reason)
        assertTrue(tempo.detail, "120.00 vs 130.00 BPM" in tempo.detail && "> 4.00%" in tempo.detail)
    }

    @Test
    fun theReportedLoudnessPairPassesTheLoudnessGate() {
        val plan = plan(ev(lufs = -9.39, conf = 0.2f), ev(lufs = -4.98))
        assertEquals(StemPlanReason.BEAT_EVIDENCE_MISSING, plan.reason)
    }

    @Test
    fun confidenceAtTheThresholdIsAccepted() {
        assertEquals(StemPlanReason.SELECTED, plan(ev(conf = 0.3f), ev(conf = 0.3f)).reason)
    }

    @Test
    fun cachedEdgeGridIsUsedWhenTheQualifiedGridIsMissing() {
        val weakEdge = BeatPhaseAligner.Grid(500.0, 12.0, 0.62f)
        val chosen = ObservedBeatGrid.best(null, weakEdge)
        assertEquals(0.62f, chosen!!.confidence, 0f)
        assertEquals(120f, ObservedBeatGrid.bpm(chosen)!!, 0.001f)
    }

    @Test
    fun higherConfidenceMeasurementWinsAndNothingIsInvented() {
        val estimate = BeatPhaseAligner.Grid(500.0, 0.0, 0.46f)
        val edge = BeatPhaseAligner.Grid(500.0, 0.0, 0.7f)
        assertEquals(0.7f, ObservedBeatGrid.best(estimate, edge)!!.confidence, 0f)
        assertNull(ObservedBeatGrid.best(null, null))
        assertNull(ObservedBeatGrid.best(null, BeatPhaseAligner.Grid(0.0, 0.0, 0.9f)))
        assertNull(ObservedBeatGrid.bpm(null))
    }

    @Test
    fun outgoingUsesTheEndingWindowAndIncomingTheOpeningWindow() {
        val start = BeatPhaseAligner.Grid(500.0, 0.0, 0.6f)
        val end = BeatPhaseAligner.Grid(480.0, 0.0, 0.7f)
        val edges = TrackEdges(200_000, 0, 0, null, null, start, end, 30_000, 170_000)
        assertEquals(end, ObservedBeatGrid.edgeGrid(edges, outgoing = true))
        assertEquals(start, ObservedBeatGrid.edgeGrid(edges, outgoing = false))
        assertNull(ObservedBeatGrid.edgeGrid(null, outgoing = true))
    }
}
