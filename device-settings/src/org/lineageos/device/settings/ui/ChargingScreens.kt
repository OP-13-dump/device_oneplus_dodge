/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui

import android.text.TextUtils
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import android.os.ServiceManager
import vendor.lineage.health.IChargingControl
import org.lineageos.device.settings.Constants
import org.lineageos.device.settings.R
import org.lineageos.device.settings.bypasschrg.BypassChargingController
import org.lineageos.device.settings.bypasschrg.BypassChargingManager
import org.lineageos.device.settings.charging.PdModeController
import org.lineageos.device.settings.fastcharge.FastChargeController
import org.lineageos.device.settings.utils.AppListManager
import org.lineageos.device.settings.utils.FileUtils
import java.util.Locale

private data class ChargingStatusRow(val label: String, val value: String)

private data class ChargingSnapshot(
    val pdSupported: Boolean = false,
    val pdMode: String = Constants.PD_MODE_AUTOMATIC,
    val speedSupported: Boolean = false,
    val speedMode: String = Constants.CHARGING_SPEED_DEFAULT,
    val bypassSummary: String = "",
    val rows: List<ChargingStatusRow> = emptyList(),
)

@Composable
internal fun ChargingScreen(
    onBack: () -> Unit,
    openBypass: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val pdController = remember(context) { PdModeController.getInstance(context) }
    val fastController = remember(context) { FastChargeController.getInstance(context) }
    val bypassController = remember(context) { BypassChargingController.getInstance(context) }
    val action = rememberHardwareAction()
    var revision by remember { mutableIntStateOf(0) }

    val snapshot = liveSnapshot(ChargingSnapshot(), intervalMs = 1000L, refreshKey = revision) {
        val pdMode = pdController.mode
        val pdLabel = when (pdMode) {
            Constants.PD_MODE_FIXED -> context.getString(R.string.pd_mode_fixed)
            Constants.PD_MODE_5V -> context.getString(R.string.pd_mode_5v)
            else -> context.getString(R.string.pd_mode_automatic)
        }
        val bypass = bypassController.state
        val bypassText = when {
            bypass.globalStatus == Constants.BYPASS_ON
                || (bypass.activeApp != null && bypass.currentLevel >= bypass.targetLevel) ->
                context.getString(R.string.bypass_charging_enabled)
            bypass.globalStatus == Constants.BYPASS_WAITING || bypass.activeApp != null ->
                String.format(Locale.US, "Waiting · %d%%", bypass.targetLevel)
            else -> context.getString(R.string.bypass_charging_disabled)
        }

        val protocol = readText(Constants.NODE_CHARGER_PROTOCOL, "Not connected")
        val contract = readPair(Constants.NODE_PD_CONTRACT)
        val input = readPair(Constants.NODE_CHARGING_INPUT)
        val pdAvailMw = readInt(Constants.NODE_PD_AVAILABLE_POWER, 0)
        val adapterMw = readInt(Constants.NODE_ADAPTER_POWER, 0)
        val battCurrentMa = readInt(Constants.NODE_BATTERY_CURRENT, 0)
        val battTempDeciC = readInt(Constants.NODE_BATTERY_TEMP, Int.MIN_VALUE)

        val contractText = formatVi(contract[0], contract[1])
        val availW = (if (pdAvailMw > 0) pdAvailMw else adapterMw) / 1000.0
        val availText = if (availW > 0.0) String.format(Locale.US, "%.1f W", availW) else "—"
        val inputValid = input[0] > 0 && kotlin.math.abs(input[1]) >= 50
        val drawW: Double
        val inputText: String
        if (inputValid) {
            inputText = formatVi(input[0], input[1])
            drawW = (input[0] * kotlin.math.abs(input[1]).toDouble()) / 1_000_000.0
        } else if (input[0] > 0 && battCurrentMa < -50) {
            val battUv = readInt(Constants.NODE_BATTERY_VOLTAGE, 0)
            val battMv = if (battUv > 0) battUv / 1000 else 8000
            drawW = (battMv * kotlin.math.abs(battCurrentMa).toDouble()) / 1_000_000.0 / 0.90
            val estMa = ((drawW * 1_000_000.0) / input[0]).toInt()
            inputText = formatVi(input[0], estMa)
        } else if (input[0] > 0) {
            inputText = String.format(Locale.US, "%.2f V · current unavailable", input[0] / 1000.0)
            drawW = 0.0
        } else {
            inputText = "Not reported"
            drawW = 0.0
        }
        val drawText = if (drawW > 0.0) String.format(Locale.US, "%.1f W", drawW) else "Not reported"
        val batteryText = String.format(Locale.US, "%+.2f A", -battCurrentMa / 1000.0)
        val tempText = if (battTempDeciC != Int.MIN_VALUE) {
            String.format(Locale.US, "%.1f °C", battTempDeciC / 10.0)
        } else {
            "Not reported"
        }
        val limitText = try {
            val binder = ServiceManager.checkService("vendor.lineage.health.IChargingControl/default")
            val cc = if (binder != null) IChargingControl.Stub.asInterface(binder) else null
            if (cc != null && !cc.chargingEnabled) {
                "Active"
            } else {
                "Disabled"
            }
        } catch (_: Exception) {
            "Disabled"
        }

        ChargingSnapshot(
            pdSupported = pdController.isSupported,
            pdMode = pdMode,
            speedSupported = fastController.isSupported,
            speedMode = fastController.chargingSpeedMode,
            bypassSummary = bypassText,
            rows = listOf(
                ChargingStatusRow("Protocol", protocol),
                ChargingStatusRow("PD mode", pdLabel),
                ChargingStatusRow("Contract", contractText),
                ChargingStatusRow("Available", availText),
                ChargingStatusRow("Actual input", inputText),
                ChargingStatusRow("Power draw", drawText),
                ChargingStatusRow("Battery", batteryText),
                ChargingStatusRow("Battery temp", tempText),
                ChargingStatusRow("Bypass", bypassText),
                ChargingStatusRow("Charge limit", limitText),
            ),
        )
    }

    PartsScaffold(R.string.charging_settings_title, onBack) { padding ->
        ScrollControls(padding) {
            ControlCard {
                ControlRow(
                    title = stringResource(R.string.bypass_charging_title),
                    summary = snapshot.bypassSummary.ifEmpty {
                        stringResource(R.string.bypass_charging_summary)
                    },
                    iconRes = R.drawable.ic_bypass_charging,
                    onClick = openBypass,
                )
            }

            SegmentedSection(
                title = stringResource(R.string.pd_mode_title),
                options = listOf(
                    SegmentOption(
                        Constants.PD_MODE_AUTOMATIC,
                        stringResource(R.string.pd_mode_automatic),
                        R.drawable.ic_pd_auto,
                    ),
                    SegmentOption(
                        Constants.PD_MODE_FIXED,
                        stringResource(R.string.pd_mode_fixed),
                        R.drawable.ic_pd_fixed,
                    ),
                    SegmentOption(
                        Constants.PD_MODE_5V,
                        stringResource(R.string.pd_mode_5v),
                        R.drawable.ic_pd_5v,
                    ),
                ),
                selectedKey = snapshot.pdMode,
                enabled = snapshot.pdSupported && !action.busy,
            ) { mode ->
                if (mode != snapshot.pdMode) {
                    action.submit({ pdController.setMode(mode) }) { revision++ }
                }
            }

            SegmentedSection(
                title = stringResource(R.string.charging_speed_title),
                options = listOf(
                    SegmentOption(
                        Constants.CHARGING_SPEED_NIGHT,
                        stringResource(R.string.charging_speed_option_night),
                        R.drawable.ic_night_charging,
                    ),
                    SegmentOption(
                        Constants.CHARGING_SPEED_DEFAULT,
                        stringResource(R.string.charging_speed_option_default),
                        R.drawable.ic_charging_speed,
                    ),
                    SegmentOption(
                        Constants.CHARGING_SPEED_FAST,
                        stringResource(R.string.charging_speed_option_fast),
                        R.drawable.ic_fast_charging,
                    ),
                ),
                selectedKey = snapshot.speedMode,
                enabled = snapshot.speedSupported && !action.busy,
            ) { mode ->
                if (mode != snapshot.speedMode) {
                    action.submit({
                        fastController.setChargingSpeedMode(mode)
                        true
                    }) { revision++ }
                }
            }

            SegmentedControlSection(stringResource(R.string.charging_status_title)) {
                snapshot.rows.forEach { row ->
                    item {
                        ControlRow(title = row.label, summary = row.value)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BypassChargingScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val controller = remember(context) { BypassChargingController.getInstance(context) }
    val action = rememberHardwareAction()

    var revision by remember { mutableIntStateOf(0) }
    val appListManager = remember(context) {
        AppListManager(context, Constants.KEY_BYPASS_CHARGING_APPS) {
            BypassChargingManager.notifyStateChanged(context, controller.state)
            revision++
        }
    }

    val supported = remember { controller.isBypassChargingSupported }
    var enabled by remember(revision) {
        mutableStateOf(controller.bypassChargingStatus != Constants.BYPASS_OFF)
    }
    var target by remember(revision) { mutableIntStateOf(controller.bypassChargingTarget) }
    val packages = remember(revision) {
        appListManager.refreshAppList()
        appListManager.appList.keys.sorted().map { resolveAppItem(context, it) }
    }

    var showPicker by remember { mutableStateOf(false) }
    var deleteCandidate by remember { mutableStateOf<InstalledAppItem?>(null) }

    PartsScaffold(R.string.bypass_charging_title, onBack) { padding ->
        ScrollControls(padding) {
            MasterSwitchCard(
                title = if (supported) stringResource(R.string.bypass_charging_title)
                else stringResource(R.string.bypass_charging_unavailable),
                summary = stringResource(
                    if (enabled) R.string.bypass_charging_enabled
                    else R.string.bypass_charging_disabled,
                ),
                checked = enabled,
                enabled = supported && !action.busy,
                iconRes = R.drawable.ic_bypass_charging,
            ) { wanted ->
                action.submit({
                    if (wanted) controller.enableBypassCharging()
                    else controller.disableBypassCharging()
                }) {
                    enabled = controller.bypassChargingStatus != Constants.BYPASS_OFF
                    revision++
                }
            }

            ControlGroup {
                item {
                    SliderRow(
                        title = stringResource(R.string.bypass_charging_target_title),
                        summary = stringResource(R.string.bypass_charging_target_summary),
                        value = target,
                        valueRange = Constants.BYPASS_TARGET_MIN..Constants.BYPASS_TARGET_MAX,
                        enabled = supported && !action.busy,
                        valueLabel = stringResource(R.string.parts_percent, target),
                    ) { newTarget ->
                        target = newTarget
                        controller.setBypassChargingTarget(newTarget)
                        revision++
                    }
                }
            }

            SegmentedControlSection(stringResource(R.string.bypass_charging_app_picker_title)) {
                item {
                    ControlRow(
                        title = stringResource(R.string.add_bypass_charging_package_title),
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

            InfoCard(stringResource(R.string.bypass_charging_info_title))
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

private fun readText(path: String, fallback: String): String {
    val value = FileUtils.readLineTrimmed(path)
    return if (TextUtils.isEmpty(value)) fallback else value
}

private fun readInt(path: String, fallback: Int): Int {
    return try {
        val value = FileUtils.readLineTrimmed(path)
        if (TextUtils.isEmpty(value)) fallback else value.toInt()
    } catch (_: NumberFormatException) {
        fallback
    }
}

private fun readPair(path: String): IntArray {
    val result = intArrayOf(0, 0)
    val value = FileUtils.readLineTrimmed(path)
    if (TextUtils.isEmpty(value)) return result
    val parts = value.trim().split("\\s+".toRegex())
    if (parts.size < 2) return result
    try {
        result[0] = parts[0].toInt()
        result[1] = parts[1].toInt()
    } catch (_: NumberFormatException) {
        result[0] = 0
        result[1] = 0
    }
    return result
}

private fun formatVi(mv: Int, ma: Int): String {
    if (mv <= 0 || ma == 0) return "—"
    return String.format(Locale.US, "%.2f V × %.2f A", mv / 1000.0, kotlin.math.abs(ma) / 1000.0)
}
