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

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as colorLerp
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlinx.coroutines.delay
import org.lineageos.device.settings.PartsPage
import org.lineageos.device.settings.R
import org.lineageos.device.settings.otg.OtgController
import org.lineageos.device.settings.ui.theme.ExpressiveMotion
import org.lineageos.device.settings.ui.theme.ExpressiveShapes
import org.lineageos.device.settings.ui.theme.ExpressiveTypography
import org.lineageos.device.settings.ui.theme.expressiveBounceClick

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

    var otgRevision by remember { mutableIntStateOf(0) }
    val otgEnabled = liveSnapshot<Boolean?>(null, intervalMs = 2000L, refreshKey = otgRevision) {
        OtgController.getState()
    }
    val action = rememberHardwareAction()

    val scrollState = rememberScrollState()
    var isVisible by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        isVisible = true
    }

    Scaffold(
        topBar = {
            val collapseThreshold = 120f
            val collapseTarget = (scrollState.value / collapseThreshold).coerceIn(0f, 1f)
            val collapseProgress by animateFloatAsState(
                targetValue = collapseTarget,
                animationSpec = ExpressiveMotion.spatialDefault(),
                label = "header_collapse_progress",
            )
            CollapsingHeader(
                collapseProgress = collapseProgress,
                onBackPressed = onBackPressed,
            )
        },
        containerColor = MaterialTheme.colorScheme.surfaceContainer,
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scrollState),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(modifier = Modifier.height(8.dp))

            StaggeredAnimatedItem(index = 0, isVisible = isVisible) {
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    HeroBanner()
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            StaggeredAnimatedItem(index = 1, isVisible = isVisible) {
                DashboardSectionHeader(stringResource(R.string.parts_battery_performance))
            }

            StaggeredAnimatedItem(
                index = 2,
                isVisible = isVisible,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    for ((left, right) in listOf(gpuManager to kernelManager, gameBar to chargingSettings)) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(IntrinsicSize.Max),
                            horizontalArrangement = Arrangement.spacedBy(16.dp),
                        ) {
                            FeatureCard(left, openPage, Modifier.weight(1f).fillMaxHeight())
                            FeatureCard(right, openPage, Modifier.weight(1f).fillMaxHeight())
                        }
                    }
                }
            }

            Spacer(modifier = Modifier.height(4.dp))

            StaggeredAnimatedItem(index = 3, isVisible = isVisible) {
                DashboardSectionHeader(stringResource(R.string.parts_system_utilities))
            }

            StaggeredAnimatedItem(index = 4, isVisible = isVisible) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .height(IntrinsicSize.Max)
                        .padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                ) {
                    for (feature in utilities) {
                        FeatureCard(feature, openPage, Modifier.width(190.dp).fillMaxHeight())
                    }
                }
            }

            StaggeredAnimatedItem(index = 5, isVisible = isVisible) {
                val context = LocalContext.current.applicationContext
                Box(modifier = Modifier.padding(horizontal = 16.dp)) {
                    ControlCard {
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
            }

            Spacer(modifier = Modifier.height(24.dp))
        }
    }
}

@Composable
private fun DashboardSectionHeader(title: String) {
    Text(
        text = title,
        modifier = Modifier.padding(horizontal = 24.dp),
        style = ExpressiveTypography.LabelLargeEmphasized,
        color = MaterialTheme.colorScheme.primary,
    )
}

@Composable
private fun CollapsingHeader(
    collapseProgress: Float,
    onBackPressed: () -> Unit,
) {
    val navigateBackDescription = stringResource(R.string.parts_navigate_back)
    val progress = collapseProgress.coerceIn(0f, 1f)

    val titleScale = 1f - (0.36f * progress)
    val subtitleAlpha = (1f - progress).coerceIn(0f, 1f)

    val headerHeight = lerp(132.dp, 72.dp, progress)
    val headerBottomCorner = lerp(0.dp, ExpressiveShapes.CornerExtraLarge, progress).coerceAtLeast(0.dp)
    val backButtonCorner = lerp(12.dp, 24.dp, progress).coerceAtLeast(0.dp)

    val backButtonBgColor = colorLerp(
        MaterialTheme.colorScheme.surfaceContainerHighest,
        MaterialTheme.colorScheme.primary,
        progress,
    )

    val backButtonIconColor = colorLerp(
        MaterialTheme.colorScheme.onSurface,
        MaterialTheme.colorScheme.onPrimary,
        progress,
    )

    val titleXOffset = lerp(0.dp, 56.dp, progress)
    val titleYOffset = lerp(60.dp, 14.dp, progress)

    val backButtonShape: Shape = if (progress >= 0.98f) {
        CircleShape
    } else {
        RoundedCornerShape(backButtonCorner)
    }

    val headerContainerColor = colorLerp(
        MaterialTheme.colorScheme.surfaceContainer,
        MaterialTheme.colorScheme.surfaceContainerHigh,
        progress,
    )

    Surface(
        color = headerContainerColor,
        shape = RoundedCornerShape(
            topStart = 0.dp,
            topEnd = 0.dp,
            bottomStart = headerBottomCorner,
            bottomEnd = headerBottomCorner,
        ),
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .statusBarsPadding()
                .height(headerHeight)
                .padding(top = 8.dp, start = 16.dp, end = 16.dp),
        ) {
            IconButton(
                onClick = onBackPressed,
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(top = 4.dp)
                    .defaultMinSize(minWidth = 48.dp, minHeight = 48.dp)
                    .background(
                        color = backButtonBgColor,
                        shape = backButtonShape,
                    )
                    .semantics {
                        contentDescription = navigateBackDescription
                        role = Role.Button
                    },
            ) {
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                    contentDescription = null,
                    tint = backButtonIconColor,
                )
            }

            Column(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .offset(x = titleXOffset, y = titleYOffset)
                    .graphicsLayer {
                        scaleX = titleScale
                        scaleY = titleScale
                        transformOrigin = TransformOrigin(0f, 0f)
                    },
            ) {
                Text(
                    text = stringResource(R.string.parts_dashboard_title),
                    style = ExpressiveTypography.HeadlineMediumEmphasized,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                Text(
                    text = stringResource(R.string.parts_dashboard_subtitle),
                    style = ExpressiveTypography.LabelMediumEmphasized,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.graphicsLayer {
                        alpha = subtitleAlpha
                        translationY = -12f * progress
                    },
                )
            }
        }
    }
}

@Composable
private fun HeroBanner() {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = ExpressiveShapes.ShapeExtraLarge,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
            contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 160.dp)
                .padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(0.6f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = stringResource(R.string.parts_device_name),
                    style = ExpressiveTypography.TitleLargeEmphasized,
                    color = MaterialTheme.colorScheme.onPrimaryContainer,
                )
                Text(
                    text = stringResource(R.string.parts_device_chip),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.8f),
                )
            }
            Image(
                painter = painterResource(R.drawable.oneplus_13),
                contentDescription = null,
                modifier = Modifier.weight(0.4f).height(132.dp),
                alignment = Alignment.CenterEnd,
            )
        }
    }
}

@Composable
private fun FeatureCard(
    feature: Feature,
    openPage: (PartsPage) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.expressiveBounceClick(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceBright,
            contentColor = MaterialTheme.colorScheme.onSurface,
        ),
        shape = ExpressiveShapes.ShapeExtraLarge,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .clickable(
                    onClickLabel = stringResource(R.string.parts_open_feature, feature.title),
                    role = Role.Button,
                ) { openPage(feature.page) }
                .padding(horizontal = 20.dp, vertical = 18.dp),
        ) {
            FeatureIcon(feature.iconRes)
            Spacer(modifier = Modifier.height(16.dp))
            Text(
                text = feature.title,
                style = MaterialTheme.typography.titleMedium,
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = feature.summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.weight(1f).height(16.dp))
            ArrowBubble(modifier = Modifier.align(Alignment.End))
        }
    }
}

@Composable
private fun FeatureIcon(iconRes: Int) {
    Box(
        modifier = Modifier
            .size(52.dp)
            .background(
                color = MaterialTheme.colorScheme.primary,
                shape = RoundedCornerShape(ExpressiveShapes.CornerLarge),
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painter = painterResource(id = iconRes),
            contentDescription = null,
            modifier = Modifier.size(26.dp),
            tint = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

@Composable
private fun ArrowBubble(modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .size(36.dp)
            .background(
                color = MaterialTheme.colorScheme.primary,
                shape = CircleShape,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            imageVector = Icons.AutoMirrored.Filled.ArrowForward,
            contentDescription = null,
            modifier = Modifier.size(16.dp),
            tint = MaterialTheme.colorScheme.onPrimary,
        )
    }
}

@Composable
private fun StaggeredAnimatedItem(
    index: Int,
    isVisible: Boolean,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    var itemVisible by remember { mutableStateOf(false) }
    LaunchedEffect(isVisible) {
        if (isVisible) {
            delay(index * 60L)
            itemVisible = true
        } else {
            itemVisible = false
        }
    }

    val alpha by animateFloatAsState(
        targetValue = if (itemVisible) 1f else 0f,
        animationSpec = ExpressiveMotion.effectsDefault(),
        label = "alpha_$index",
    )

    val translateY by animateDpAsState(
        targetValue = if (itemVisible) 0.dp else 28.dp,
        animationSpec = ExpressiveMotion.spatialFast(),
        label = "translateY_$index",
    )

    Box(
        modifier = modifier.graphicsLayer {
            this.alpha = alpha
            this.translationY = translateY.toPx()
        },
    ) {
        content()
    }
}
