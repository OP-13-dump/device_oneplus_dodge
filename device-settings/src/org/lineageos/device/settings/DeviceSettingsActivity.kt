/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings

import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import org.lineageos.device.settings.ui.AlertSliderScreen
import org.lineageos.device.settings.ui.AutoBrightnessScreen
import org.lineageos.device.settings.ui.BypassChargingScreen
import org.lineageos.device.settings.ui.ChargingScreen
import org.lineageos.device.settings.ui.CoreControlScreen
import org.lineageos.device.settings.ui.CpuKernelScreen
import org.lineageos.device.settings.ui.DisplayScreen
import org.lineageos.device.settings.ui.DodgeHubDashboard
import org.lineageos.device.settings.ui.GameBarScreen
import org.lineageos.device.settings.ui.GpuManagerScreen
import org.lineageos.device.settings.ui.HapticsScreen
import org.lineageos.device.settings.ui.PartsScaffold
import org.lineageos.device.settings.ui.SpeakerScreen
import org.lineageos.device.settings.ui.screens.AudioEffectsScreen
import org.lineageos.device.settings.ui.screens.DolbyAppProfilesScreen
import org.lineageos.device.settings.ui.screens.DolbyAutoEqScreen
import org.lineageos.device.settings.ui.screens.DolbyEqualizerScreen
import org.lineageos.device.settings.ui.theme.ExpressiveTheme

internal enum class PartsPage {
    DASHBOARD,
    GPU,
    CORE,
    GAME_BAR,
    CPU,
    DISPLAY,
    AUTO_BRIGHTNESS,
    CHARGING,
    BYPASS,
    SLIDER,
    HAPTICS,
    SPEAKER,
    AUDIO_EFFECTS,
    DOLBY_EQ,
    DOLBY_AUTOEQ,
    DOLBY_APP_PROFILES,
}

class DeviceSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val initial = parseInitialPage(
            intent.getStringExtra(Constants.EXTRA_INITIAL_PAGE) ?: aliasInitialPage(),
        )
        setContent {
            ExpressiveTheme {
                var page by rememberSaveable { mutableStateOf(initial) }
                val stateHolder = rememberSaveableStateHolder()
                val backToDashboard = { page = PartsPage.DASHBOARD }
                BackHandler(enabled = page != PartsPage.DASHBOARD) {
                    page = when (page) {
                        PartsPage.BYPASS -> PartsPage.CHARGING
                        PartsPage.CORE -> PartsPage.CPU
                        PartsPage.AUTO_BRIGHTNESS -> PartsPage.DISPLAY
                        PartsPage.DOLBY_EQ,
                        PartsPage.DOLBY_AUTOEQ,
                        PartsPage.DOLBY_APP_PROFILES -> PartsPage.AUDIO_EFFECTS
                        else -> PartsPage.DASHBOARD
                    }
                }
                stateHolder.SaveableStateProvider(page.name) {
                    when (page) {
                        PartsPage.DASHBOARD -> DodgeHubDashboard(::finish) { page = it }
                        PartsPage.GPU -> GpuManagerScreen(backToDashboard)
                        PartsPage.CORE -> CoreControlScreen { page = PartsPage.CPU }
                        PartsPage.GAME_BAR -> GameBarScreen(backToDashboard)
                        PartsPage.CPU -> CpuKernelScreen(
                            onBack = backToDashboard,
                            openCoreControl = { page = PartsPage.CORE },
                        )
                        PartsPage.DISPLAY -> DisplayScreen(
                            onBack = backToDashboard,
                            openAutoBrightness = { page = PartsPage.AUTO_BRIGHTNESS },
                        )
                        PartsPage.AUTO_BRIGHTNESS ->
                            AutoBrightnessScreen { page = PartsPage.DISPLAY }
                        PartsPage.CHARGING -> ChargingScreen(
                            onBack = backToDashboard,
                            openBypass = { page = PartsPage.BYPASS },
                        )
                        PartsPage.BYPASS -> BypassChargingScreen { page = PartsPage.CHARGING }
                        PartsPage.SLIDER -> AlertSliderScreen(backToDashboard)
                        PartsPage.HAPTICS -> HapticsScreen(backToDashboard)
                        PartsPage.SPEAKER -> SpeakerScreen(backToDashboard)
                        PartsPage.AUDIO_EFFECTS -> PartsScaffold(
                            title = R.string.audio_effects_title,
                            onBack = backToDashboard,
                        ) { padding ->
                            AudioEffectsScreen(
                                contentPadding = padding,
                                onOpenDolbyEqualizer = { page = PartsPage.DOLBY_EQ },
                                onOpenDolbyAutoEq = { page = PartsPage.DOLBY_AUTOEQ },
                                onOpenDolbyAppProfiles = { page = PartsPage.DOLBY_APP_PROFILES },
                            )
                        }
                        PartsPage.DOLBY_EQ -> PartsScaffold(
                            title = R.string.dolby_eq_title,
                            onBack = { page = PartsPage.AUDIO_EFFECTS },
                        ) { padding ->
                            DolbyEqualizerScreen(padding)
                        }
                        PartsPage.DOLBY_AUTOEQ -> PartsScaffold(
                            title = R.string.dolby_autoeq_title,
                            onBack = { page = PartsPage.AUDIO_EFFECTS },
                        ) { padding ->
                            DolbyAutoEqScreen(padding)
                        }
                        PartsPage.DOLBY_APP_PROFILES -> PartsScaffold(
                            title = R.string.app_profiles_title,
                            onBack = { page = PartsPage.AUDIO_EFFECTS },
                        ) { padding ->
                            DolbyAppProfilesScreen(padding)
                        }
                    }
                }
            }
        }
    }

    /** Page declared by the activity-alias used to launch us (Settings search entries). */
    private fun aliasInitialPage(): String? {
        val component = intent.component ?: return null
        if (component.className == javaClass.name) return null
        return try {
            packageManager.getActivityInfo(
                component,
                PackageManager.ComponentInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
            ).metaData?.getString(Constants.EXTRA_INITIAL_PAGE)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    }

    private fun parseInitialPage(raw: String?): PartsPage {
        if (raw == null) return PartsPage.DASHBOARD
        return try {
            PartsPage.valueOf(raw)
        } catch (_: IllegalArgumentException) {
            PartsPage.DASHBOARD
        }
    }
}
