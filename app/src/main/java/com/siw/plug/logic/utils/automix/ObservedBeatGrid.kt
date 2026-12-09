package com.siw.plug.logic.utils.automix

/**
 * Picks the most trustworthy beat grid actually measured for a track edge, for evidence and explanations.
 * Alignment still demands [BeatPhaseAligner.DEFAULT_MINIMUM_CONFIDENCE]; this only stops a measured but weaker grid
 * (for example the cached 30 s edge analysis) from being reported as "no data" because a different, weaker
 * estimate was looked at instead. Confidence values are passed through unchanged.
 */
object ObservedBeatGrid {
    fun best(qualified: BeatPhaseAligner.Grid?, edge: BeatPhaseAligner.Grid?): BeatPhaseAligner.Grid? =
        listOfNotNull(qualified, edge)
            .filter { it.isValid() }
            .maxByOrNull { it.confidence }

    fun bpm(grid: BeatPhaseAligner.Grid?): Float? =
        grid?.takeIf { it.isValid() }?.let { (60_000.0 / it.beatPeriodMs).toFloat() }

    /** The outgoing track is judged on its ending window and the incoming one on its opening window. */
    fun edgeGrid(edges: TrackEdges?, outgoing: Boolean): BeatPhaseAligner.Grid? =
        if (outgoing) edges?.endGrid else edges?.startGrid

    private fun BeatPhaseAligner.Grid.isValid() =
        beatPeriodMs.isFinite() && beatPeriodMs > 0 && phaseOffsetMs.isFinite() &&
            confidence.isFinite() && confidence in 0f..1f
}
