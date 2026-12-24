package com.miku.ray.ui.preference.activity

import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import androidx.preference.EditTextPreference
import androidx.preference.ListPreference
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat
import com.google.android.material.appbar.MaterialToolbar
import com.miku.ray.AppConfig
import com.miku.ray.R
import com.miku.ray.extension.applyEdgeToEdgeListInsets
import com.miku.ray.handler.MmkvManager
import com.miku.ray.handler.SettingsManager
import com.miku.ray.helper.MmkvPreferenceDataStore
import com.miku.ray.util.LogUtil
import com.miku.ray.extension.toastError
import com.miku.ray.ui.base.BaseActivity
import com.miku.ray.ui.preference.SearchPreferenceHighlighter
import com.miku.ray.ui.preference.CategoryStyleHelper
import java.math.BigDecimal

class AdvancedSettingsActivity : BaseActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        val toolbar = findViewById<MaterialToolbar>(R.id.toolbar)
        setupToolbar(toolbar, showHomeAsUp = true, title = getString(R.string.title_advanced), subtitle = getString(R.string.subtitle_advanced_settings))

        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction()
            .replace(R.id.settings_container, com.miku.ray.MikuSettings.impl?.advancedFragment() ?: AdvancedSettingsFragment())
            .commit()
        }
    }

    open class AdvancedSettingsFragment : PreferenceFragmentCompat() {

        private val systemVpnSettings by lazy { findPreference<Preference>(AppConfig.PREF_SYSTEM_VPN_SETTINGS) }
        private val ipApiUrl by lazy { findPreference<EditTextPreference>(AppConfig.PREF_IP_API_URL) }
        private val countryCodeTimeout by lazy { findPreference<EditTextPreference>(AppConfig.PREF_COUNTRY_CODE_TIMEOUT) }

        override fun onCreatePreferences(bundle: Bundle?, s: String?) {
            preferenceManager.preferenceDataStore = MmkvPreferenceDataStore()
            addPreferencesFromResource(R.xml.pref_advanced_settings)
            systemVpnSettings?.setOnPreferenceClickListener {
                openSystemVpnSettings()
                true
            }
            initPreferenceSummaries()
            CategoryStyleHelper.applyToFragment(this)

            countryCodeTimeout?.setOnBindEditTextListener { edit ->
                edit.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            }
            val currentTimeout = SettingsManager.parseCountryCodeTimeoutSeconds(
                MmkvManager.decodeSettingsString(AppConfig.PREF_COUNTRY_CODE_TIMEOUT)
            ) ?: SettingsManager.DEFAULT_COUNTRY_CODE_TIMEOUT_SECONDS
            countryCodeTimeout?.summary = formatTimeoutSeconds(currentTimeout)
            countryCodeTimeout?.setOnPreferenceChangeListener { pref, newValue ->
                val raw = (newValue as? String)?.trim().orEmpty()
                if (raw.isEmpty()) {
                    pref.summary = formatTimeoutSeconds(SettingsManager.DEFAULT_COUNTRY_CODE_TIMEOUT_SECONDS)
                    return@setOnPreferenceChangeListener true
                }
                val parsed = SettingsManager.parseCountryCodeTimeoutSeconds(raw)
                    ?: return@setOnPreferenceChangeListener false
                pref.summary = formatTimeoutSeconds(parsed)
                true
            }


            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_SHOW_REALTIME_TRAFFIC_IP, false)) {
                ipApiUrl?.isEnabled = false
                ipApiUrl?.summary = getString(
                    R.string.summary_pref_disabled_realtime_traffic_ip,
                    getString(R.string.title_pref_show_realtime_traffic_ip)
                )
            }
        }

        override fun onResume() {
            super.onResume()
            systemVpnSettings?.isVisible = Intent(Settings.ACTION_VPN_SETTINGS)
            .resolveActivity(requireContext().packageManager) != null
        }

        private fun openSystemVpnSettings() {
            try {
                startActivity(Intent(Settings.ACTION_VPN_SETTINGS))
            } catch (error: ActivityNotFoundException) {
                reportSystemVpnSettingsFailure(error)
            } catch (error: SecurityException) {
                reportSystemVpnSettingsFailure(error)
            }
        }

        private fun reportSystemVpnSettingsFailure(error: RuntimeException) {
            LogUtil.e(AppConfig.TAG, "Cannot open system VPN settings", error)
            activity?.toastError(R.string.toast_system_vpn_settings_unavailable)
        }

        override fun onViewCreated(view: android.view.View, savedInstanceState: android.os.Bundle?) {
            super.onViewCreated(view, savedInstanceState)
            SearchPreferenceHighlighter.applyFromIntent(this)
            applyEdgeToEdgeListInsets()
        }

        private fun initPreferenceSummaries() {
            fun traverse(group: androidx.preference.PreferenceGroup) {
                for (i in 0 until group.preferenceCount) {
                    when (val p = group.getPreference(i)) {
                        is androidx.preference.PreferenceGroup -> traverse(p)
                        is EditTextPreference -> {
                            p.summary = p.text.orEmpty()
                            p.setOnPreferenceChangeListener { pref, newValue ->
                                pref.summary = (newValue as? String).orEmpty()
                                true
                            }
                        }
                        is ListPreference -> {
                            p.summary = p.entry ?: ""
                            p.setOnPreferenceChangeListener { pref, newValue ->
                                val lp = pref as ListPreference
                                val idx = lp.findIndexOfValue(newValue as? String)
                                lp.summary = (if (idx >= 0) lp.entries[idx] else newValue) as CharSequence?
                                true
                            }
                        }
                        else -> {}
                    }
                }
            }
            preferenceScreen?.let { traverse(it) }
        }

        private fun formatTimeoutSeconds(seconds: Double): String =
            if (seconds % 1.0 == 0.0) seconds.toLong().toString()
            else BigDecimal.valueOf(seconds).stripTrailingZeros().toPlainString()
    }
}
