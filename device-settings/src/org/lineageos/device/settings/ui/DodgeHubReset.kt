/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui

import android.content.Context
import android.util.Log
import androidx.preference.PreferenceManager
import org.lineageos.device.settings.Constants
import org.lineageos.device.settings.DeviceSettings
import org.lineageos.device.settings.R
import org.lineageos.device.settings.brightness.AutoBrightness
import org.lineageos.device.settings.bypasschrg.BypassChargingController
import org.lineageos.device.settings.bypasschrg.BypassChargingManager
import org.lineageos.device.settings.charging.PdModeController
import org.lineageos.device.settings.display.DisplayModeController
import org.lineageos.device.settings.display.SaturationController
import org.lineageos.device.settings.display.SunlightBoostController
import org.lineageos.device.settings.fastcharge.FastChargeController
import org.lineageos.device.settings.gamebar.GameBar
import org.lineageos.device.settings.gamebar.GameBarMonitorService
import org.lineageos.device.settings.haptics.OHapticsController
import org.lineageos.device.settings.kernel.KernelController
import org.lineageos.device.settings.otg.OtgController

private const val TAG = "DodgeHubReset"

/**
 * Restores every Dodge Hub hardware and preference setting to its default value.
 * Safe to call from a background worker thread; individual failures are logged
 * without aborting the remaining subsystems.
 */
internal fun resetAllDodgeHubSettings(context: Context): Boolean {
    val appContext = context.applicationContext
    val prefs = PreferenceManager.getDefaultSharedPreferences(appContext)
    val res = appContext.resources

    fun safe(name: String, block: () -> Unit) {
        try {
            block()
        } catch (e: RuntimeException) {
            Log.w(TAG, "Failed to reset $name", e)
        }
    }

    // 1. CPU, GPU, Core Control, ZRAM, apply-on-boot
    safe("kernel") { KernelController.resetAll(appContext) }

    // 2. Display Labs & Auto Brightness
    safe("saturation") { SaturationController.set(appContext, SaturationController.DEFAULT) }
    safe("display_modes") {
        val display = DisplayModeController.getInstance(appContext)
        display.disablePwm()
        display.disableHbm()
        display.broadcastStateChange()
    }
    safe("sunlight_boost") {
        prefs.edit().putBoolean(Constants.KEY_SUNLIGHT_BOOST, true).commit()
        SunlightBoostController.getInstance(appContext).updateState()
    }
    safe("auto_brightness") { AutoBrightness.resetAll(appContext) }

    // 3. Charging & Bypass Charging
    safe("pd_mode") {
        PdModeController.getInstance(appContext).setMode(Constants.PD_MODE_AUTOMATIC)
    }
    safe("charging_speed") {
        FastChargeController.getInstance(appContext)
            .setChargingSpeedMode(Constants.CHARGING_SPEED_DEFAULT)
    }
    safe("bypass_charging") {
        val bypass = BypassChargingController.getInstance(appContext)
        bypass.disableBypassCharging()
        bypass.setBypassChargingTarget(Constants.BYPASS_TARGET_DEFAULT)
        prefs.edit().remove(Constants.KEY_BYPASS_CHARGING_APPS).commit()
        BypassChargingManager.notifyStateChanged(appContext, bypass.state)
    }

    // 4. Alert Slider
    safe("alert_slider") {
        val defaultUsage = res.getString(R.string.config_defaultNotificationSliderUsage)
        val defaultsResId = DeviceSettings.getDefaultResIdForUsage(defaultUsage)
        val defs = if (defaultsResId != 0) res.getStringArray(defaultsResId) else arrayOf("0", "0", "0")
        val top = defs.getOrElse(0) { "0" }
        val mid = defs.getOrElse(1) { "0" }
        val bot = defs.getOrElse(2) { "0" }
        prefs.edit()
            .putString(Constants.KEY_NOTIF_SLIDER_USAGE, defaultUsage)
            .putString(Constants.KEY_NOTIF_SLIDER_ACTION_TOP, top)
            .putString(Constants.KEY_NOTIF_SLIDER_ACTION_MIDDLE, mid)
            .putString(Constants.KEY_NOTIF_SLIDER_ACTION_BOTTOM, bot)
            .remove(Constants.KEY_NOTIF_SLIDER_APP_TOP)
            .remove(Constants.KEY_NOTIF_SLIDER_APP_MIDDLE)
            .remove(Constants.KEY_NOTIF_SLIDER_APP_BOTTOM)
            .commit()
        DeviceSettings.sendUpdateBroadcast(
            appContext,
            defaultUsage.toInt(),
            intArrayOf(top.toInt(), mid.toInt(), bot.toInt()),
        )
    }

    // 5. O-Haptics
    safe("haptics") {
        val haptics = OHapticsController(appContext)
        haptics.isSystemHapticsEnabled = true
        haptics.isKeyboardHapticsEnabled = true
        OHapticsController.setTouchStrength(OHapticsController.TOUCH_STRENGTH_DEFAULT)
        OHapticsController.setVibrationStrength(OHapticsController.VIB_STRENGTH_DEFAULT)
        OHapticsController.setStyle(OHapticsController.STYLE_DEFAULT)
    }

    // 6. GameBar
    safe("game_bar") {
        val editor = prefs.edit()
        for (key in prefs.all.keys) {
            if (key.startsWith("game_bar_")) editor.remove(key)
        }
        editor.remove(Constants.KEY_GAMEBAR_AUTO_APPS).commit()
        val gameBar = GameBar.getInstance(appContext)
        gameBar.hide()
        gameBar.applyPreferences()
        GameBarMonitorService.notifyStateChanged(appContext)
    }

    // 7. USB OTG
    safe("otg") { OtgController.setEnabled(appContext, false) }

    return true
}
