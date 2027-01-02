/*
 * Copyright (C) 2026 The LineageOS Project
 *           (C) 2026 zylhdrXP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.lineageos.device.settings.ui

import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.lineageos.device.settings.PartsPage
import org.lineageos.device.settings.R
import org.lineageos.device.settings.otg.OtgController
import org.lineageos.device.settings.ui.theme.ExpressiveShapes

private data class Feature(
    val title: String,
    val summary: String,
    val iconRes: Int,
    val page: PartsPage,
)

@Composable
internal fun DodgeHubDashboard(
    onBackPressed: () -> Unit,
    openPage: (PartsPage) -> Unit,
) {
    val gpuManager = Feature(
        stringResource(R.string.gpu_manager_title),
        stringResource(R.string.parts_gpu_manager_summary),
        R.drawable.ic_gpu_manager,
        PartsPage.GPU,
    )
    val kernelManager = Feature(
        stringResource(R.string.kernel_manager_title),
        stringResource(R.string.parts_kernel_manager_summary),
        R.drawable.ic_kernel_manager,
        PartsPage.CPU,
    )
    val gameBar = Feature(
        stringResource(R.string.game_bar_title),
        stringResource(R.string.parts_game_bar_summary),
        R.drawable.ic_game_bar,
        PartsPage.GAME_BAR,
    )
    val chargingSettings = Feature(
        stringResource(R.string.charging_settings_title),
        stringResource(R.string.parts_charging_summary),
        R.drawable.ic_charging_settings,
        PartsPage.CHARGING,
    )
    val utilities = listOf(
        Feature(
            stringResource(R.string.parts_display_labs_title),
            stringResource(R.string.parts_display_labs_summary),
            R.drawable.ic_saturation_tile,
            PartsPage.DISPLAY,
        ),
        Feature(
            stringResource(R.string.notification_slider_category_title),
            stringResource(R.string.parts_alert_slider_summary),
            R.drawable.ic_slider,
            PartsPage.SLIDER,
        ),
        Feature(
            stringResource(R.string.audio_effects_title),
            stringResource(R.string.audio_effects_summary),
            R.drawable.ic_oreality,
            PartsPage.AUDIO_EFFECTS,
        ),
        Feature(
            stringResource(R.string.ohaptics_title),
            stringResource(R.string.parts_ohaptics_summary),
            R.drawable.ic_vibration,
            PartsPage.HAPTICS,
        ),
        Feature(
            stringResource(R.string.clear_speaker_title),
            stringResource(R.string.parts_clear_speaker_summary),
            R.drawable.ic_clear_speaker,
            PartsPage.SPEAKER,
        ),
    )

    val context = LocalContext.current.applicationContext
    var otgRevision by remember { mutableIntStateOf(0) }
    var confirmResetAll by remember { mutableStateOf(false) }
    val otgEnabled = liveSnapshot<Boolean?>(null, intervalMs = 2000L, refreshKey = otgRevision) {
        OtgController.getState()
    }
    val action = rememberHardwareAction()

    PartsScaffold(
        title = R.string.parts_dashboard_title,
        onBack = onBackPressed,
    ) { padding ->
        ScrollControls(padding) {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SectionHeading(stringResource(R.string.parts_battery_performance))
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    for ((left, right) in listOf(
                        gpuManager to kernelManager,
                        gameBar to chargingSettings,
                    )) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Max),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            FeatureTile(left, openPage, Modifier.weight(1f).fillMaxHeight())
                            FeatureTile(right, openPage, Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
            }

            SegmentedControlSection(stringResource(R.string.parts_system_utilities)) {
                for (feature in utilities) {
                    item {
                        ControlRow(
                            title = feature.title,
                            summary = feature.summary,
                            iconRes = feature.iconRes,
                            onClick = { openPage(feature.page) },
                        )
                    }
                }
                item {
                    SwitchRow(
                        title = stringResource(R.string.usb_otg_title),
                        summary = stringResource(
                            if (otgEnabled == null) R.string.parts_unavailable
                            else R.string.usb_otg_summary,
                        ),
                        checked = otgEnabled == true,
                        enabled = otgEnabled != null && !action.busy,
                        iconRes = R.drawable.ic_otg_mode,
                    ) { enabled ->
                        action.submit({ OtgController.setEnabled(context, enabled) }) {
                            otgRevision++
                        }
                    }
                }
            }

            ControlGroup {
                item {
                    ControlRow(
                        title = stringResource(R.string.parts_reset_all_title),
                        summary = stringResource(R.string.parts_reset_all_summary),
                        enabled = !action.busy,
                        iconRes = R.drawable.ic_restart,
                        onClick = { confirmResetAll = true },
                    )
                }
            }
        }
    }

    if (confirmResetAll) {
        AlertDialog(
            onDismissRequest = { confirmResetAll = false },
            title = { Text(stringResource(R.string.parts_reset_all_title)) },
            text = { Text(stringResource(R.string.parts_reset_all_confirm)) },
            confirmButton = {
                TextButton(
                    onClick = {
                        confirmResetAll = false
                        action.submit({ resetAllDodgeHubSettings(context) }) {
                            otgRevision++
                            Toast.makeText(
                                context,
                                R.string.parts_reset_all_done,
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                ) {
                    Text(stringResource(R.string.parts_reset_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmResetAll = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

@Composable
private fun FeatureTile(
    feature: Feature,
    openPage: (PartsPage) -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = ExpressiveShapes.ShapeCard,
        color = MaterialTheme.colorScheme.surfaceBright,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    onClickLabel = stringResource(R.string.parts_open_feature, feature.title),
                    role = Role.Button,
                ) { openPage(feature.page) }
                .padding(18.dp),
        ) {
            Box(
                modifier = Modifier
                    .size(40.dp)
                    .background(
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        shape = CircleShape,
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(id = feature.iconRes),
                    contentDescription = null,
                    modifier = Modifier.size(20.dp),
                    tint = MaterialTheme.colorScheme.onSecondaryContainer,
                )
            }
            Spacer(modifier = Modifier.height(14.dp))
            Text(
                text = feature.title,
                style = MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = feature.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}
