/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui

import android.content.SharedPreferences
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.preference.PreferenceManager
import org.lineageos.device.settings.Constants
import org.lineageos.device.settings.R
import org.lineageos.device.settings.display.DisplayModeController
import org.lineageos.device.settings.display.SaturationController
import org.lineageos.device.settings.display.SunlightBoostController
import org.lineageos.device.settings.utils.FileUtils
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.roundToInt

private const val KEY_SHOW_HBM_WARNING = "hbm_warning"

private data class DisplayPanelSnapshot(
    val pwmWritable: Boolean = false,
    val hbmWritable: Boolean = false,
    val pwmEnabled: Boolean = false,
    val hbmEnabled: Boolean = false,
    val sunlightEnabled: Boolean = true,
)

@Composable
internal fun DisplayScreen(onBack: () -> Unit, openAutoBrightness: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val prefs = remember(context) { PreferenceManager.getDefaultSharedPreferences(context) }
    val displayModeController = remember(context) { DisplayModeController.getInstance(context) }
    val action = rememberHardwareAction()

    var panelRevision by remember { mutableIntStateOf(0) }
    val panel = liveSnapshot(DisplayPanelSnapshot(), intervalMs = 1500L, refreshKey = panelRevision) {
        DisplayPanelSnapshot(
            pwmWritable = FileUtils.isFileWritable(Constants.NODE_ONEPULSE_PWM),
            hbmWritable = FileUtils.isFileWritable(Constants.NODE_HBM),
            pwmEnabled = displayModeController.isPwmEnabled,
            hbmEnabled = displayModeController.isHbmEnabled,
            sunlightEnabled = prefs.getBoolean(Constants.KEY_SUNLIGHT_BOOST, true),
        )
    }

    var level by remember { mutableIntStateOf(SaturationController.getSaved(context)) }
    var draft by remember { mutableIntStateOf(level) }
    var isDraggingPreview by remember { mutableStateOf(false) }
    var showHbmWarning by remember { mutableStateOf(false) }
    val queuedPreview = remember { AtomicInteger(-1) }
    val committedLevel by rememberUpdatedState(level)
    val latestDraggingPreview by rememberUpdatedState(isDraggingPreview)

    DisposableEffect(prefs) {
        fun syncFromPrefs() {
            val saved = SaturationController.getSaved(context)
            level = saved
            if (!latestDraggingPreview && !action.busy) {
                draft = saved
            }
        }
        val listener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key == Constants.KEY_DISPLAY_SATURATION) {
                syncFromPrefs()
            }
        }
        prefs.registerOnSharedPreferenceChangeListener(listener)
        syncFromPrefs()
        onDispose { prefs.unregisterOnSharedPreferenceChangeListener(listener) }
    }

    DisposableEffect(Unit) {
        // Drop any un-committed drag preview when leaving the page.
        onDispose {
            queuedPreview.set(-1)
            if (latestDraggingPreview) {
                val revertTo = committedLevel
                hardwareExecutor.execute { SaturationController.preview(revertTo) }
            }
        }
    }

    val images = remember {
        listOf(
            R.drawable.image_preview1,
            R.drawable.image_preview2,
            R.drawable.image_preview3,
        )
    }
    val pager = rememberPagerState { images.size }

    fun updateSaturation(value: Int) {
        val target = value.coerceIn(SaturationController.MIN, SaturationController.MAX)
        val previous = level
        isDraggingPreview = false
        queuedPreview.set(-1)
        draft = target
        action.submit(
            action = {
                val ok = SaturationController.set(context, target)
                if (!ok) SaturationController.preview(previous)
                ok
            },
            onFailure = { draft = previous },
            onSuccess = { level = target },
        )
    }

    PartsScaffold(R.string.parts_display_labs_title, onBack) { padding ->
        ScrollControls(padding) {
            ControlSection(
                title = stringResource(R.string.saturation_title),
                summary = stringResource(R.string.saturation_summary),
            ) {
                HorizontalPager(
                    state = pager,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 8.dp),
                ) { page ->
                    Image(
                        painter = painterResource(images[page]),
                        contentDescription = stringResource(R.string.preview_page, page + 1, images.size),
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(1.8f)
                            .clip(RoundedCornerShape(16.dp)),
                        contentScale = ContentScale.Crop,
                    )
                }
                Text(
                    text = stringResource(R.string.parts_percent, draft),
                    modifier = Modifier.padding(horizontal = 20.dp),
                    style = MaterialTheme.typography.titleMedium,
                )
                Slider(
                    value = draft.toFloat(),
                    onValueChange = {
                        val next = it.roundToInt()
                        if (next != draft) {
                            draft = next
                            isDraggingPreview = next != level
                            // Coalesce live SurfaceFlinger previews onto hardwareExecutor.
                            if (queuedPreview.getAndSet(next) == -1) {
                                hardwareExecutor.execute {
                                    val target = queuedPreview.getAndSet(-1)
                                    if (target >= 0) SaturationController.preview(target)
                                }
                            }
                        }
                    },
                    onValueChangeFinished = { updateSaturation(draft) },
                    valueRange = SaturationController.MIN.toFloat()..SaturationController.MAX.toFloat(),
                    enabled = !action.busy,
                    modifier = Modifier.padding(horizontal = 20.dp),
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    TextButton(
                        onClick = { updateSaturation(level - 5) },
                        enabled = !action.busy && level > SaturationController.MIN,
                    ) {
                        Text(stringResource(R.string.saturation_decrease))
                    }
                    TextButton(
                        onClick = { updateSaturation(SaturationController.DEFAULT) },
                        enabled = !action.busy && level != SaturationController.DEFAULT,
                    ) {
                        Text(stringResource(R.string.parts_reset_button))
                    }
                    TextButton(
                        onClick = { updateSaturation(level + 5) },
                        enabled = !action.busy && level < SaturationController.MAX,
                    ) {
                        Text(stringResource(R.string.saturation_increase))
                    }
                }
            }

            SegmentedControlSection(stringResource(R.string.display_category_title)) {
                item {
                    ControlRow(
                        title = stringResource(R.string.ab_title),
                        summary = stringResource(R.string.ab_settings_summary),
                        iconRes = R.drawable.ic_sunlight_boost,
                        onClick = openAutoBrightness,
                    )
                }

                item {
                    SwitchRow(
                        title = stringResource(R.string.onepulse_pwm_mode_title),
                        summary = stringResource(R.string.onepulse_pwm_mode_summary),
                        checked = panel.pwmEnabled,
                        enabled = panel.pwmWritable && !action.busy,
                        iconRes = R.drawable.ic_pwm,
                    ) { enabled ->
                        action.submit({
                            val ok = if (enabled) displayModeController.enablePwm()
                            else displayModeController.disablePwm()
                            if (ok) displayModeController.broadcastStateChange()
                            ok
                        }) { panelRevision++ }
                    }
                }

                item {
                    SwitchRow(
                        title = stringResource(R.string.hbm_title),
                        summary = if (panel.pwmEnabled) {
                            stringResource(R.string.hbm_unavailable_pwm_active)
                        } else {
                            stringResource(R.string.hbm_summary)
                        },
                        checked = panel.hbmEnabled,
                        enabled = panel.hbmWritable && !panel.pwmEnabled && !action.busy,
                        iconRes = R.drawable.ic_hbm,
                    ) { enabled ->
                        if (enabled && prefs.getBoolean(KEY_SHOW_HBM_WARNING, true)) {
                            showHbmWarning = true
                        } else {
                            action.submit({
                                val ok = if (enabled) displayModeController.enableHbm()
                                else displayModeController.disableHbm()
                                if (ok) displayModeController.broadcastStateChange()
                                ok
                            }) { panelRevision++ }
                        }
                    }
                }

                item {
                    SwitchRow(
                        title = stringResource(R.string.sunlight_boost_title),
                        summary = stringResource(R.string.sunlight_boost_summary),
                        checked = panel.sunlightEnabled,
                        enabled = panel.hbmWritable && !action.busy,
                        iconRes = R.drawable.ic_sunlight_boost,
                    ) { enabled ->
                        action.submit({
                            prefs.edit().putBoolean(Constants.KEY_SUNLIGHT_BOOST, enabled).commit()
                            SunlightBoostController.getInstance(context).updateState()
                            true
                        }) { panelRevision++ }
                    }
                }
            }
        }
    }

    if (showHbmWarning) {
        var dontShowAgain by remember { mutableStateOf(false) }
        AlertDialog(
            onDismissRequest = { showHbmWarning = false },
            title = { Text(stringResource(R.string.hbm_warning_title)) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(stringResource(R.string.hbm_warning_summary).trim())
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable { dontShowAgain = !dontShowAgain },
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Checkbox(checked = dontShowAgain, onCheckedChange = { dontShowAgain = it })
                        Spacer(Modifier.width(8.dp))
                        Text(stringResource(R.string.hbm_warning_dont_show_again))
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showHbmWarning = false
                    if (dontShowAgain) {
                        prefs.edit().putBoolean(KEY_SHOW_HBM_WARNING, false).apply()
                    }
                    action.submit({
                        val ok = displayModeController.enableHbm()
                        if (ok) displayModeController.broadcastStateChange()
                        ok
                    }) { panelRevision++ }
                }) {
                    Text(stringResource(R.string.hbm_btn_enable))
                }
            },
            dismissButton = {
                TextButton(onClick = { showHbmWarning = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}
