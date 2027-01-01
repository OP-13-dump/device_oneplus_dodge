/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringArrayResource
import androidx.compose.ui.res.stringResource
import org.lineageos.device.settings.R
import org.lineageos.device.settings.haptics.OHapticsController

private val styleIcons = intArrayOf(
    R.drawable.ic_haptic_style_crisp,
    R.drawable.ic_haptic_style_gentle,
    R.drawable.ic_haptic_style_richtap,
)

@Composable
internal fun HapticsScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val controller = remember(context) { OHapticsController(context) }

    DisposableEffect(controller) {
        onDispose { controller.cancelPreview() }
    }

    var systemHaptics by remember { mutableStateOf(controller.isSystemHapticsEnabled) }
    var keyboardHaptics by remember { mutableStateOf(controller.isKeyboardHapticsEnabled) }
    var touchLevel by remember {
        mutableIntStateOf(
            OHapticsController.strengthToLevel(
                OHapticsController.getTouchStrength(),
                OHapticsController.TOUCH_STRENGTH_MIN,
            ),
        )
    }
    var vibLevel by remember {
        mutableIntStateOf(
            OHapticsController.strengthToLevel(
                OHapticsController.getVibrationStrength(),
                OHapticsController.VIB_STRENGTH_MIN,
            ),
        )
    }
    var style by remember { mutableStateOf(OHapticsController.getStyle()) }

    val styleEntries = stringArrayResource(R.array.haptic_style_entries)
    val styleValues = stringArrayResource(R.array.haptic_style_values)
    val touchMax = remember { OHapticsController.maxLevel(OHapticsController.TOUCH_STRENGTH_MIN) }
    val vibMax = remember { OHapticsController.maxLevel(OHapticsController.VIB_STRENGTH_MIN) }

    PartsScaffold(R.string.ohaptics_title, onBack) { padding ->
        ScrollControls(padding) {
            MasterSwitchCard(
                title = stringResource(R.string.system_haptics_title),
                summary = stringResource(R.string.system_haptics_summary),
                checked = systemHaptics,
                iconRes = R.drawable.ic_vibration,
            ) { enabled ->
                systemHaptics = enabled
                controller.isSystemHapticsEnabled = enabled
            }

            SegmentedControlSection(stringResource(R.string.ohaptics_touch_category_title)) {
                item {
                    SliderRow(
                        title = stringResource(R.string.haptic_intensity_title),
                        summary = stringResource(R.string.haptic_intensity_summary),
                        value = touchLevel,
                        valueRange = 0..touchMax,
                        enabled = systemHaptics,
                        valueLabel = OHapticsController.levelToStrength(
                            touchLevel,
                            OHapticsController.TOUCH_STRENGTH_MIN,
                        ).toString(),
                        startLabel = stringResource(R.string.ohaptics_intensity_light),
                        endLabel = stringResource(R.string.ohaptics_intensity_strong),
                    ) { level ->
                        touchLevel = level
                        OHapticsController.setTouchStrength(
                            OHapticsController.levelToStrength(level, OHapticsController.TOUCH_STRENGTH_MIN),
                        )
                        controller.previewTouch()
                    }
                }

                item {
                    SwitchRow(
                        title = stringResource(R.string.keyboard_haptics_title),
                        summary = stringResource(R.string.keyboard_haptics_summary),
                        checked = keyboardHaptics,
                        enabled = systemHaptics,
                    ) { enabled ->
                        keyboardHaptics = enabled
                        controller.isKeyboardHapticsEnabled = enabled
                    }
                }
            }

            SegmentedSection(
                title = stringResource(R.string.haptic_style_title),
                options = styleValues.indices.map { i ->
                    SegmentOption(
                        key = styleValues[i],
                        label = styleEntries[i],
                        iconRes = styleIcons.getOrNull(i),
                    )
                },
                selectedKey = style,
                enabled = systemHaptics,
            ) { selected ->
                if (selected != style) {
                    style = selected
                    OHapticsController.setStyle(selected)
                    controller.previewStyle()
                }
            }

            SegmentedControlSection(stringResource(R.string.ohaptics_vibration_category_title)) {
                item {
                    SliderRow(
                        title = stringResource(R.string.vibration_intensity_title),
                        summary = stringResource(R.string.vibration_intensity_summary),
                        value = vibLevel,
                        valueRange = 0..vibMax,
                        valueLabel = OHapticsController.levelToStrength(
                            vibLevel,
                            OHapticsController.VIB_STRENGTH_MIN,
                        ).toString(),
                        startLabel = stringResource(R.string.ohaptics_intensity_light),
                        endLabel = stringResource(R.string.ohaptics_intensity_strong),
                    ) { level ->
                        vibLevel = level
                        OHapticsController.setVibrationStrength(
                            OHapticsController.levelToStrength(level, OHapticsController.VIB_STRENGTH_MIN),
                        )
                        controller.previewVibration()
                    }
                }
            }

            InfoCard(stringResource(R.string.ohaptics_summary), R.drawable.ic_vibration)
        }
    }
}
