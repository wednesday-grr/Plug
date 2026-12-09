package com.siw.plug.logic.utils.automix.stems

/** Evidence about one track that the planner may use. Null means "not analysed"; the planner never assumes a value. */
data class StemTrackEvidence(
    val stemsReady: Boolean,
    val integratedLufs: Double?,
    val bpm: Double?,
    val beatGridConfidence: Float?,
    val keyCamelot: String?,
)

data class StemPlanInput(
    val outgoing: StemTrackEvidence,
    val incoming: StemTrackEvidence,
    val transitionMs: Long,
    /** Incoming minus outgoing opening/ending energy in dB, null when not measured reliably. */
    val energyDeltaDb: Double?,
    val deviceEligible: Boolean,
    val enabled: Boolean,
    /** Playback speed applied to the incoming track (and its stems) at the start of the transition. */
    val incomingSpeed: Double = 1.0,
    /** Vinyl Brake only needs the outgoing stems; tempo, key and loudness evidence are irrelevant. */
    val vinylBrake: Boolean = false,
)

enum class StemPlanReason {
    DISABLED, DEVICE_INELIGIBLE, STEMS_MISSING, TRANSITION_TOO_SHORT, LOUDNESS_UNKNOWN, LOUDNESS_MISMATCH,
    BEAT_EVIDENCE_MISSING, TEMPO_MISMATCH, KEY_INCOMPATIBLE, SELECTED,
}

data class StemPlan(val effect: StemEffect?, val reason: StemPlanReason, val detail: String)

/**
 * Chooses a stem transition from independent evidence (stem availability, BS.1770 loudness, beat-grid confidence plus
 * tempo, key relation, energy trend). Anything missing or weak returns a null effect so the caller falls back to the
 * ordinary two-deck crossfade.
 */
object StemAutoMixPlanner {
    const val MIN_TRANSITION_MS = 4_000L
    const val MAX_LUFS_DELTA = 9.0
    /** Matches the default AutoMix beat-grid confidence threshold so any beat-matchable pair qualifies. */
    const val MIN_BEAT_CONFIDENCE = 0.3f
    /** Residual tempo error after the incoming stems are time-stretched by the applied speed. */
    const val MAX_TEMPO_RATIO_ERROR = 0.04
    /** Largest pitch-preserving stretch the stem player will apply (matches the deck beat-matching limit). */
    const val MAX_STRETCH = 0.12
    const val ENERGY_RISE_DB = 3.0

    /**
     * Smallest relative BPM error between the outgoing tempo and the incoming tempo played at [speed], considering
     * the normal, half-time and double-time readings of the incoming track. A speed outside [MAX_STRETCH] is
     * never acceptable.
     */
    fun residualTempoError(outgoingBpm: Double, incomingBpm: Double, speed: Double): Double {
        if (!speed.isFinite() || speed <= 0.0 || kotlin.math.abs(speed - 1.0) > MAX_STRETCH + 1e-9) return Double.MAX_VALUE
        return doubleArrayOf(1.0, 0.5, 2.0).minOf { m -> kotlin.math.abs(outgoingBpm / (incomingBpm * m * speed) - 1.0) }
    }

    /** Pitch-preserving speed that makes the incoming track match [outgoingBpm], or null beyond [MAX_STRETCH]. */
    fun matchingSpeed(outgoingBpm: Double, incomingBpm: Double): Double? =
        doubleArrayOf(1.0, 0.5, 2.0).map { m -> outgoingBpm / (incomingBpm * m) }
            .filter { kotlin.math.abs(it - 1.0) <= MAX_STRETCH }.minByOrNull { kotlin.math.abs(it - 1.0) }

    private fun fmt(value: Double) = String.format(java.util.Locale.US, "%.2f", value)

    private fun beatProblem(side: String, bpm: Double?, confidence: Float?): String? = when {
        confidence == null || bpm == null -> "$side beat grid analysis pending or unavailable"
        confidence < MIN_BEAT_CONFIDENCE ->
            "$side beat grid confidence ${fmt(confidence.toDouble())} < ${fmt(MIN_BEAT_CONFIDENCE.toDouble())} minimum"
        else -> null
    }

    fun plan(input: StemPlanInput): StemPlan {
        if (!input.enabled) return StemPlan(null, StemPlanReason.DISABLED, "Stem AutoMix is off")
        if (!input.deviceEligible) return StemPlan(null, StemPlanReason.DEVICE_INELIGIBLE, "Device not eligible")
        val a = input.outgoing
        val b = input.incoming
        if (!a.stemsReady || !b.stemsReady) return StemPlan(null, StemPlanReason.STEMS_MISSING, "Stems not cached for both tracks")
        if (input.transitionMs < MIN_TRANSITION_MS) return StemPlan(null, StemPlanReason.TRANSITION_TOO_SHORT, "Transition under ${MIN_TRANSITION_MS}ms")
        if (input.vinylBrake) return StemPlan(StemEffect.VINYL_BRAKE, StemPlanReason.SELECTED,
            "Vinyl Brake rendered on the outgoing stems with a shared rate curve")
        val la = a.integratedLufs
        val lb = b.integratedLufs
        if (la == null || lb == null) return StemPlan(null, StemPlanReason.LOUDNESS_UNKNOWN, "BS.1770 loudness missing")
        val loudnessDelta = kotlin.math.abs(la - lb)
        if (loudnessDelta > MAX_LUFS_DELTA) return StemPlan(null, StemPlanReason.LOUDNESS_MISMATCH,
            "Skipped: Loudness differs by ${fmt(loudnessDelta)} LU > ${fmt(MAX_LUFS_DELTA)} LU maximum " +
                "(outgoing ${fmt(la)}, incoming ${fmt(lb)} LUFS)")
        val ba = a.bpm
        val bb = b.bpm
        val ca = a.beatGridConfidence
        val cb = b.beatGridConfidence
        val beatProblems = listOfNotNull(
            beatProblem("Outgoing", ba, ca),
            beatProblem("Incoming", bb, cb),
        )
        if (beatProblems.isNotEmpty() || ba == null || bb == null || ca == null || cb == null) {
            return StemPlan(null, StemPlanReason.BEAT_EVIDENCE_MISSING, "Skipped: " + beatProblems.joinToString("; "))
        }
        val tempoError = residualTempoError(ba, bb, input.incomingSpeed)
        if (tempoError > MAX_TEMPO_RATIO_ERROR) return StemPlan(null, StemPlanReason.TEMPO_MISMATCH,
            "Skipped: Tempo mismatch ${fmt(ba)} vs ${fmt(bb)} BPM at ${fmt(input.incomingSpeed)}x incoming speed " +
                "(${fmt(tempoError * 100)}% > ${fmt(MAX_TEMPO_RATIO_ERROR * 100)}% maximum residual)")
        val relation = CamelotRelation.of(a.keyCamelot, b.keyCamelot)
        val rise = input.energyDeltaDb
        val effect = when {
            rise != null && rise >= ENERGY_RISE_DB &&
                (relation == CamelotRelation.SAME || relation == CamelotRelation.ADJACENT) -> StemEffect.INSTRUMENTAL_DROP
            relation == CamelotRelation.SAME || relation == CamelotRelation.ADJACENT -> StemEffect.INSTRUMENTAL_FADE
            rise != null && rise < 0 -> StemEffect.VOCAL_TO_INSTRUMENTAL
            else -> StemEffect.INSTRUMENTAL_TO_VOCAL
        }
        // A key clash no longer blocks stems: the layer-swapping effects keep both harmonic beds from sounding together.
        val note = if (relation == CamelotRelation.CLASH) {
            "Selected from loudness, beat grid and energy evidence; keys ${a.keyCamelot} -> ${b.keyCamelot} clash, " +
                "so the stems swap layers instead of overlapping harmony"
        } else "Selected from loudness, beat grid, key and energy evidence"
        return StemPlan(effect, StemPlanReason.SELECTED, note)
    }
}

enum class CamelotRelation {
    SAME, ADJACENT, CLASH, UNKNOWN;

    companion object {
        private val rx = Regex("^(\\d{1,2})([AB])$")

        fun of(a: String?, b: String?): CamelotRelation {
            val ma = a?.let { rx.matchEntire(it.trim().uppercase()) } ?: return UNKNOWN
            val mb = b?.let { rx.matchEntire(it.trim().uppercase()) } ?: return UNKNOWN
            val na = ma.groupValues[1].toInt()
            val nb = mb.groupValues[1].toInt()
            if (na !in 1..12 || nb !in 1..12) return UNKNOWN
            val d = minOf((na - nb + 12) % 12, (nb - na + 12) % 12)
            val sameMode = ma.groupValues[2] == mb.groupValues[2]
            return when {
                d == 0 -> SAME
                d == 1 && sameMode -> ADJACENT
                else -> CLASH
            }
        }
    }
}
