package com.siw.plug.logic.utils.automix

/**
 * Stem transitions work with every transition style and Additional Effect: the styles are rendered per stem by
 * the stem effect processors (Vinyl Brake slows the outgoing stems in lockstep, Loop follows the looping deck).
 * Bass Boost, AGC, loudness/energy matching and beatmatch stay on the main decks only; stems get a fixed per-stem
 * trim, so nothing is double-applied. No control is locked and the saved preferences are never modified.
 */
object StemConflictPolicy {
    const val STEM_TRANSITIONS_KEY = "automix_stem_transitions"
    const val TRANSITION_STYLE_KEY = "automix_transition_style"
    const val FALLBACK_STYLE = "smooth"

    val LOCKED_KEYS: Set<String> = emptySet()

    /** Per-stem routing controls; interactive only while stem transitions are on. */
    val STEM_ROUTE_KEYS = setOf("automix_stem_vocal_effect", "automix_stem_instrumental_effect")

    fun isLocked(key: String, stemEnabled: Boolean) = stemEnabled && key in LOCKED_KEYS

    /** Whether a control is interactive: its normal enabled state, unless stem mode locks it. */
    fun isEnabled(key: String, automixEnabled: Boolean, stemEnabled: Boolean) =
        automixEnabled && !isLocked(key, stemEnabled)

    fun effectiveStyle(style: String, stemEnabled: Boolean) =
        if (stemEnabled && style == "auto") FALLBACK_STYLE else style

    /** Runtime view of [settings]: conflicting effects are bypassed while stem transitions are enabled. */
    fun apply(settings: AutomixSettings): AutomixSettings {
        if (!settings.stemTransitionsEnabled) return settings
        return settings.copy(transitionStyle = effectiveStyle(settings.transitionStyle, true))
    }
}
