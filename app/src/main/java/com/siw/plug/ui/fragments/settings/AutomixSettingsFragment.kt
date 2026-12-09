package com.siw.plug.ui.fragments.settings

import android.content.SharedPreferences
import android.os.Bundle
import androidx.preference.ListPreference
import androidx.preference.Preference
import com.siw.plug.BuildConfig
import com.siw.plug.R
import com.siw.plug.logic.utils.automix.StemConflictPolicy
import com.siw.plug.ui.fragments.BasePreferenceFragment
import com.siw.plug.ui.fragments.BaseSettingsActivity

class AutomixSettingsActivity : BaseSettingsActivity(
    R.string.settings_automix_screen,
    { AutomixSettingsFragment() })

class AutomixSettingsFragment : BasePreferenceFragment() {
    override fun onSharedPreferenceChanged(sharedPreferences: SharedPreferences?, key: String?) {
        if (key == StemConflictPolicy.STEM_TRANSITIONS_KEY || key == "automix_enabled") applyStemLocks()
    }

    override fun onResume() {
        super.onResume()
        applyStemLocks()
    }

    // Only the controls' enabled state changes; stored values are never written.
    private fun applyStemLocks() {
        val prefs = preferenceScreen.sharedPreferences ?: return
        val stem = prefs.getBoolean(StemConflictPolicy.STEM_TRANSITIONS_KEY, false)
        val automix = prefs.getBoolean("automix_enabled", false)
        for (key in StemConflictPolicy.LOCKED_KEYS) {
            findPreference<Preference>(key)?.isEnabled = StemConflictPolicy.isEnabled(key, automix, stem)
        }
        // Per-stem routing only matters while stem transitions are on.
        for (key in StemConflictPolicy.STEM_ROUTE_KEYS) {
            findPreference<Preference>(key)?.isEnabled = automix && stem
        }
        // Bass Boost stays usable with stems (deck-only); its sliders follow their switch.
        if (automix) {
            val boost = prefs.getBoolean("automix_bass_boost", false)
            findPreference<Preference>("automix_bass_boost_gain_db")?.isEnabled = boost
            findPreference<Preference>("automix_bass_boost_frequency_hz")?.isEnabled = boost
        }
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.settings_automix, rootKey)
        applyStemLocks()
        if (!BuildConfig.HAS_ESSENTIA) {
            findPreference<ListPreference>("automix_analyzer")?.let { analyzer ->
                val entries = analyzer.entries
                val values = analyzer.entryValues
                val keep = values.indices.filter { values[it] != "essentia" }
                analyzer.entries = keep.map { entries[it] }.toTypedArray()
                analyzer.entryValues = keep.map { values[it] }.toTypedArray()
                analyzer.summary = getString(R.string.settings_automix_analyzer_unavailable)
            }
        }
    }
}
