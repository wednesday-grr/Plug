package com.siw.plug.logic.utils.automix

/**
 * Settings that cannot coexist with stem transitions. Bass Boost, AGC, loudness/energy matching and beatmatch stay
 * active on the main decks only; stem sources never receive them (they get a fixed per-stem trim), so nothing is
 * double-applied. Additional Effects are deck filters that would fight the stem mix and are bypassed. Loop/vinyl
 * styles are honoured and simply skip stems for that transition. The saved preferences are never modified.
 */
object StemConflictPolicy {
    const val STEM_TRANSITIONS_KEY = "automix_stem_transitions"
    const val TRANSITION_STYLE_KEY = "automix_transition_style"
    const val FALLBACK_STYLE = "smooth"

    val COMPATIBLE_STYLES = setOf("smooth", "fade", "exponential_fade", "s_curve_fade")

    val LOCKED_KEYS = setOf("automix_additional_effects")

    fun isLocked(key: String, stemEnabled: Boolean) = stemEnabled && key in LOCKED_KEYS

    /** Whether a control is interactive: its normal enabled state, unless stem mode locks it. */
    fun isEnabled(key: String, automixEnabled: Boolean, stemEnabled: Boolean) =
        automixEnabled && !isLocked(key, stemEnabled)

    fun effectiveStyle(style: String, stemEnabled: Boolean) =
        if (stemEnabled && style == "auto") FALLBACK_STYLE else style

    /** Runtime view of [settings]: conflicting effects are bypassed while stem transitions are enabled. */
    fun apply(settings: AutomixSettings): AutomixSettings {
        if (!settings.stemTransitionsEnabled) return settings
        return settings.copy(
            transitionStyle = effectiveStyle(settings.transitionStyle, true),
            additionalEffects = emptySet(),
        )
    }
}
