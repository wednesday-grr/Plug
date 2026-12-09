package com.siw.plug.logic.utils.automix

import java.util.Locale

/** Minimum beat-grid confidence for beat matching; stored as whole percent so it fits a step-5 SeekBar. */
object BeatGridConfidenceSetting {
    const val KEY = "automix_min_beat_grid_confidence"
    const val MIN_PERCENT = 10
    const val MAX_PERCENT = 95
    const val STEP_PERCENT = 5
    const val DEFAULT_PERCENT = 30
    const val DEFAULT = DEFAULT_PERCENT / 100f

    fun fromPercent(percent: Int): Float = percent.coerceIn(MIN_PERCENT, MAX_PERCENT) / 100f

    fun format(percent: Int): String = String.format(Locale.US, "%.2f", fromPercent(percent))
}
