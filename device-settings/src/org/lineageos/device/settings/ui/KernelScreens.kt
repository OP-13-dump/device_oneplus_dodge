/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui

import android.os.SystemClock
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import org.lineageos.device.settings.PartsPage
import org.lineageos.device.settings.R
import org.lineageos.device.settings.kernel.KernelController
import org.lineageos.device.settings.kernel.KernelController.Cluster
import org.lineageos.device.settings.kernel.KernelController.CpuStatSample
import kotlin.math.roundToInt

private data class ClusterSnapshot(
    val cluster: Cluster,
    val online: Boolean,
    val currentFreqKhz: Long,
    val tempCelsius: Double,
    val effectiveMaxKhz: Long,
    val freqs: List<Long>,
    val minLimitKhz: Long,
    val maxLimitKhz: Long,
    val governor: String,
    val governors: List<String>,
)

private data class CpuDashboardSnapshot(
    val clusters: List<ClusterSnapshot> = emptyList(),
    val cpuUsagePercent: Int = -1,
    val cpuTempCelsius: Double = Double.NaN,
    val onlineCores: Int = 0,
    val totalCores: Int = 0,
    val zramSupported: Boolean = false,
    val zramDisksize: Long = 0L,
    val zramAlgorithm: String = "",
    val zramAlgorithms: List<String> = emptyList(),
    val totalRam: Long = 0L,
)

private data class CoreTelemetry(
    val cpu: Int,
    val online: Boolean,
    val toggleable: Boolean,
    val currentFreqKhz: Long,
    val usagePercent: Int,
)

private data class GpuSnapshot(
    val supported: Boolean = false,
    val model: String = "",
    val usagePercent: Int = -1,
    val currentFreqHz: Long = -1L,
    val tempCelsius: Double = Double.NaN,
    val thermalLevel: String = "",
    val levels: List<Long> = emptyList(),
    val minLevel: Int = 0,
    val maxLevel: Int = 0,
    val governor: String = "",
    val governors: List<String> = emptyList(),
    val busSplitSupported: Boolean = false,
    val busSplitWritable: Boolean = false,
    val busSplitEnabled: Boolean = false,
)

@Composable
internal fun CpuKernelScreen(
    onBack: () -> Unit,
    openCoreControl: () -> Unit,
) {
    val context = LocalContext.current.applicationContext
    val action = rememberHardwareAction()
    var revision by remember { mutableIntStateOf(0) }
    var selectedClusterIndex by remember { mutableIntStateOf(0) }
    var prevCpuSample by remember { mutableStateOf<CpuStatSample?>(null) }

    val snapshot = liveSnapshot(CpuDashboardSnapshot(), intervalMs = 1000L, refreshKey = revision) {
        val clusters = KernelController.getClusters()
        val totalCores = KernelController.getCpuCount()
        val sample = KernelController.sampleCpuStats(totalCores)
        val usage = sample?.overallUsageSince(prevCpuSample) ?: -1
        if (sample != null) prevCpuSample = sample

        var onlineCores = 0
        for (cpu in 0 until totalCores) {
            if (KernelController.isCoreOnline(cpu)) onlineCores++
        }

        val clusterSnaps = clusters.mapIndexed { index, c ->
            var clusterOnline = false
            for (cpu in c.cpus) {
                if (KernelController.isCoreOnline(cpu)) {
                    clusterOnline = true
                    break
                }
            }
            val freqs = KernelController.getCpuFrequencies(c.policy)
            val min = if (freqs.isNotEmpty()) {
                snapDown(freqs, KernelController.getCpuMinLimit(c).coerceIn(freqs.first(), freqs.last()))
            } else 0L
            val max = if (freqs.isNotEmpty()) {
                snapDown(freqs, KernelController.getCpuMaxLimit(c).coerceIn(freqs.first(), freqs.last()))
            } else 0L
            ClusterSnapshot(
                cluster = c,
                online = clusterOnline,
                currentFreqKhz = KernelController.getClusterCurrentFreqKhz(c),
                tempCelsius = KernelController.getClusterTempCelsius(index),
                effectiveMaxKhz = KernelController.getCpuEffectiveMax(c),
                freqs = freqs,
                minLimitKhz = minOf(min, max),
                maxLimitKhz = max,
                governor = KernelController.getCpuGovernor(c.policy).orEmpty(),
                governors = KernelController.getCpuGovernors(c.policy),
            )
        }

        CpuDashboardSnapshot(
            clusters = clusterSnaps,
            cpuUsagePercent = usage,
            cpuTempCelsius = KernelController.getCpuTempCelsius(),
            onlineCores = onlineCores,
            totalCores = totalCores,
            zramSupported = KernelController.isZramSupported(),
            zramDisksize = KernelController.getZramDisksize(),
            zramAlgorithm = KernelController.getZramAlgorithm().orEmpty(),
            zramAlgorithms = KernelController.getZramAlgorithms(),
            totalRam = KernelController.getTotalRam(),
        )
    }

    var applyOnBoot by remember { mutableStateOf(KernelController.isApplyOnBoot(context)) }
    var pendingZramStep by remember { mutableIntStateOf(-1) }
    var pendingZramAlgo by remember { mutableStateOf<String?>(null) }
    var zramBusy by remember { mutableStateOf(false) }
    var zramFailedMsg by remember { mutableStateOf<String?>(null) }

    val activeStep = if (pendingZramStep >= 0) {
        pendingZramStep
    } else {
        val savedPct = KernelController.getSavedZramPercent()
        val idx = if (savedPct >= 0) KernelController.ZRAM_STEPS.indexOf(savedPct) else -1
        if (idx >= 0) idx else KernelController.zramStepForSize(snapshot.zramDisksize, snapshot.totalRam)
    }
    val activeAlgo = pendingZramAlgo ?: snapshot.zramAlgorithm
    val hasPendingZram = (pendingZramStep >= 0 && pendingZramStep != run {
        val savedPct = KernelController.getSavedZramPercent()
        val idx = if (savedPct >= 0) KernelController.ZRAM_STEPS.indexOf(savedPct) else -1
        if (idx >= 0) idx else KernelController.zramStepForSize(snapshot.zramDisksize, snapshot.totalRam)
    }) || (pendingZramAlgo != null && pendingZramAlgo != snapshot.zramAlgorithm)

    var confirmReset by remember { mutableStateOf(false) }

    PartsScaffold(R.string.kernel_manager_title, onBack) { padding ->
        ScrollControls(padding) {
            // Live CPU telemetry card
            ControlSection(
                title = stringResource(R.string.cpu_live_title),
                summary = if (snapshot.totalCores > 0) {
                    stringResource(
                        R.string.kernel_core_control_summary,
                        snapshot.onlineCores,
                        snapshot.totalCores,
                    )
                } else null,
            ) {
                val usage = snapshot.cpuUsagePercent
                Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.cpu_usage_title),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = CircleShape) {
                            Text(
                                text = if (usage >= 0) stringResource(R.string.parts_percent, usage)
                                else stringResource(R.string.parts_unavailable),
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    if (usage >= 0) {
                        val animatedProgress by animateFloatAsState(
                            targetValue = (usage / 100f).coerceIn(0f, 1f),
                            label = "cpu_usage_progress",
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(CircleShape),
                        )
                    }
                }
                if (!snapshot.cpuTempCelsius.isNaN()) {
                    SettingDivider()
                    ControlRow(
                        title = stringResource(R.string.cpu_temperature),
                        summary = stringResource(R.string.parts_celsius, snapshot.cpuTempCelsius),
                    )
                }
                snapshot.clusters.forEach { cs ->
                    SettingDivider()
                    val summary = if (!cs.online) {
                        stringResource(R.string.kernel_cluster_offline)
                    } else if (cs.currentFreqKhz > 0) {
                        val freqText = KernelController.formatCpuFreq(cs.currentFreqKhz)
                        if (!cs.tempCelsius.isNaN()) {
                            "$freqText · ${stringResource(R.string.parts_celsius, cs.tempCelsius)}"
                        } else {
                            freqText
                        }
                    } else {
                        stringResource(R.string.parts_unavailable)
                    }
                    ControlRow(
                        title = cs.cluster.label,
                        summary = summary,
                    )
                }
            }

            // CPU cluster tuning card
            if (snapshot.clusters.isNotEmpty()) {
                val safeIndex = selectedClusterIndex.coerceIn(0, snapshot.clusters.lastIndex)
                val currentCluster = snapshot.clusters[safeIndex]
                val freqs = currentCluster.freqs
                ControlSection(stringResource(R.string.kernel_cpu_category_title)) {
                    if (snapshot.clusters.size >= 2) {
                        SegmentedRow(
                            options = snapshot.clusters.mapIndexed { idx, cs ->
                                SegmentOption(
                                    key = idx.toString(),
                                    label = cs.cluster.kind,
                                    iconRes = when (idx) {
                                        0 -> R.drawable.ic_cpu_little
                                        1 -> R.drawable.ic_cpu_big
                                        else -> R.drawable.ic_cpu_prime
                                    },
                                )
                            },
                            selectedKey = safeIndex.toString(),
                            enabled = !action.busy,
                        ) { key ->
                            selectedClusterIndex = key.toIntOrNull() ?: 0
                        }
                        SettingDivider()
                    }

                    val freqOptions = freqs.map {
                        it.toString() to KernelController.formatCpuFreq(it)
                    }
                    OptionRow(
                        title = stringResource(R.string.kernel_cpu_min_title),
                        summary = if (freqs.isEmpty()) {
                            stringResource(
                                if (currentCluster.online) R.string.kernel_unavailable
                                else R.string.kernel_cluster_offline,
                            )
                        } else {
                            KernelController.formatCpuFreq(currentCluster.minLimitKhz)
                        },
                        options = freqOptions,
                        value = currentCluster.minLimitKhz.toString(),
                        enabled = freqs.isNotEmpty() && !action.busy,
                        iconRes = R.drawable.ic_speed,
                    ) { value ->
                        val khz = value.toLong()
                        action.submit({
                            var ok = true
                            if (khz > currentCluster.maxLimitKhz) {
                                ok = KernelController.setCpuMaxLimit(currentCluster.cluster, khz)
                                if (ok) KernelController.saveCpuMax(context, currentCluster.cluster.policy, khz)
                            }
                            if (KernelController.setCpuMinLimit(currentCluster.cluster, khz)) {
                                KernelController.saveCpuMin(context, currentCluster.cluster.policy, khz)
                            } else {
                                ok = false
                            }
                            ok
                        }) { revision++ }
                    }

                    SettingDivider()

                    val maxSummary = if (freqs.isEmpty()) {
                        stringResource(
                            if (currentCluster.online) R.string.kernel_unavailable
                            else R.string.kernel_cluster_offline,
                        )
                    } else if (currentCluster.effectiveMaxKhz > 0
                        && currentCluster.effectiveMaxKhz < currentCluster.maxLimitKhz
                    ) {
                        stringResource(
                            R.string.kernel_cpu_max_limited,
                            KernelController.formatCpuFreq(currentCluster.maxLimitKhz),
                            KernelController.formatCpuFreq(currentCluster.effectiveMaxKhz),
                        )
                    } else {
                        KernelController.formatCpuFreq(currentCluster.maxLimitKhz)
                    }
                    OptionRow(
                        title = stringResource(R.string.kernel_cpu_max_title),
                        summary = maxSummary,
                        options = freqOptions,
                        value = currentCluster.maxLimitKhz.toString(),
                        enabled = freqs.isNotEmpty() && !action.busy,
                        iconRes = R.drawable.ic_speed,
                    ) { value ->
                        val khz = value.toLong()
                        action.submit({
                            var ok = true
                            if (khz < currentCluster.minLimitKhz) {
                                ok = KernelController.setCpuMinLimit(currentCluster.cluster, khz)
                                if (ok) KernelController.saveCpuMin(context, currentCluster.cluster.policy, khz)
                            }
                            if (KernelController.setCpuMaxLimit(currentCluster.cluster, khz)) {
                                KernelController.saveCpuMax(context, currentCluster.cluster.policy, khz)
                            } else {
                                ok = false
                            }
                            ok
                        }) { revision++ }
                    }

                    SettingDivider()

                    OptionRow(
                        title = stringResource(R.string.kernel_cpu_governor_title),
                        summary = currentCluster.governor.ifEmpty {
                            stringResource(
                                if (currentCluster.online) R.string.kernel_unavailable
                                else R.string.kernel_cluster_offline,
                            )
                        },
                        options = currentCluster.governors.map { it to it },
                        value = currentCluster.governor,
                        enabled = currentCluster.governors.isNotEmpty() && !action.busy,
                        iconRes = R.drawable.ic_tune,
                    ) { gov ->
                        action.submit({
                            val ok = KernelController.setCpuGovernor(currentCluster.cluster.policy, gov)
                            if (ok) KernelController.saveCpuGovernor(context, currentCluster.cluster.policy, gov)
                            ok
                        }) { revision++ }
                    }

                    if (snapshot.totalCores > 1) {
                        SettingDivider()
                        ControlRow(
                            title = stringResource(R.string.kernel_core_control_title),
                            summary = stringResource(
                                R.string.kernel_core_control_summary,
                                snapshot.onlineCores,
                                snapshot.totalCores,
                            ),
                            iconRes = R.drawable.ic_cpu_core,
                            onClick = openCoreControl,
                        )
                    }
                }
            }

            // ZRAM card
            if (snapshot.zramSupported) {
                ControlSection(stringResource(R.string.kernel_zram_category_title)) {
                    val statusSummary = when {
                        zramFailedMsg != null -> zramFailedMsg!!
                        zramBusy -> stringResource(R.string.kernel_zram_status_applying)
                        snapshot.zramDisksize > 0 -> stringResource(
                            R.string.kernel_zram_status_active,
                            KernelController.formatBytes(snapshot.zramDisksize),
                            snapshot.zramAlgorithm,
                        )
                        else -> stringResource(R.string.kernel_zram_status_disabled)
                    }
                    ControlRow(
                        title = stringResource(R.string.kernel_zram_status_title),
                        summary = statusSummary,
                        iconRes = R.drawable.ic_memory,
                    )

                    SettingDivider()

                    val pct = KernelController.ZRAM_STEPS[activeStep.coerceIn(0, KernelController.ZRAM_STEPS.lastIndex)]
                    SliderRow(
                        title = stringResource(R.string.kernel_zram_size_title),
                        summary = if (pct == 0) {
                            stringResource(R.string.kernel_zram_size_off)
                        } else {
                            stringResource(
                                R.string.kernel_zram_size_summary,
                                pct,
                                KernelController.formatBytes(
                                    KernelController.zramBytesForPercent(snapshot.totalRam, pct),
                                ),
                            )
                        },
                        value = activeStep,
                        valueRange = 0..KernelController.ZRAM_STEPS.lastIndex,
                        enabled = !zramBusy,
                        valueLabel = if (pct == 0) stringResource(R.string.off) else "$pct%",
                        startLabel = stringResource(R.string.off),
                        endLabel = stringResource(R.string.kernel_zram_size_max),
                    ) { step ->
                        pendingZramStep = step
                        zramFailedMsg = null
                    }

                    SettingDivider()

                    OptionRow(
                        title = stringResource(R.string.kernel_zram_algorithm_title),
                        summary = activeAlgo.ifEmpty { stringResource(R.string.kernel_unavailable) },
                        options = snapshot.zramAlgorithms.map { it to it },
                        value = activeAlgo,
                        enabled = !zramBusy && snapshot.zramAlgorithms.isNotEmpty(),
                        iconRes = R.drawable.ic_compress,
                    ) { algo ->
                        pendingZramAlgo = algo
                        zramFailedMsg = null
                    }

                    SettingDivider()

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.End,
                    ) {
                        Button(
                            onClick = {
                                val step = activeStep
                                val chosenPct = KernelController.ZRAM_STEPS[step]
                                val expectedBytes = KernelController.zramBytesForPercent(snapshot.totalRam, chosenPct)
                                val expectedAlgo = activeAlgo
                                zramBusy = true
                                zramFailedMsg = null
                                KernelController.commitZram(chosenPct, expectedAlgo)
                                action.submit({
                                    val deadline = SystemClock.elapsedRealtime() + 90_000L
                                    while (SystemClock.elapsedRealtime() < deadline) {
                                        val size = KernelController.getZramDisksize()
                                        val algoNow = KernelController.getZramAlgorithm()
                                        if (size == expectedBytes && (expectedAlgo.isEmpty() || expectedAlgo == algoNow)) {
                                            return@submit true
                                        }
                                        Thread.sleep(500)
                                    }
                                    false
                                }, onFailure = {
                                    zramBusy = false
                                    pendingZramStep = -1
                                    pendingZramAlgo = null
                                    val currentNow = if (KernelController.getZramDisksize() > 0) {
                                        context.getString(
                                            R.string.kernel_zram_status_active,
                                            KernelController.formatBytes(KernelController.getZramDisksize()),
                                            KernelController.getZramAlgorithm(),
                                        )
                                    } else {
                                        context.getString(R.string.kernel_zram_status_disabled)
                                    }
                                    zramFailedMsg = context.getString(R.string.kernel_zram_status_failed, currentNow)
                                    revision++
                                }) {
                                    zramBusy = false
                                    pendingZramStep = -1
                                    pendingZramAlgo = null
                                    revision++
                                }
                            },
                            enabled = hasPendingZram && !zramBusy,
                        ) {
                            Text(stringResource(R.string.kernel_zram_apply))
                        }
                    }
                }
            }

            // General / restore card
            ControlSection(stringResource(R.string.kernel_general_category_title)) {
                SwitchRow(
                    title = stringResource(R.string.kernel_apply_on_boot_title),
                    summary = stringResource(R.string.kernel_apply_on_boot_summary),
                    checked = applyOnBoot,
                    enabled = !action.busy,
                    iconRes = R.drawable.ic_restart,
                ) { enabled ->
                    action.submit({
                        KernelController.prefs(context).edit()
                            .putBoolean(KernelController.KEY_APPLY_ON_BOOT, enabled)
                            .commit()
                    }) {
                        applyOnBoot = enabled
                    }
                }
                SettingDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = { confirmReset = true },
                        enabled = !action.busy && !zramBusy,
                    ) {
                        Text(stringResource(R.string.kernel_reset_title))
                    }
                }
            }

            InfoCard(stringResource(R.string.kernel_manager_footer))
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.kernel_reset_title)) },
            text = { Text(stringResource(R.string.parts_reset_summary)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    pendingZramStep = -1
                    pendingZramAlgo = null
                    zramFailedMsg = null
                    action.submit({
                        KernelController.resetAll(context)
                        true
                    }) { revision++ }
                }) {
                    Text(stringResource(R.string.parts_reset_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

@Composable
internal fun CoreControlScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val action = rememberHardwareAction()
    var revision by remember { mutableIntStateOf(0) }
    var prevSample by remember { mutableStateOf<CpuStatSample?>(null) }

    val clusters = remember { KernelController.getClusters() }
    val totalCores = remember(clusters) { KernelController.getCpuCount() }

    val cores = liveSnapshot<List<CoreTelemetry>>(emptyList(), intervalMs = 1000L, refreshKey = revision) {
        val sample = KernelController.sampleCpuStats(totalCores)
        val result = (0 until totalCores).map { cpu ->
            val online = KernelController.isCoreOnline(cpu)
            val freq = if (online) KernelController.getCoreCurrentFreqKhz(cpu) else -1L
            val usage = if (online && sample != null) sample.coreUsageSince(prevSample, cpu) else -1
            CoreTelemetry(
                cpu = cpu,
                online = online,
                toggleable = KernelController.isCoreToggleable(cpu),
                currentFreqKhz = freq,
                usagePercent = usage,
            )
        }
        if (sample != null) prevSample = sample
        result
    }

    val onlineCount = cores.count { it.online }

    PartsScaffold(R.string.kernel_core_control_title, onBack) { padding ->
        ScrollControls(padding) {
            InfoCard(stringResource(R.string.kernel_core_control_intro))
            SectionHeading(
                title = stringResource(
                    R.string.kernel_core_control_summary,
                    onlineCount,
                    totalCores,
                ),
                summary = stringResource(R.string.core_control_live_subtitle),
            )
            clusters.forEach { cluster ->
                SegmentedControlSection(cluster.label) {
                    cluster.cpus.forEach { cpu ->
                        item {
                            val state = cores.getOrNull(cpu)
                            val online = state?.online == true
                            val toggleable = state?.toggleable == true
                            val summary = when {
                                state == null -> stringResource(R.string.parts_unavailable)
                                !online -> stringResource(R.string.kernel_core_offline)
                                else -> buildString {
                                    append(
                                        stringResource(
                                            if (cpu == 0) R.string.kernel_core_always_on
                                            else R.string.kernel_core_online,
                                        ),
                                    )
                                    if (state.currentFreqKhz > 0) {
                                        append(" · ")
                                        append(KernelController.formatCpuFreq(state.currentFreqKhz))
                                    }
                                    if (state.usagePercent >= 0) {
                                        append(" · ")
                                        append(stringResource(R.string.parts_percent, state.usagePercent))
                                    }
                                }
                            }
                            SwitchRow(
                                title = stringResource(R.string.kernel_core_title, cpu),
                                summary = summary,
                                checked = online,
                                enabled = !action.busy && toggleable,
                                iconRes = R.drawable.ic_cpu_core,
                            ) { wanted ->
                                action.submit({
                                    val ok = KernelController.setCoreOnline(cpu, wanted)
                                    if (ok) KernelController.saveCoreOnline(context, cpu, wanted)
                                    ok
                                }) { revision++ }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun GpuManagerScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val action = rememberHardwareAction()
    var revision by remember { mutableIntStateOf(0) }
    var applyOnBoot by remember { mutableStateOf(KernelController.isApplyOnBoot(context)) }
    var confirmReset by remember { mutableStateOf(false) }

    val gpu = liveSnapshot(GpuSnapshot(), intervalMs = 1000L, refreshKey = revision) {
        val supported = KernelController.isGpuSupported()
        val levels = if (supported) KernelController.getGpuLevels() else emptyList()
        val maxIdx = if (levels.isNotEmpty()) {
            KernelController.getGpuMaxLevel().coerceIn(0, levels.lastIndex)
        } else 0
        val minIdx = if (levels.isNotEmpty()) {
            KernelController.getGpuMinLevel().coerceIn(0, levels.lastIndex)
        } else 0
        GpuSnapshot(
            supported = supported,
            model = KernelController.getGpuModel().orEmpty(),
            usagePercent = KernelController.getGpuUsagePercent(),
            currentFreqHz = KernelController.getGpuCurrentFreqHz(),
            tempCelsius = KernelController.getGpuTempCelsius(),
            thermalLevel = KernelController.getGpuThermalLevel().orEmpty(),
            levels = levels,
            minLevel = minIdx,
            maxLevel = maxIdx,
            governor = KernelController.getGpuGovernor().orEmpty(),
            governors = KernelController.getGpuGovernors(),
            busSplitSupported = KernelController.isGpuBusSplitSupported(),
            busSplitWritable = KernelController.isGpuBusSplitWritable(),
            busSplitEnabled = KernelController.isGpuBusSplitEnabled(),
        )
    }

    PartsScaffold(R.string.gpu_manager_title, onBack) { padding ->
        ScrollControls(padding) {
            ControlSection(gpu.model.ifEmpty { stringResource(R.string.gpu_adreno) }) {
                Column(Modifier.padding(horizontal = 20.dp, vertical = 6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            stringResource(R.string.gpu_usage),
                            style = MaterialTheme.typography.bodyLarge,
                        )
                        Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = CircleShape) {
                            Text(
                                text = if (gpu.usagePercent >= 0) {
                                    stringResource(R.string.parts_percent, gpu.usagePercent)
                                } else {
                                    stringResource(R.string.parts_unavailable)
                                },
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            )
                        }
                    }
                    if (gpu.usagePercent >= 0) {
                        val animatedGpu by animateFloatAsState(
                            targetValue = (gpu.usagePercent / 100f).coerceIn(0f, 1f),
                            label = "gpu_usage_progress",
                        )
                        Spacer(Modifier.height(8.dp))
                        LinearProgressIndicator(
                            progress = { animatedGpu },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .clip(CircleShape),
                        )
                    }
                }
                SettingDivider()
                ControlRow(
                    title = stringResource(R.string.current_freq),
                    summary = if (gpu.currentFreqHz > 0) {
                        KernelController.formatGpuFreq(gpu.currentFreqHz)
                    } else {
                        stringResource(R.string.parts_unavailable)
                    },
                    iconRes = R.drawable.ic_speed,
                )
                if (!gpu.tempCelsius.isNaN()) {
                    SettingDivider()
                    ControlRow(
                        title = stringResource(R.string.gpu_temperature),
                        summary = stringResource(R.string.parts_celsius, gpu.tempCelsius),
                        iconRes = R.drawable.ic_gpu,
                    )
                }
                if (gpu.thermalLevel.isNotEmpty()) {
                    SettingDivider()
                    ControlRow(
                        title = stringResource(R.string.gpu_thermal_level),
                        summary = gpu.thermalLevel,
                        iconRes = R.drawable.ic_tune,
                    )
                }
            }

            if (gpu.supported && gpu.levels.isNotEmpty()) {
                // kgsl levels: index 0 is highest freq, lastIndex is lowest freq.
                val minOptions = (gpu.levels.lastIndex downTo gpu.maxLevel).map { lvl ->
                    lvl.toString() to KernelController.formatGpuFreq(gpu.levels[lvl])
                }
                val maxOptions = (gpu.minLevel downTo 0).map { lvl ->
                    lvl.toString() to KernelController.formatGpuFreq(gpu.levels[lvl])
                }

                SegmentedControlSection(stringResource(R.string.frequency_controls)) {
                    item {
                        OptionRow(
                            title = stringResource(R.string.kernel_gpu_min_title),
                            summary = KernelController.formatGpuFreq(gpu.levels[gpu.minLevel]),
                            options = minOptions,
                            value = gpu.minLevel.toString(),
                            enabled = !action.busy,
                            iconRes = R.drawable.ic_gpu,
                        ) { value ->
                            val lvl = value.toInt()
                            action.submit({
                                if (lvl < KernelController.getGpuMaxLevel()) {
                                    KernelController.setGpuMaxLevel(lvl)
                                    KernelController.saveGpuMax(context, lvl)
                                }
                                val ok = KernelController.setGpuMinLevel(lvl)
                                if (ok) KernelController.saveGpuMin(context, lvl)
                                ok
                            }) { revision++ }
                        }
                    }

                    item {
                        OptionRow(
                            title = stringResource(R.string.kernel_gpu_max_title),
                            summary = KernelController.formatGpuFreq(gpu.levels[gpu.maxLevel]),
                            options = maxOptions,
                            value = gpu.maxLevel.toString(),
                            enabled = !action.busy,
                            iconRes = R.drawable.ic_gpu,
                        ) { value ->
                            val lvl = value.toInt()
                            action.submit({
                                if (lvl > KernelController.getGpuMinLevel()) {
                                    KernelController.setGpuMinLevel(lvl)
                                    KernelController.saveGpuMin(context, lvl)
                                }
                                val ok = KernelController.setGpuMaxLevel(lvl)
                                if (ok) KernelController.saveGpuMax(context, lvl)
                                ok
                            }) { revision++ }
                        }
                    }

                    item {
                        OptionRow(
                            title = stringResource(R.string.kernel_gpu_governor_title),
                            summary = gpu.governor.ifEmpty { stringResource(R.string.kernel_unavailable) },
                            options = gpu.governors.map { it to it },
                            value = gpu.governor,
                            enabled = !action.busy && gpu.governors.size > 1,
                            iconRes = R.drawable.ic_tune,
                        ) { gov ->
                            action.submit({
                                val ok = KernelController.setGpuGovernor(gov)
                                if (ok) KernelController.saveGpuGovernor(context, gov)
                                ok
                            }) { revision++ }
                        }
                    }

                    if (gpu.busSplitSupported) {
                        item {
                            SwitchRow(
                                title = stringResource(R.string.gpu_bus_split),
                                summary = stringResource(R.string.gpu_bus_split_summary),
                                checked = gpu.busSplitEnabled,
                                enabled = !action.busy && gpu.busSplitWritable,
                                iconRes = R.drawable.ic_gpu_manager,
                            ) { enabled ->
                                action.submit({
                                    val ok = KernelController.setGpuBusSplit(enabled)
                                    if (ok) KernelController.saveGpuBusSplit(context, enabled)
                                    ok
                                }) { revision++ }
                            }
                        }
                    }
                }
            }

            ControlSection(stringResource(R.string.kernel_general_category_title)) {
                SwitchRow(
                    title = stringResource(R.string.kernel_apply_on_boot_title),
                    summary = stringResource(R.string.kernel_apply_on_boot_summary),
                    checked = applyOnBoot,
                    enabled = !action.busy,
                    iconRes = R.drawable.ic_restart,
                ) { enabled ->
                    action.submit({
                        KernelController.prefs(context).edit()
                            .putBoolean(KernelController.KEY_APPLY_ON_BOOT, enabled)
                            .commit()
                    }) { applyOnBoot = enabled }
                }
                SettingDivider()
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    horizontalArrangement = Arrangement.End,
                ) {
                    OutlinedButton(
                        onClick = { confirmReset = true },
                        enabled = !action.busy,
                    ) {
                        Text(stringResource(R.string.kernel_reset_title))
                    }
                }
            }
        }
    }

    if (confirmReset) {
        AlertDialog(
            onDismissRequest = { confirmReset = false },
            title = { Text(stringResource(R.string.kernel_reset_title)) },
            text = { Text(stringResource(R.string.parts_reset_summary)) },
            confirmButton = {
                TextButton(onClick = {
                    confirmReset = false
                    action.submit({
                        KernelController.resetAll(context)
                        true
                    }) { revision++ }
                }) {
                    Text(stringResource(R.string.parts_reset_button))
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmReset = false }) {
                    Text(stringResource(android.R.string.cancel))
                }
            },
        )
    }
}

private fun snapDown(freqs: List<Long>, v: Long): Long {
    var best = freqs[0]
    for (f in freqs) {
        if (f <= v) best = f
    }
    return best
}
