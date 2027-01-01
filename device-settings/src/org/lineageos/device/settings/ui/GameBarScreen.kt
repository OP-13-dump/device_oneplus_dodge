/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui

import android.app.AppOpsManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Process
import android.provider.Settings
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.preference.PreferenceManager
import org.lineageos.device.settings.Constants
import org.lineageos.device.settings.R
import org.lineageos.device.settings.gamebar.GameBar
import org.lineageos.device.settings.gamebar.GameBarMonitorService
import org.lineageos.device.settings.gamebar.GameDataExport
import org.lineageos.device.settings.utils.AppListManager

@Composable
internal fun GameBarScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val appContext = context.applicationContext
    val prefs = remember(appContext) { PreferenceManager.getDefaultSharedPreferences(appContext) }
    val gameBar = remember(appContext) { GameBar.getInstance(appContext) }

    var revision by remember { mutableIntStateOf(0) }
    var canOverlay by remember { mutableStateOf(Settings.canDrawOverlays(appContext)) }
    var hasUsageAccess by remember { mutableStateOf(checkUsageStatsPermission(appContext)) }

    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                canOverlay = Settings.canDrawOverlays(appContext)
                hasUsageAccess = checkUsageStatsPermission(appContext)
                revision++
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }

    val appListManager = remember(appContext) {
        AppListManager(appContext, Constants.KEY_GAMEBAR_AUTO_APPS) {
            GameBarMonitorService.notifyStateChanged(appContext)
            revision++
        }
    }

    var masterEnabled by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_enable", false)) }
    var showFps by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_fps_enable", false)) }
    var showBattTemp by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_temp_enable", false)) }
    var showCpuUsage by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_cpu_usage_enable", false)) }
    var showCpuClock by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_cpu_clock_enable", false)) }
    var showCpuTemp by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_cpu_temp_enable", false)) }
    var showRam by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_ram_enable", false)) }
    var showGpuUsage by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_gpu_usage_enable", false)) }
    var showGpuClock by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_gpu_clock_enable", false)) }
    var showGpuTemp by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_gpu_temp_enable", false)) }

    var position by remember(revision) { mutableStateOf(prefs.getString("game_bar_position", "top_left") ?: "top_left") }
    var splitMode by remember(revision) { mutableStateOf(prefs.getString("game_bar_split_mode", "stacked") ?: "stacked") }
    var textSize by remember(revision) { mutableIntStateOf(prefs.getInt("game_bar_text_size", 16)) }
    var bgAlpha by remember(revision) { mutableIntStateOf(prefs.getInt("game_bar_background_alpha", 128)) }
    var cornerRadius by remember(revision) { mutableIntStateOf(prefs.getInt("game_bar_corner_radius", 16)) }
    var overlayPadding by remember(revision) { mutableIntStateOf(prefs.getInt("game_bar_padding", 12)) }
    var itemSpacing by remember(revision) { mutableIntStateOf(prefs.getInt("game_bar_item_spacing", 8)) }
    var titleColor by remember(revision) { mutableStateOf(prefs.getString("game_bar_title_color", "#FFFFFF") ?: "#FFFFFF") }
    var valueColor by remember(revision) { mutableStateOf(prefs.getString("game_bar_value_color", "#4CAF50") ?: "#4CAF50") }
    var updateInterval by remember(revision) { mutableStateOf(prefs.getString("game_bar_update_interval", "1000") ?: "1000") }

    var singleTapToggle by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_single_tap_toggle", false)) }
    var doubleTapCapture by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_doubletap_capture", false)) }
    var longPressEnable by remember(revision) { mutableStateOf(prefs.getBoolean("game_bar_longpress_enable", false)) }
    var longPressTimeout by remember(revision) { mutableStateOf(prefs.getString("game_bar_longpress_timeout", "1000") ?: "1000") }

    val packages = remember(revision) {
        appListManager.refreshAppList()
        appListManager.appList.keys.sorted().map { resolveAppItem(appContext, it) }
    }
    var showPicker by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<InstalledAppItem?>(null) }

    val positionOptions = stringArrayResource(R.array.game_bar_position_values)
        .zip(stringArrayResource(R.array.game_bar_position_entries))
    val splitOptions = stringArrayResource(R.array.game_bar_split_mode_values)
        .zip(stringArrayResource(R.array.game_bar_split_mode_entries))
    val colorOptions = stringArrayResource(R.array.game_bar_color_values)
        .zip(stringArrayResource(R.array.game_bar_color_entries))
    val intervalOptions = stringArrayResource(R.array.game_bar_update_interval_values)
        .zip(stringArrayResource(R.array.game_bar_update_interval_entries))
    val longPressOptions = stringArrayResource(R.array.game_bar_longpress_timeout_values)
        .zip(stringArrayResource(R.array.game_bar_longpress_timeout_entries))

    PartsScaffold(R.string.game_bar_title, onBack) { padding ->
        ScrollControls(padding) {
            MasterSwitchCard(
                title = stringResource(R.string.game_bar_enable),
                summary = if (!canOverlay) stringResource(R.string.overlay_permission_required) else null,
                checked = masterEnabled,
                iconRes = R.drawable.ic_game_bar,
            ) { enabled ->
                if (enabled && !Settings.canDrawOverlays(appContext)) {
                    Toast.makeText(appContext, R.string.overlay_permission_required, Toast.LENGTH_SHORT).show()
                    context.startActivity(
                        Intent(
                            Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                            Uri.parse("package:" + appContext.packageName),
                        ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                    return@MasterSwitchCard
                }
                prefs.edit().putBoolean("game_bar_enable", enabled).apply()
                masterEnabled = enabled
                if (enabled) {
                    gameBar.applyPreferences()
                    gameBar.show()
                } else {
                    gameBar.hide()
                }
            }

            // Applications
            SegmentedControlSection(stringResource(R.string.game_bar_applications)) {
                if (!hasUsageAccess) {
                    item {
                        ControlRow(
                            title = stringResource(R.string.usage_access_required_title),
                            summary = stringResource(R.string.usage_access_required_summary),
                            onClick = {
                                context.startActivity(
                                    Intent(Settings.ACTION_USAGE_ACCESS_SETTINGS)
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                                )
                            },
                        )
                    }
                }
                item {
                    ControlRow(
                        title = stringResource(R.string.add_app),
                        summary = stringResource(R.string.game_bar_add_packages_summary),
                        iconRes = R.drawable.ic_add,
                        onClick = { showPicker = true },
                    )
                }
                packages.forEach { app ->
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { deleteCandidate = app }
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            if (app.icon != null) {
                                Image(
                                    bitmap = app.icon.asImageBitmap(),
                                    contentDescription = null,
                                    modifier = Modifier.size(32.dp),
                                )
                            }
                            Column(Modifier.weight(1f)) {
                                Text(app.label, style = MaterialTheme.typography.bodyLarge)
                                Text(
                                    app.packageName,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                            IconButton(onClick = { deleteCandidate = app }) {
                                Icon(
                                    Icons.Default.Delete,
                                    contentDescription = stringResource(R.string.delete),
                                )
                            }
                        }
                    }
                }
            }

            // Stats Display
            ControlSection(stringResource(R.string.game_bar_stats_display)) {
                SwitchRow(
                    stringResource(R.string.game_bar_fps_enable),
                    stringResource(R.string.game_bar_fps_enable_summary),
                    showFps,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_fps_enable", v).apply()
                    showFps = v
                    gameBar.setShowFps(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_temp_enable),
                    stringResource(R.string.game_bar_temp_enable_summary),
                    showBattTemp,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_temp_enable", v).apply()
                    showBattTemp = v
                    gameBar.setShowBatteryTemp(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_cpu_usage_enable),
                    stringResource(R.string.game_bar_cpu_usage_enable_summary),
                    showCpuUsage,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_cpu_usage_enable", v).apply()
                    showCpuUsage = v
                    gameBar.setShowCpuUsage(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_cpu_clock_enable),
                    stringResource(R.string.game_bar_cpu_clock_enable_summary),
                    showCpuClock,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_cpu_clock_enable", v).apply()
                    showCpuClock = v
                    gameBar.setShowCpuClock(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_cpu_temp_enable),
                    stringResource(R.string.game_bar_cpu_temp_enable_summary),
                    showCpuTemp,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_cpu_temp_enable", v).apply()
                    showCpuTemp = v
                    gameBar.setShowCpuTemp(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_ram_enable),
                    stringResource(R.string.game_bar_ram_enable_summary),
                    showRam,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_ram_enable", v).apply()
                    showRam = v
                    gameBar.setShowRam(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_gpu_usage_enable),
                    stringResource(R.string.game_bar_gpu_usage_enable_summary),
                    showGpuUsage,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_gpu_usage_enable", v).apply()
                    showGpuUsage = v
                    gameBar.setShowGpuUsage(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_gpu_clock_enable),
                    stringResource(R.string.game_bar_gpu_clock_enable_summary),
                    showGpuClock,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_gpu_clock_enable", v).apply()
                    showGpuClock = v
                    gameBar.setShowGpuClock(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_gpu_temp_enable),
                    stringResource(R.string.game_bar_gpu_temp_enable_summary),
                    showGpuTemp,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_gpu_temp_enable", v).apply()
                    showGpuTemp = v
                    gameBar.setShowGpuTemp(v)
                }
            }

            // UI Customization
            ControlSection(stringResource(R.string.game_bar_ui_customization)) {
                OptionRow(
                    title = stringResource(R.string.game_bar_position),
                    summary = positionOptions.firstOrNull { it.first == position }?.second
                        ?: stringResource(R.string.game_bar_position_summary),
                    options = positionOptions,
                    value = position,
                    enabled = true,
                ) { v ->
                    prefs.edit().putString("game_bar_position", v).apply()
                    position = v
                    gameBar.updatePosition(v)
                }
                SettingDivider()
                ControlRow(
                    title = stringResource(R.string.game_bar_reset_position),
                    summary = stringResource(R.string.game_bar_reset_position_summary),
                    onClick = {
                        prefs.edit()
                            .remove("game_bar_dragged_x")
                            .remove("game_bar_dragged_y")
                            .putString("game_bar_position", "top_left")
                            .apply()
                        position = "top_left"
                        gameBar.updatePosition("top_left")
                    },
                )
                SettingDivider()
                OptionRow(
                    title = stringResource(R.string.game_bar_split_mode),
                    summary = splitOptions.firstOrNull { it.first == splitMode }?.second
                        ?: stringResource(R.string.game_bar_split_mode_summary),
                    options = splitOptions,
                    value = splitMode,
                    enabled = true,
                ) { v ->
                    prefs.edit().putString("game_bar_split_mode", v).apply()
                    splitMode = v
                    gameBar.updateSplitMode(v)
                }
                SettingDivider()
                SliderRow(
                    title = stringResource(R.string.game_bar_text_size),
                    summary = stringResource(R.string.game_bar_text_size_summary),
                    value = textSize,
                    valueRange = 10..24,
                ) { v ->
                    prefs.edit().putInt("game_bar_text_size", v).apply()
                    textSize = v
                    gameBar.updateTextSize(v)
                }
                SettingDivider()
                SliderRow(
                    title = stringResource(R.string.game_bar_background_alpha),
                    summary = stringResource(R.string.game_bar_background_alpha_summary),
                    value = bgAlpha,
                    valueRange = 0..255,
                ) { v ->
                    prefs.edit().putInt("game_bar_background_alpha", v).apply()
                    bgAlpha = v
                    gameBar.updateBackgroundAlpha(v)
                }
                SettingDivider()
                SliderRow(
                    title = stringResource(R.string.game_bar_corner_radius),
                    summary = stringResource(R.string.game_bar_corner_radius_summary),
                    value = cornerRadius,
                    valueRange = 0..32,
                ) { v ->
                    prefs.edit().putInt("game_bar_corner_radius", v).apply()
                    cornerRadius = v
                    gameBar.updateCornerRadius(v)
                }
                SettingDivider()
                SliderRow(
                    title = stringResource(R.string.game_bar_padding),
                    summary = stringResource(R.string.game_bar_padding_summary),
                    value = overlayPadding,
                    valueRange = 4..24,
                ) { v ->
                    prefs.edit().putInt("game_bar_padding", v).apply()
                    overlayPadding = v
                    gameBar.updatePadding(v)
                }
                SettingDivider()
                SliderRow(
                    title = stringResource(R.string.game_bar_item_spacing),
                    summary = stringResource(R.string.game_bar_item_spacing_summary),
                    value = itemSpacing,
                    valueRange = 0..16,
                ) { v ->
                    prefs.edit().putInt("game_bar_item_spacing", v).apply()
                    itemSpacing = v
                    gameBar.updateItemSpacing(v)
                }
                SettingDivider()
                OptionRow(
                    title = stringResource(R.string.game_bar_title_color),
                    summary = colorOptions.firstOrNull { it.first == titleColor }?.second
                        ?: stringResource(R.string.game_bar_title_color_summary),
                    options = colorOptions,
                    value = titleColor,
                    enabled = true,
                ) { hex ->
                    if (gameBar.isValidHexColor(hex)) {
                        prefs.edit().putString("game_bar_title_color", hex).apply()
                        titleColor = hex
                        gameBar.updateTitleColor(hex)
                    }
                }
                SettingDivider()
                OptionRow(
                    title = stringResource(R.string.game_bar_value_color),
                    summary = colorOptions.firstOrNull { it.first == valueColor }?.second
                        ?: stringResource(R.string.game_bar_value_color_summary),
                    options = colorOptions,
                    value = valueColor,
                    enabled = true,
                ) { hex ->
                    if (gameBar.isValidHexColor(hex)) {
                        prefs.edit().putString("game_bar_value_color", hex).apply()
                        valueColor = hex
                        gameBar.updateValueColor(hex)
                    }
                }
                SettingDivider()
                OptionRow(
                    title = stringResource(R.string.game_bar_update_interval),
                    summary = intervalOptions.firstOrNull { it.first == updateInterval }?.second
                        ?: stringResource(R.string.game_bar_update_interval_summary),
                    options = intervalOptions,
                    value = updateInterval,
                    enabled = true,
                ) { v ->
                    prefs.edit().putString("game_bar_update_interval", v).apply()
                    updateInterval = v
                    gameBar.updateUpdateInterval(v)
                }
            }

            // Gestures
            ControlSection(stringResource(R.string.game_bar_gestures)) {
                SwitchRow(
                    stringResource(R.string.game_bar_single_tap_toggle),
                    stringResource(R.string.game_bar_single_tap_toggle_summary),
                    singleTapToggle,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_single_tap_toggle", v).apply()
                    singleTapToggle = v
                    gameBar.setSingleTapToggleEnabled(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_doubletap_capture),
                    stringResource(R.string.game_bar_doubletap_capture_summary),
                    doubleTapCapture,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_doubletap_capture", v).apply()
                    doubleTapCapture = v
                    gameBar.setDoubleTapCaptureEnabled(v)
                }
                SettingDivider()
                SwitchRow(
                    stringResource(R.string.game_bar_longpress_enable),
                    stringResource(R.string.game_bar_longpress_enable_summary),
                    longPressEnable,
                ) { v ->
                    prefs.edit().putBoolean("game_bar_longpress_enable", v).apply()
                    longPressEnable = v
                    gameBar.setLongPressEnabled(v)
                }
                SettingDivider()
                OptionRow(
                    title = stringResource(R.string.game_bar_longpress_timeout),
                    summary = longPressOptions.firstOrNull { it.first == longPressTimeout }?.second
                        ?: stringResource(R.string.game_bar_longpress_timeout_summary),
                    options = longPressOptions,
                    value = longPressTimeout,
                    enabled = longPressEnable,
                ) { v ->
                    prefs.edit().putString("game_bar_longpress_timeout", v).apply()
                    longPressTimeout = v
                    gameBar.setLongPressThresholdMs(v.toLong())
                }
            }

            // Data Capture
            SegmentedControlSection(stringResource(R.string.game_bar_data_capture)) {
                item {
                    ControlRow(
                        stringResource(R.string.game_bar_capture_start),
                        stringResource(R.string.game_bar_capture_start_summary),
                        onClick = { GameDataExport.getInstance().startCapture() },
                    )
                }
                item {
                    ControlRow(
                        stringResource(R.string.game_bar_capture_stop),
                        stringResource(R.string.game_bar_capture_stop_summary),
                        onClick = { GameDataExport.getInstance().stopCapture() },
                    )
                }
                item {
                    ControlRow(
                        stringResource(R.string.game_bar_capture_export),
                        stringResource(R.string.game_bar_capture_export_summary),
                        onClick = { GameDataExport.getInstance().exportDataToCsv() },
                    )
                }
            }

            InfoCard(stringResource(R.string.game_bar_intro), R.drawable.ic_game_bar)
        }
    }

    if (showPicker) {
        AppPickerDialog(
            title = stringResource(R.string.add_app),
            excludedPackages = appListManager.appList.keys,
            onDismiss = { showPicker = false },
            onSelect = { app ->
                appListManager.addApp(app.packageName)
                showPicker = false
                revision++
            },
        )
    }

    deleteCandidate?.let { app ->
        AlertDialog(
            onDismissRequest = { deleteCandidate = null },
            title = { Text(stringResource(R.string.delete)) },
            text = { Text(stringResource(R.string.delete_message)) },
            confirmButton = {
                TextButton(onClick = {
                    appListManager.removeApp(app.packageName)
                    deleteCandidate = null
                    revision++
                }) {
                    Text(stringResource(android.R.string.ok))
                }
            },
            dismissButton = {
                TextButton(onClick = { deleteCandidate = null }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

private fun checkUsageStatsPermission(context: Context): Boolean {
    val appOps = context.getSystemService(Context.APP_OPS_SERVICE) as? AppOpsManager ?: return false
    val mode = appOps.checkOpNoThrow(
        AppOpsManager.OPSTR_GET_USAGE_STATS,
        Process.myUid(),
        context.packageName,
    )
    return mode == AppOpsManager.MODE_ALLOWED
}
