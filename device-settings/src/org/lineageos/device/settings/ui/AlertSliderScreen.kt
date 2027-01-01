/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui

import android.content.pm.PackageManager
import android.text.TextUtils
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.preference.PreferenceManager
import org.lineageos.device.settings.Constants
import org.lineageos.device.settings.DeviceSettings
import org.lineageos.device.settings.R

@Composable
internal fun AlertSliderScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
    val res = context.resources

    var revision by remember { mutableIntStateOf(0) }
    val defaultUsage = remember { res.getString(R.string.config_defaultNotificationSliderUsage) }
    var usage by remember(revision) {
        mutableStateOf(prefs.getString(Constants.KEY_NOTIF_SLIDER_USAGE, defaultUsage) ?: defaultUsage)
    }

    val defaultsResId = DeviceSettings.getDefaultResIdForUsage(usage)
    val defaultActions = remember(usage) {
        if (defaultsResId != 0) res.getStringArray(defaultsResId) else arrayOf("0", "0", "0")
    }
    var actionTop by remember(revision, usage) {
        mutableStateOf(
            prefs.getString(Constants.KEY_NOTIF_SLIDER_ACTION_TOP, defaultActions.getOrElse(0) { "0" })
                ?: defaultActions.getOrElse(0) { "0" },
        )
    }
    var actionMid by remember(revision, usage) {
        mutableStateOf(
            prefs.getString(Constants.KEY_NOTIF_SLIDER_ACTION_MIDDLE, defaultActions.getOrElse(1) { "0" })
                ?: defaultActions.getOrElse(1) { "0" },
        )
    }
    var actionBot by remember(revision, usage) {
        mutableStateOf(
            prefs.getString(Constants.KEY_NOTIF_SLIDER_ACTION_BOTTOM, defaultActions.getOrElse(2) { "0" })
                ?: defaultActions.getOrElse(2) { "0" },
        )
    }

    val usageEntries = stringArrayResource(R.array.notification_slider_usage_entries)
    val usageValues = stringArrayResource(R.array.notification_slider_usage_entry_values)
    val usageOptions = usageValues.zip(usageEntries)

    val (actionEntriesId, actionValuesId) = when (usage) {
        Constants.NOTIF_SLIDER_FOR_NOTIFICATION ->
            R.array.notification_slider_mode_entries to R.array.notification_slider_mode_entry_values
        Constants.NOTIF_SLIDER_FOR_FLASHLIGHT ->
            R.array.notification_slider_flashlight_entries to R.array.notification_slider_flashlight_entry_values
        Constants.NOTIF_SLIDER_FOR_BRIGHTNESS ->
            R.array.notification_slider_brightness_entries to R.array.notification_slider_brightness_entry_values
        Constants.NOTIF_SLIDER_FOR_ROTATION ->
            R.array.notification_slider_rotation_entries to R.array.notification_slider_rotation_entry_values
        Constants.NOTIF_SLIDER_FOR_RINGER ->
            R.array.notification_slider_ringer_entries to R.array.notification_slider_ringer_entry_values
        Constants.NOTIF_SLIDER_FOR_NOTIFICATION_RINGER ->
            R.array.notification_ringer_slider_mode_entries to R.array.notification_ringer_slider_mode_entry_values
        else ->
            R.array.notification_slider_applaunch_entries to R.array.notification_slider_applaunch_entry_values
    }
    val actionEntries = stringArrayResource(actionEntriesId)
    val actionValues = stringArrayResource(actionValuesId)
    val actionOptions = actionValues.zip(actionEntries)

    var pickingAppKey by remember { mutableStateOf<String?>(null) }

    fun pushBroadcast(u: String, t: String, m: String, b: String) {
        DeviceSettings.sendUpdateBroadcast(
            context,
            u.toInt(),
            intArrayOf(t.toInt(), m.toInt(), b.toInt()),
        )
    }

    fun appLabelFor(key: String): String {
        val pkg = prefs.getString(key, "").orEmpty()
        if (TextUtils.isEmpty(pkg)) return context.getString(R.string.notification_slider_app_none)
        return try {
            val pm = context.packageManager
            pm.getApplicationInfo(pkg, PackageManager.ApplicationInfoFlags.of(0)).loadLabel(pm).toString()
        } catch (_: PackageManager.NameNotFoundException) {
            context.getString(R.string.notification_slider_app_none)
        }
    }

    PartsScaffold(R.string.notification_slider_title, onBack) { padding ->
        ScrollControls(padding) {
            SegmentedControlSection(stringResource(R.string.notification_slider_category_title)) {
                item {
                    OptionRow(
                        title = stringResource(R.string.notification_slider_usage_title),
                        summary = usageOptions.firstOrNull { it.first == usage }?.second.orEmpty(),
                        options = usageOptions,
                        value = usage,
                        enabled = true,
                        iconRes = R.drawable.ic_slider,
                    ) { newUsage ->
                        val newDefaultsId = DeviceSettings.getDefaultResIdForUsage(newUsage)
                        val defs = if (newDefaultsId != 0) res.getStringArray(newDefaultsId) else arrayOf("0", "0", "0")
                        val t = defs.getOrElse(0) { "0" }
                        val m = defs.getOrElse(1) { "0" }
                        val b = defs.getOrElse(2) { "0" }
                        prefs.edit()
                            .putString(Constants.KEY_NOTIF_SLIDER_USAGE, newUsage)
                            .putString(Constants.KEY_NOTIF_SLIDER_ACTION_TOP, t)
                            .putString(Constants.KEY_NOTIF_SLIDER_ACTION_MIDDLE, m)
                            .putString(Constants.KEY_NOTIF_SLIDER_ACTION_BOTTOM, b)
                            .commit()
                        usage = newUsage
                        actionTop = t
                        actionMid = m
                        actionBot = b
                        pushBroadcast(newUsage, t, m, b)
                        revision++
                    }
                }

                if (usage == Constants.NOTIF_SLIDER_FOR_APPLAUNCH) {
                    item {
                        ControlRow(
                            title = stringResource(R.string.notification_slider_top_position),
                            summary = appLabelFor(Constants.KEY_NOTIF_SLIDER_APP_TOP),
                            iconRes = R.drawable.ic_up_icon,
                            onClick = { pickingAppKey = Constants.KEY_NOTIF_SLIDER_APP_TOP },
                        )
                    }
                    item {
                        ControlRow(
                            title = stringResource(R.string.notification_slider_middle_position),
                            summary = appLabelFor(Constants.KEY_NOTIF_SLIDER_APP_MIDDLE),
                            iconRes = R.drawable.ic_middle_icon,
                            onClick = { pickingAppKey = Constants.KEY_NOTIF_SLIDER_APP_MIDDLE },
                        )
                    }
                    item {
                        ControlRow(
                            title = stringResource(R.string.notification_slider_bottom_position),
                            summary = appLabelFor(Constants.KEY_NOTIF_SLIDER_APP_BOTTOM),
                            iconRes = R.drawable.ic_down_icon,
                            onClick = { pickingAppKey = Constants.KEY_NOTIF_SLIDER_APP_BOTTOM },
                        )
                    }
                } else {
                    item {
                        OptionRow(
                            title = stringResource(R.string.notification_slider_top_position),
                            summary = actionOptions.firstOrNull { it.first == actionTop }?.second.orEmpty(),
                            options = actionOptions,
                            value = actionTop,
                            enabled = true,
                            iconRes = R.drawable.ic_up_icon,
                        ) { value ->
                            prefs.edit().putString(Constants.KEY_NOTIF_SLIDER_ACTION_TOP, value).commit()
                            actionTop = value
                            pushBroadcast(usage, value, actionMid, actionBot)
                        }
                    }
                    item {
                        OptionRow(
                            title = stringResource(R.string.notification_slider_middle_position),
                            summary = actionOptions.firstOrNull { it.first == actionMid }?.second.orEmpty(),
                            options = actionOptions,
                            value = actionMid,
                            enabled = true,
                            iconRes = R.drawable.ic_middle_icon,
                        ) { value ->
                            prefs.edit().putString(Constants.KEY_NOTIF_SLIDER_ACTION_MIDDLE, value).commit()
                            actionMid = value
                            pushBroadcast(usage, actionTop, value, actionBot)
                        }
                    }
                    item {
                        OptionRow(
                            title = stringResource(R.string.notification_slider_bottom_position),
                            summary = actionOptions.firstOrNull { it.first == actionBot }?.second.orEmpty(),
                            options = actionOptions,
                            value = actionBot,
                            enabled = true,
                            iconRes = R.drawable.ic_down_icon,
                        ) { value ->
                            prefs.edit().putString(Constants.KEY_NOTIF_SLIDER_ACTION_BOTTOM, value).commit()
                            actionBot = value
                            pushBroadcast(usage, actionTop, actionMid, value)
                        }
                    }
                }
            }
        }
    }

    pickingAppKey?.let { key ->
        AppPickerDialog(
            title = stringResource(R.string.notification_slider_app_dialog_title),
            showClearButton = true,
            onClear = {
                prefs.edit().putString(key, "").commit()
                pushBroadcast(usage, actionTop, actionMid, actionBot)
                revision++
            },
            onDismiss = { pickingAppKey = null },
            onSelect = { app ->
                prefs.edit().putString(key, app.packageName).commit()
                pushBroadcast(usage, actionTop, actionMid, actionBot)
                pickingAppKey = null
                revision++
            },
        )
    }
}
