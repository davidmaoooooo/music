package me.wcy.music.main

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.preference.EditTextPreference
import androidx.preference.PreferenceFragmentCompat
import androidx.preference.PreferenceGroup
import androidx.preference.SwitchPreferenceCompat
import dagger.hilt.android.AndroidEntryPoint
import me.wcy.music.R
import me.wcy.music.common.BaseMusicActivity
import me.wcy.music.consts.PreferenceName
import me.wcy.music.source.ThirdPartySourceDebugLogger
import me.wcy.music.source.ThirdPartySourceRuntime
import me.wcy.music.storage.preference.ConfigPreferences
import me.wcy.router.annotation.Route
import top.wangchenyan.common.R as CommonR
import top.wangchenyan.common.widget.TitleLayout

@Route("/debug/settings")
@AndroidEntryPoint
class DebugSettingsActivity : BaseMusicActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        findViewById<TitleLayout>(CommonR.id.common_title_layout)?.setTitleText("调试设置")
        supportFragmentManager.beginTransaction()
            .replace(R.id.fragment_container, DebugSettingsFragment())
            .commitAllowingStateLoss()
    }

    class DebugSettingsFragment : PreferenceFragmentCompat() {
        private val mainHandler = Handler(Looper.getMainLooper())

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceManager.sharedPreferencesName = PreferenceName.CONFIG
            addPreferencesFromResource(R.xml.preference_debug_setting)
            alignPreferencesLeft(preferenceScreen)
            sanitizeSourceSwitches()
            bindEditText(
                getString(R.string.setting_key_api_domain),
                ConfigPreferences.apiDomain,
                "修改后建议重启应用"
            )
            bindSwitch(
                getString(R.string.setting_key_third_party_source_enabled),
                ConfigPreferences.thirdPartySourceEnabled,
                "兼容落雪音乐音源"
            ) { enabled ->
                if (!enabled) {
                    ThirdPartySourceRuntime.clear()
                    ConfigPreferences.thirdPartySourceDebugLog = false
                }
                mainHandler.post { updateSwitchStates() }
            }
            bindSwitch(
                getString(R.string.setting_key_third_party_source_debug_log),
                ConfigPreferences.thirdPartySourceDebugLog,
                "会在 Download 目录写入音源调试日志"
            ) { enabled ->
                if (!enabled) {
                    ThirdPartySourceDebugLogger.reset()
                }
            }
            bindEditText(
                getString(R.string.setting_key_song_request_cookie),
                ConfigPreferences.songRequestCookie,
                "留空时使用当前登录用户 Cookie"
            )
            bindEditText(
                getString(R.string.setting_key_request_user_agent),
                ConfigPreferences.requestUserAgent
            )
            updateSwitchStates()
        }

        private fun alignPreferencesLeft(group: PreferenceGroup?) {
            group ?: return
            group.isIconSpaceReserved = false
            for (index in 0 until group.preferenceCount) {
                val preference = group.getPreference(index)
                preference.isIconSpaceReserved = false
                if (preference is PreferenceGroup) {
                    alignPreferencesLeft(preference)
                }
            }
        }

        private fun bindEditText(key: String, value: String, extraSummary: String = "") {
            val preference = findPreference<EditTextPreference>(key) ?: return
            preference.text = value
            preference.summary = buildSummary(value, extraSummary)
            preference.setOnPreferenceChangeListener { pref, newValue ->
                val text = newValue?.toString().orEmpty()
                pref.summary = buildSummary(text, extraSummary)
                true
            }
        }

        private fun buildSummary(value: String, extra: String): String {
            val display = value.ifEmpty { "未设置" }
            return if (extra.isEmpty()) display else "$display\n$extra"
        }

        private fun bindSwitch(
            key: String,
            value: Boolean,
            enabledSummary: String,
            onChanged: (Boolean) -> Unit = {}
        ) {
            val preference = findPreference<SwitchPreferenceCompat>(key) ?: return
            preference.isChecked = value
            preference.summary = buildSwitchSummary(value, enabledSummary)
            preference.setOnPreferenceChangeListener { pref, newValue ->
                val checked = newValue as? Boolean == true
                pref.summary = buildSwitchSummary(checked, enabledSummary)
                onChanged(checked)
                true
            }
        }

        private fun buildSwitchSummary(value: Boolean, enabledSummary: String): String {
            return if (value) enabledSummary else "已关闭"
        }

        private fun sanitizeSourceSwitches() {
            if (!ConfigPreferences.thirdPartySourceEnabled && ConfigPreferences.thirdPartySourceDebugLog) {
                ConfigPreferences.thirdPartySourceDebugLog = false
                ThirdPartySourceDebugLogger.reset()
            }
        }

        private fun updateSwitchStates() {
            val sourceSwitch = findPreference<SwitchPreferenceCompat>(
                getString(R.string.setting_key_third_party_source_enabled)
            )
            val sourceDebugSwitch = findPreference<SwitchPreferenceCompat>(
                getString(R.string.setting_key_third_party_source_debug_log)
            )
            val sourceEnabled = ConfigPreferences.thirdPartySourceEnabled
            sourceSwitch?.isChecked = sourceEnabled
            sourceSwitch?.summary = if (sourceEnabled) "兼容落雪音乐音源" else "已关闭"
            sourceDebugSwitch?.isChecked = ConfigPreferences.thirdPartySourceDebugLog
            sourceDebugSwitch?.isEnabled = sourceEnabled
            sourceDebugSwitch?.summary = if (sourceEnabled) {
                buildSwitchSummary(
                    ConfigPreferences.thirdPartySourceDebugLog,
                    "会在 Download 目录写入音源调试日志"
                )
            } else {
                "请先开启第三方音源"
            }
        }
    }
}
