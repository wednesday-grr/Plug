package com.siw.plug.logic.utils.automix

/**
 * Settings that cannot coexist with stem transitions (they run on the decks only and would double-apply gain/EQ
 * against the four stem sources). The saved preferences are never modified: the UI only disables the controls and the
 * player ignores their values while stem transitions are on, so turning stems off restores them untouched.
 */
object StemConflictPolicy {
    const val STEM_TRANSITIONS_KEY = "automix_stem_transitions"
    const val TRANSITION_STYLE_KEY = "automix_transition_style"
    const val FALLBACK_STYLE = "smooth"

    val COMPATIBLE_STYLES = setOf("smooth", "fade", "exponential_fade", "s_curve_fade")

    val LOCKED_KEYS = setOf(
        "automix_additional_effects",
        "automix_agc",
        "automix_bass_boost",
        "automix_bass_boost_gain_db",
        "automix_bass_boost_frequency_hz",
        TRANSITION_STYLE_KEY,
    )

    fun isLocked(key: String, stemEnabled: Boolean) = stemEnabled && key in LOCKED_KEYS

    /** Whether a control is interactive: its normal enabled state, unless stem mode locks it. */
    fun isEnabled(key: String, automixEnabled: Boolean, stemEnabled: Boolean) =
        automixEnabled && !isLocked(key, stemEnabled)

    fun effectiveStyle(style: String, stemEnabled: Boolean) =
        if (!stemEnabled || style in COMPATIBLE_STYLES) style else FALLBACK_STYLE

    /** Runtime view of [settings]: conflicting effects are bypassed while stem transitions are enabled. */
    fun apply(settings: AutomixSettings): AutomixSettings {
        if (!settings.stemTransitionsEnabled) return settings
        return settings.copy(
            transitionStyle = effectiveStyle(settings.transitionStyle, true),
            additionalEffects = emptySet(),
            agcEnabled = false,
            bassBoost = BassBoostSettings.OFF,
        )
    }
}
