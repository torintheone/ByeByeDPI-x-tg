package io.github.romanvht.byedpi.fragments

import android.content.SharedPreferences
import android.os.Bundle
import androidx.preference.EditTextPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import io.github.romanvht.byedpi.R
import io.github.romanvht.byedpi.services.WatchdogService
import io.github.romanvht.byedpi.utility.setEditTestPreferenceListenerInt
import io.github.romanvht.byedpi.utility.sharedPreferences

class WatchdogSettingsFragment : PreferenceFragmentCompat() {

    private val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == WatchdogService.PREF_ENABLED) WatchdogService.sync(requireContext())
        if (key == WatchdogService.PREF_POOL) updatePoolSummary()
    }

    override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
        setPreferencesFromResource(R.xml.watchdog_settings, rootKey)

        summary(WatchdogService.PREF_INTERVAL, R.string.watchdog_interval_desc)
        summary(WatchdogService.PREF_THRESHOLD, R.string.watchdog_threshold_desc)
        summary(WatchdogService.PREF_PAUSE, R.string.watchdog_pause_desc)
        summary(WatchdogService.PREF_DOMAIN, R.string.watchdog_domain_desc)
        summary(WatchdogService.PREF_DIRECT, R.string.watchdog_direct_desc)

        setEditTestPreferenceListenerInt(WatchdogService.PREF_INTERVAL, 15, 3600)
        setEditTestPreferenceListenerInt(WatchdogService.PREF_THRESHOLD, 1, 10)
        setEditTestPreferenceListenerInt(WatchdogService.PREF_PAUSE, 30, 1800)
        updatePoolSummary()
    }

    override fun onResume() {
        super.onResume()
        sharedPreferences?.registerOnSharedPreferenceChangeListener(listener)
    }

    override fun onPause() {
        super.onPause()
        sharedPreferences?.unregisterOnSharedPreferenceChangeListener(listener)
    }

    private fun summary(key: String, description: Int) {
        findPreference<EditTextPreference>(key)?.summaryProvider =
            Preference.SummaryProvider<EditTextPreference> { pref ->
                val value = pref.text?.takeIf { it.isNotBlank() } ?: "—"
                "$value - ${getString(description)}"
            }
    }

    private fun updatePoolSummary() {
        val pool = WatchdogService.pool(requireContext())
        val explicit = !sharedPreferences?.getString(WatchdogService.PREF_POOL, "").isNullOrBlank()
        findPreference<EditTextPreference>(WatchdogService.PREF_POOL)?.summary = getString(
            if (explicit) R.string.watchdog_pool_desc else R.string.watchdog_pool_pinned, pool.size
        )
    }
}
