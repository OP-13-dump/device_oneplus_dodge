/*
 * SPDX-FileCopyrightText: 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.device.settings.ui.screens

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.Balance
import androidx.compose.material.icons.rounded.Block
import androidx.compose.material.icons.rounded.Bolt
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Headphones
import androidx.compose.material.icons.rounded.LocalFireDepartment
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.Speaker
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Waves
import androidx.compose.material.icons.rounded.Weekend
import androidx.compose.material.icons.rounded.Work
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.android.axion.compose.preferences.ClickablePreference
import com.android.axion.compose.preferences.PreferenceGroup
import com.android.axion.compose.preferences.SwitchPreference
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.lineageos.device.settings.R
import org.lineageos.device.settings.audio.AudioIcons
import org.lineageos.device.settings.audio.AudioEffects
import org.lineageos.device.settings.audio.DolbyController
import org.lineageos.device.settings.audio.SpatialAudio
import org.lineageos.device.settings.audio.DolbyController.BandMode
import org.lineageos.device.settings.audio.DolbyPresets
import org.lineageos.device.settings.audio.DolbyStatus
import org.lineageos.device.settings.audio.DolbyTuning
import org.lineageos.device.settings.audio.autoeq.AutoEqApply
import org.lineageos.device.settings.audio.autoeq.AutoEqRepository
import org.lineageos.device.settings.audio.autoeq.IndexEntry
import org.lineageos.device.settings.ui.AppIcon
import org.lineageos.device.settings.ui.OnResume
import org.lineageos.device.settings.ui.SettingsScroll
import org.lineageos.device.settings.ui.appLabel
import org.lineageos.device.settings.ui.dolby.BandGain
import org.lineageos.device.settings.ui.dolby.ChipRow
import org.lineageos.device.settings.ui.dolby.CompactFrequencyResponseCurve
import org.lineageos.device.settings.ui.dolby.HeroCard
import org.lineageos.device.settings.ui.dolby.InteractiveFrequencyResponseCurve
import org.lineageos.device.settings.ui.dolby.LevelSlider
import org.lineageos.device.settings.ui.dolby.Tile
import org.lineageos.device.settings.ui.dolby.TilePicker
import org.lineageos.device.settings.ui.picker.RadioChoiceDialog

@Composable
private fun vector(icon: ImageVector): Painter = rememberVectorPainter(icon)

@Composable
private fun profileTiles(context: Context): List<Tile<Int>> {
    val names = context.resources.getStringArray(R.array.dolby_profile_entries)
    val values = context.resources.getStringArray(R.array.dolby_profile_values).map { it.toInt() }
    return values.mapIndexed { i, v ->
        Tile(v, names[i], vector(AudioIcons.dolbyProfile(v)))
    }
}

/** Built-in curves first, then the user's, as (key, label, 20 engine gains). */
private fun allPresets(context: Context): List<Triple<String, String, IntArray>> {
    val names = context.resources.getStringArray(R.array.dolby_preset_entries)
    val values = context.resources.getStringArray(R.array.dolby_preset_values)
    val builtIn = names.mapIndexed { i, n ->
        Triple("builtin:$i", n, values[i].split(",").map { it.trim().toInt() }.toIntArray())
    }
    val user = DolbyPresets(context).all().map { Triple("user:${it.name}", it.name, it.gains) }
    return builtIn + user
}

private fun matchingPresetKey(context: Context, gains: IntArray): String? =
    allPresets(context).firstOrNull { (_, _, g) -> g.contentEquals(gains) }?.first

/** The Dolby page shown when Dolby Atmos is the sound enhancement. */
@Composable
fun ColumnScope.DolbyControls(
    onOpenEqualizer: () -> Unit,
    onOpenAutoEq: () -> Unit,
    onOpenAppProfiles: () -> Unit,
) {
    val context = LocalContext.current
    val dolby = remember { DolbyController.get(context) }
    var revision by remember { mutableIntStateOf(0) }
    var status by remember { mutableStateOf<DolbyStatus.Snapshot?>(null) }
    var spatial by remember { mutableStateOf<SpatialAudio.State?>(null) }
    OnResume { revision++ }
    LaunchedEffect(Unit) {
        while (true) {
            status = withContext(Dispatchers.IO) { DolbyStatus.read(context) }
            spatial = withContext(Dispatchers.IO) { SpatialAudio.state(context) }
            delay(1000)
        }
    }

    val profile = remember(revision) { dolby.getProfile() }
    val endpoint = remember(revision) { DolbyTuning.currentEndpoint(context) }
    val onHeadphones = endpoint == DolbyTuning.Endpoint.HEADPHONE
    val onBluetooth = remember(revision) { DolbyTuning.currentBluetoothAddress(context) != null }
    val earbudTuning = remember(revision) { dolby.getEarbudTuning() }
    var earbudDialog by remember { mutableStateOf(false) }
    if (earbudDialog) {
        RadioChoiceDialog(
            title = stringResource(R.string.dolby_earbud_title),
            options = listOf("" to stringResource(R.string.dolby_earbud_default)) +
                DolbyTuning.earbudTunings,
            selectedKey = earbudTuning ?: "",
            onSelect = {
                dolby.setEarbudTuning(it.ifEmpty { null })
                earbudDialog = false
                revision++
            },
            onDismiss = { earbudDialog = false },
        )
    }

    HeroStatus(status, onHeadphones, spatial)

    PreferenceGroup(title = stringResource(R.string.dolby_profile_title)) {
        item {
            TilePicker(
                tiles = profileTiles(context),
                selected = profile,
                columns = 3,
                onSelect = {
                    dolby.setProfile(it)
                    revision++
                },
            )
        }
    }

    key(revision) { DolbySound(dolby, onHeadphones) { revision++ } }

    val gains = remember(revision) { dolby.getGeq() }
    val presetKey = remember(revision) { matchingPresetKey(context, gains) }
    val presets = remember(revision) { allPresets(context) }
    PreferenceGroup(title = stringResource(R.string.dolby_eq_title)) {
        item {
            CompactFrequencyResponseCurve(
                bandGains = gains.mapIndexed { i, g -> BandGain(DolbyController.BAND_FREQUENCIES_20[i], g) },
                modifier = Modifier.fillMaxWidth().height(96.dp),
            )
        }
        item {
            ChipRow(
                items = presets.map { it.first to it.second },
                selected = presetKey,
                onSelect = { key ->
                    presets.firstOrNull { it.first == key }?.let { dolby.setGeq(it.third) }
                    revision++
                },
            )
        }
        item {
            ClickablePreference(
                title = stringResource(R.string.dolby_eq_edit_title),
                summary = stringResource(R.string.dolby_eq_edit_summary),
                onClick = onOpenEqualizer,
            )
        }
    }

    PreferenceGroup(title = stringResource(R.string.dolby_headphones_title)) {
        spatial?.takeIf { onHeadphones && it.supported }?.let { s ->
            item {
                SwitchPreference(
                    title = stringResource(R.string.dolby_spatial_title),
                    summary = stringResource(
                        when {
                            s.device == null -> R.string.dolby_spatial_summary_no_device
                            !s.on -> R.string.dolby_spatial_summary_off
                            !s.available -> R.string.dolby_spatial_summary_unavailable
                            s.headTracking -> R.string.dolby_spatial_summary_head_tracking
                            else -> R.string.dolby_spatial_summary_on
                        }
                    ),
                    checked = s.on,
                    enabled = s.device != null,
                    onCheckedChange = {
                        SpatialAudio.setEnabled(context, it)
                        spatial = SpatialAudio.state(context)
                    },
                )
            }
            item {
                var stereo by remember { mutableStateOf(SpatialAudio.isStereoEnabled(context)) }
                SwitchPreference(
                    title = stringResource(R.string.dolby_spatial_stereo_title),
                    summary = stringResource(R.string.dolby_spatial_stereo_summary),
                    checked = stereo,
                    enabled = s.on,
                    onCheckedChange = {
                        stereo = it
                        SpatialAudio.setStereoEnabled(context, it)
                    },
                )
            }
        }
        if (onBluetooth) {
            item {
                ClickablePreference(
                    title = stringResource(R.string.dolby_earbud_title),
                    summary = earbudTuning?.let { id ->
                        DolbyTuning.earbudTunings.firstOrNull { it.first == id }?.second
                    } ?: stringResource(R.string.dolby_earbud_default),
                    onClick = { earbudDialog = true },
                )
            }
        }
        item {
            ClickablePreference(
                title = stringResource(R.string.dolby_autoeq_title),
                summary = AutoEqApply.lastAppliedId(context)?.let {
                    DolbyPresets(context).all().firstOrNull { it.gains.contentEquals(gains) }?.name
                } ?: stringResource(R.string.dolby_autoeq_summary),
                onClick = onOpenAutoEq,
            )
        }
    }

    DolbyAutomation(onOpenAppProfiles)

    DolbyLiveStatus(status)

    PreferenceGroup {
        item {
            ClickablePreference(
                title = stringResource(R.string.dolby_reset_title),
                summary = stringResource(R.string.dolby_reset_summary),
                onClick = {
                    dolby.resetProfile()
                    revision++
                },
            )
        }
    }
}

@Composable
private fun HeroStatus(
    status: DolbyStatus.Snapshot?,
    onHeadphones: Boolean,
    spatial: SpatialAudio.State?,
) {
    val context = LocalContext.current
    val processing = status != null && status.effect.on && status.processed.isNotEmpty()
    val pm = context.packageManager
    val apps = status?.playingUids
        ?.flatMap { uid -> pm.getPackagesForUid(uid)?.take(1) ?: emptyList() }
        ?.map { appLabel(context, it) }?.distinct().orEmpty()
    val subtitle = when {
        status == null -> ""
        !status.effect.exists -> stringResource(R.string.dolby_status_no_effect)
        !status.effect.hasControl -> stringResource(R.string.dolby_status_no_control)
        !status.effect.on -> stringResource(R.string.dolby_status_bypassed)
        status.processed.isNotEmpty() -> stringResource(R.string.dolby_status_processing)
        status.playing.isNotEmpty() -> stringResource(R.string.dolby_status_not_on_output)
        else -> stringResource(R.string.dolby_status_idle)
    }
    val spatialStatus = when {
        !onHeadphones || spatial?.on != true -> null
        !spatial.available -> stringResource(R.string.dolby_spatial_status_unavailable)
        spatial.headTracking -> stringResource(R.string.dolby_spatial_status_head_tracking)
        else -> stringResource(R.string.dolby_spatial_status_on)
    }
    HeroCard(
        title = stringResource(R.string.dolby_title),
        subtitle = listOfNotNull(subtitle.ifEmpty { null }, spatialStatus).joinToString(" · "),
        detail = apps.takeIf { it.isNotEmpty() }?.joinToString(", "),
        icon = vector(if (onHeadphones) Icons.Rounded.Headphones else Icons.Rounded.Speaker),
        active = processing,
    )
}

@Composable
private fun DolbySound(dolby: DolbyController, onHeadphones: Boolean, onChanged: () -> Unit) {
    val context = LocalContext.current
    var ieq by remember { mutableIntStateOf(dolby.getIeq()) }
    var dialogue by remember { mutableStateOf(dolby.getDialogue()) }
    var dialogueAmount by remember { mutableIntStateOf(dolby.getDialogueAmount()) }
    var bassLevel by remember { mutableIntStateOf(dolby.getBassLevel()) }
    var bassCurve by remember { mutableIntStateOf(dolby.getBassCurve()) }
    var midLevel by remember { mutableIntStateOf(dolby.getMidLevel()) }
    var trebleLevel by remember { mutableIntStateOf(dolby.getTrebleLevel()) }
    var leveler by remember { mutableStateOf(dolby.getVolumeLeveler()) }
    var hpVirt by remember { mutableStateOf(dolby.getHeadphoneVirtualizer()) }
    var spkVirt by remember { mutableStateOf(dolby.getSpeakerVirtualizer()) }
    var widening by remember { mutableIntStateOf(dolby.getStereoWidening()) }
    var ieqAmount by remember { mutableIntStateOf(dolby.getIeqAmount()) }
    var ducking by remember { mutableIntStateOf(dolby.getDialogueDucking()) }
    var levelerAmount by remember { mutableIntStateOf(dolby.getLevelerAmount()) }
    var reverb by remember { mutableIntStateOf(dolby.getReverbSuppression()) }
    var optimizer by remember { mutableStateOf(dolby.getAudioOptimizer()) }
    val earbud = remember { dolby.getEarbudTuning() }

    PreferenceGroup(title = stringResource(R.string.dolby_ieq_title)) {
        item {
            TilePicker(
                tiles = listOf(
                    Tile(0, stringResource(R.string.dolby_ieq_off), vector(Icons.Rounded.Block)),
                    Tile(1, stringResource(R.string.dolby_ieq_detailed), vector(Icons.Rounded.GraphicEq)),
                    Tile(2, stringResource(R.string.dolby_ieq_balanced), vector(Icons.Rounded.Balance)),
                    Tile(3, stringResource(R.string.dolby_ieq_warm), vector(Icons.Rounded.LocalFireDepartment)),
                ),
                selected = ieq,
                onSelect = {
                    ieq = it
                    dolby.setIeq(it)
                },
            )
        }
        if (ieq != 0) {
            item {
                LevelSlider(
                    title = stringResource(R.string.dolby_ieq_amount_title),
                    value = ieqAmount,
                    range = 0..16,
                    onValueChange = {
                        ieqAmount = it
                        dolby.setIeqAmount(it)
                    },
                )
            }
        }
    }

    PreferenceGroup(title = stringResource(R.string.dolby_sound_title)) {
        item {
            SwitchPreference(
                title = stringResource(R.string.dolby_dialogue_title),
                summary = stringResource(R.string.dolby_dialogue_summary),
                checked = dialogue,
                onCheckedChange = {
                    dialogue = it
                    dolby.setDialogue(it)
                },
            )
        }
        if (dialogue) {
            item {
                LevelSlider(
                    title = stringResource(R.string.dolby_dialogue_amount_title),
                    value = dialogueAmount,
                    range = 1..12,
                    onValueChange = {
                        dialogueAmount = it
                        dolby.setDialogueAmount(it)
                    },
                )
            }
            item {
                LevelSlider(
                    title = stringResource(R.string.dolby_dialogue_ducking_title),
                    summary = stringResource(R.string.dolby_dialogue_ducking_summary),
                    value = ducking,
                    range = 0..16,
                    format = { if (it == 0) context.getString(R.string.dolby_level_off) else "$it" },
                    onValueChange = {
                        ducking = it
                        dolby.setDialogueDucking(it)
                    },
                )
            }
        }
        item {
            SwitchPreference(
                title = stringResource(R.string.dolby_leveler_title),
                summary = stringResource(R.string.dolby_leveler_summary),
                checked = leveler,
                onCheckedChange = {
                    leveler = it
                    dolby.setVolumeLeveler(it)
                },
            )
        }
        if (leveler) {
            item {
                LevelSlider(
                    title = stringResource(R.string.dolby_leveler_amount_title),
                    value = levelerAmount,
                    range = 0..10,
                    onValueChange = {
                        levelerAmount = it
                        dolby.setLevelerAmount(it)
                    },
                )
            }
        }
        item {
            LevelSlider(
                title = stringResource(R.string.dolby_reverb_title),
                summary = stringResource(R.string.dolby_reverb_summary),
                value = reverb,
                range = 0..16,
                format = { if (it == 0) context.getString(R.string.dolby_level_off) else "$it" },
                onValueChange = {
                    reverb = it
                    dolby.setReverbSuppression(it)
                },
            )
        }
        if (onHeadphones && earbud == null) {
            item {
                SwitchPreference(
                    title = stringResource(R.string.dolby_optimizer_title),
                    summary = stringResource(R.string.dolby_optimizer_summary),
                    checked = optimizer,
                    onCheckedChange = {
                        optimizer = it
                        dolby.setAudioOptimizer(it)
                    },
                )
            }
        }
        if (onHeadphones) {
            item {
                SwitchPreference(
                    title = stringResource(R.string.dolby_hp_virtualizer_title),
                    summary = stringResource(R.string.dolby_hp_virtualizer_summary),
                    checked = hpVirt,
                    onCheckedChange = {
                        hpVirt = it
                        dolby.setHeadphoneVirtualizer(it)
                    },
                )
            }
            if (hpVirt) {
                item {
                    LevelSlider(
                        title = stringResource(R.string.dolby_widening_title),
                        value = widening,
                        range = 4..64,
                        onValueChange = {
                            widening = it
                            dolby.setStereoWidening(it)
                        },
                    )
                }
            }
        } else {
            item {
                SwitchPreference(
                    title = stringResource(R.string.dolby_spk_virtualizer_title),
                    summary = stringResource(R.string.dolby_spk_virtualizer_summary),
                    checked = spkVirt,
                    onCheckedChange = {
                        spkVirt = it
                        dolby.setSpeakerVirtualizer(it)
                    },
                )
            }
        }
    }

    PreferenceGroup(title = stringResource(R.string.dolby_tone_title)) {
        item {
            LevelSlider(
                title = stringResource(R.string.dolby_bass_title),
                summary = stringResource(R.string.dolby_bass_summary),
                value = bassLevel,
                range = 0..100,
                format = { if (it == 0) context.getString(R.string.dolby_level_off) else "$it%" },
                onValueChange = {
                    bassLevel = it
                    dolby.setBassLevel(it)
                    onChanged()
                },
            )
        }
        if (bassLevel > 0) {
            item {
                TilePicker(
                    tiles = listOf(
                        Tile(0, stringResource(R.string.dolby_bass_curve_balanced), vector(Icons.Rounded.Balance)),
                        Tile(1, stringResource(R.string.dolby_bass_curve_sub_boost), vector(Icons.Rounded.Waves)),
                        Tile(2, stringResource(R.string.dolby_bass_curve_punch), vector(Icons.Rounded.Bolt)),
                    ),
                    selected = bassCurve,
                    onSelect = {
                        bassCurve = it
                        dolby.setBassCurve(it)
                        onChanged()
                    },
                )
            }
        }
        item {
            LevelSlider(
                title = stringResource(R.string.dolby_mid_enhancer),
                summary = stringResource(R.string.dolby_mid_enhancer_summary),
                value = midLevel,
                range = 0..100,
                format = { if (it == 0) context.getString(R.string.dolby_level_off) else "$it%" },
                onValueChange = {
                    midLevel = it
                    dolby.setMidLevel(it)
                    onChanged()
                },
            )
        }
        item {
            LevelSlider(
                title = stringResource(R.string.dolby_treble_enhancer),
                summary = stringResource(R.string.dolby_treble_enhancer_summary),
                value = trebleLevel,
                range = 0..100,
                format = { if (it == 0) context.getString(R.string.dolby_level_off) else "$it%" },
                onValueChange = {
                    trebleLevel = it
                    dolby.setTrebleLevel(it)
                    onChanged()
                },
            )
        }
    }
}

@Composable
private fun DolbyAutomation(onOpenAppProfiles: () -> Unit) {
    val context = LocalContext.current
    val appProfiles = remember { AudioEffects.appProfiles(context) }
    val memory = remember { AudioEffects.deviceMemory(context) }
    var callBypass by remember { mutableStateOf(AudioEffects.isCallBypassEnabled(context)) }
    var perDevice by remember { mutableStateOf(memory.enabled) }
    var perApp by remember { mutableStateOf(appProfiles.enabled) }
    OnResume {
        perDevice = memory.enabled
        perApp = appProfiles.enabled
    }

    PreferenceGroup(title = stringResource(R.string.dolby_automation_title)) {
        item {
            ClickablePreference(
                title = stringResource(R.string.app_profiles_title),
                summary = if (perApp) {
                    stringResource(R.string.app_profiles_assigned, appProfiles.getAppsWithProfiles().size)
                } else {
                    stringResource(R.string.app_profiles_subtitle)
                },
                onClick = onOpenAppProfiles,
            )
        }
        item {
            SwitchPreference(
                title = stringResource(R.string.device_state_memory_title),
                summary = if (perApp) {
                    stringResource(R.string.device_state_memory_conflict_summary)
                } else {
                    stringResource(R.string.device_state_memory_summary)
                },
                checked = perDevice,
                onCheckedChange = {
                    AudioEffects.setDeviceMemoryEnabled(context, it)
                    perDevice = it
                    perApp = appProfiles.enabled
                },
            )
        }
        item {
            SwitchPreference(
                title = stringResource(R.string.dolby_call_bypass_title),
                summary = stringResource(R.string.dolby_call_bypass_summary),
                checked = callBypass,
                onCheckedChange = {
                    AudioEffects.setCallBypassEnabled(context, it)
                    callBypass = it
                },
            )
        }
    }
}

@Composable
private fun DolbyLiveStatus(s: DolbyStatus.Snapshot?) {
    if (s == null) return
    val context = LocalContext.current
    val viaDolby = stringResource(R.string.dolby_status_output_dolby)
    val bypass = stringResource(R.string.dolby_status_output_bypass)
    val noOutputs = stringResource(R.string.dolby_status_no_outputs)
    val outputs = s.playing.joinToString("\n") { o ->
        val devices = o.devices.joinToString(" + ") { friendlyDevice(context, it) }
        "$devices · ${o.type.lowercase()} · ${if (o.dap) viaDolby else bypass}"
    }.ifEmpty { noOutputs }
    val engine = stringResource(
        if (s.dmsRunning) R.string.dolby_status_engine_running else R.string.dolby_status_engine_down,
        s.version.ifEmpty { "DAX3" },
    )
    PreferenceGroup(title = stringResource(R.string.dolby_status_title)) {
        item {
            ClickablePreference(
                title = stringResource(R.string.dolby_status_outputs),
                summary = outputs,
                onClick = {},
            )
        }
        item {
            ClickablePreference(
                title = stringResource(R.string.dolby_status_engine),
                summary = engine,
                onClick = {},
            )
        }
    }
}

private fun friendlyDevice(context: Context, device: String): String = context.getString(
    when {
        device == "SPEAKER" || device == "SPEAKER_SAFE" -> R.string.dolby_device_speaker
        device.startsWith("WIRED") -> R.string.dolby_device_wired
        device.startsWith("BLUETOOTH") -> R.string.dolby_device_bluetooth
        device.startsWith("BLE") -> R.string.dolby_device_ble
        device.startsWith("USB") -> R.string.dolby_device_usb
        device == "EARPIECE" -> R.string.dolby_device_earpiece
        else -> R.string.dolby_device_other
    }
)

// ----- Equalizer -----

@Composable
fun DolbyEqualizerScreen(contentPadding: PaddingValues) {
    val context = LocalContext.current
    val dolby = remember { DolbyController.get(context) }
    val presetStore = remember { DolbyPresets(context) }
    val scope = rememberCoroutineScope()
    var mode by remember { mutableStateOf(dolby.getBandMode()) }
    var revision by remember { mutableIntStateOf(0) }
    val bands = remember(mode, revision) {
        mutableStateListOf<Int>().apply { dolby.getBands(mode).forEach { add(it) } }
    }
    val presets = remember(revision) { allPresets(context) }
    val presetKey = remember(revision) { matchingPresetKey(context, dolby.getGeq()) }
    var saving by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf<String?>(null) }

    fun toast(text: String) = Toast.makeText(context, text, Toast.LENGTH_SHORT).show()

    val importer = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { presetStore.import(uri) } }
            result.onSuccess { toast(context.getString(R.string.dolby_presets_imported, it.size)) }
                .onFailure { toast(context.getString(R.string.dolby_presets_import_failed)) }
            revision++
        }
    }
    val exporter = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(DolbyPresets.MIME_TYPE)
    ) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        scope.launch {
            val result = withContext(Dispatchers.IO) { runCatching { presetStore.export(presetStore.all(), uri) } }
            toast(
                context.getString(
                    if (result.isSuccess) R.string.dolby_presets_exported else R.string.dolby_presets_export_failed
                )
            )
        }
    }

    SettingsScroll(contentPadding) {
        PreferenceGroup(title = stringResource(R.string.dolby_eq_bands_title)) {
            item {
                TilePicker(
                    tiles = BandMode.entries.map { Tile(it, it.bands.toString()) },
                    selected = mode,
                    onSelect = {
                        dolby.setBandMode(it)
                        mode = it
                    },
                )
            }
            item {
                InteractiveFrequencyResponseCurve(
                    bandGains = bands.mapIndexed { i, g -> BandGain(mode.frequencies[i], g) },
                    onBandGainChange = { index, gain ->
                        bands[index] = gain.coerceIn(-DolbyController.GEQ_LIMIT, DolbyController.GEQ_LIMIT)
                        dolby.setBands(bands.toIntArray(), mode)
                    },
                    modifier = Modifier.fillMaxWidth().height(280.dp),
                    isActive = true,
                )
            }
        }

        PreferenceGroup(title = stringResource(R.string.dolby_eq_preset_title)) {
            item {
                ChipRow(
                    items = presets.map { it.first to it.second },
                    selected = presetKey,
                    onSelect = { key ->
                        presets.firstOrNull { it.first == key }?.let { dolby.setGeq(it.third) }
                        revision++
                    },
                )
            }
            item {
                ClickablePreference(
                    title = stringResource(R.string.dolby_presets_save),
                    onClick = { saving = true },
                )
            }
            val user = presets.filter { it.first.startsWith("user:") }
            if (user.isNotEmpty()) {
                item {
                    ClickablePreference(
                        title = stringResource(R.string.dolby_presets_delete),
                        summary = user.joinToString(", ") { it.second },
                        onClick = { deleting = user.first().second },
                    )
                }
            }
            item {
                ClickablePreference(
                    title = stringResource(R.string.dolby_presets_import),
                    onClick = { importer.launch(arrayOf("application/json", "application/octet-stream", "*/*")) },
                )
            }
            item {
                ClickablePreference(
                    title = stringResource(R.string.dolby_presets_paste),
                    onClick = {
                        runCatching { presetStore.importFromClipboard() }
                            .onSuccess { toast(context.getString(R.string.dolby_presets_imported, it.size)) }
                            .onFailure { toast(context.getString(R.string.dolby_presets_import_failed)) }
                        revision++
                    },
                )
            }
            if (user.isNotEmpty()) {
                item {
                    ClickablePreference(
                        title = stringResource(R.string.dolby_presets_export),
                        onClick = { exporter.launch("dolby_presets${DolbyPresets.FILE_EXTENSION}") },
                    )
                }
            }
            item {
                ClickablePreference(
                    title = stringResource(R.string.dolby_eq_reset),
                    onClick = {
                        dolby.setGeq(IntArray(DolbyController.GEQ_BANDS))
                        revision++
                    },
                )
            }
        }
    }

    if (saving) {
        var name by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { saving = false },
            title = { Text(stringResource(R.string.dolby_presets_save)) },
            text = {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    singleLine = true,
                    label = { Text(stringResource(R.string.dolby_presets_name)) },
                )
            },
            confirmButton = {
                TextButton(
                    enabled = name.isNotBlank(),
                    onClick = {
                        presetStore.save(name.trim(), dolby.getGeq(), mode)
                        saving = false
                        revision++
                    },
                ) { Text(stringResource(android.R.string.ok)) }
            },
            dismissButton = {
                TextButton(onClick = { saving = false }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }

    deleting?.let { first ->
        val user = presets.filter { it.first.startsWith("user:") }.map { it.second }
        var choice by remember(first) { mutableStateOf(first) }
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text(stringResource(R.string.dolby_presets_delete)) },
            text = {
                ChipRow(items = user.map { it to it }, selected = choice, onSelect = { choice = it })
            },
            confirmButton = {
                TextButton(onClick = {
                    presetStore.delete(choice)
                    deleting = null
                    revision++
                }) { Text(stringResource(R.string.dolby_presets_delete_confirm)) }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { Text(stringResource(android.R.string.cancel)) }
            },
        )
    }
}

// ----- AutoEQ -----

@Composable
fun DolbyAutoEqScreen(contentPadding: PaddingValues) {
    val context = LocalContext.current
    val repository = remember { AutoEqRepository(context) }
    val scope = rememberCoroutineScope()
    var loaded by remember { mutableStateOf(false) }
    var query by remember { mutableStateOf("") }
    var applying by remember { mutableStateOf<String?>(null) }
    var applied by remember { mutableStateOf(AutoEqApply.lastAppliedId(context)) }
    LaunchedEffect(Unit) {
        runCatching { repository.initialize() }
        loaded = true
    }
    val results: List<IndexEntry> = remember(loaded, query) {
        if (loaded) repository.search(query).take(MAX_RESULTS) else emptyList()
    }

    SettingsScroll(contentPadding) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text(stringResource(R.string.dolby_autoeq_search_hint)) },
            modifier = Modifier.fillMaxWidth(),
        )
        PreferenceGroup(
            title = if (loaded) {
                stringResource(R.string.dolby_autoeq_results_count, repository.search(query).size)
            } else {
                stringResource(R.string.dolby_autoeq_loading)
            },
        ) {
            if (loaded && results.isEmpty()) {
                item {
                    ClickablePreference(
                        title = stringResource(R.string.dolby_autoeq_no_results),
                        enabled = false,
                        onClick = {},
                    )
                }
            }
            results.forEach { entry ->
                item {
                    ClickablePreference(
                        title = entry.name,
                        summary = when (entry.id) {
                            applied -> stringResource(R.string.dolby_autoeq_currently_applied)
                            applying -> stringResource(R.string.dolby_autoeq_loading)
                            else -> "${entry.source} · ${entry.measurementRig}"
                        },
                        enabled = applying == null,
                        onClick = {
                            applying = entry.id
                            scope.launch {
                                val profile = withContext(Dispatchers.IO) {
                                    runCatching { repository.getProfile(entry.id) }.getOrNull()
                                }
                                val ok = profile != null &&
                                    withContext(Dispatchers.IO) { AutoEqApply.apply(context, entry.id, profile) }
                                Toast.makeText(
                                    context,
                                    context.getString(
                                        if (ok) R.string.dolby_autoeq_applied else R.string.dolby_autoeq_failed,
                                        entry.name,
                                    ),
                                    Toast.LENGTH_SHORT,
                                ).show()
                                if (ok) applied = entry.id
                                applying = null
                            }
                        },
                    )
                }
            }
        }
    }
}

private const val MAX_RESULTS = 60

// ----- App profiles -----

@Composable
fun DolbyAppProfilesScreen(contentPadding: PaddingValues) {
    val context = LocalContext.current
    val appProfiles = remember { AudioEffects.appProfiles(context) }
    var enabled by remember { mutableStateOf(appProfiles.enabled) }
    var headphoneOnly by remember { mutableStateOf(appProfiles.headphoneOnly) }
    var query by remember { mutableStateOf("") }
    var expanded by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    val apps = remember { launcherApps(context) }
    val assigned = remember(revision) { appProfiles.getAppsWithProfiles() }
    val profiles = profileTiles(context)
    val defaultTile = Tile(-1, stringResource(R.string.app_profiles_default), vector(Icons.Rounded.Block))

    SettingsScroll(contentPadding) {
        PreferenceGroup(title = stringResource(R.string.app_profiles_title)) {
            item {
                SwitchPreference(
                    title = stringResource(R.string.app_profiles_enable),
                    summary = if (AudioEffects.deviceMemory(context).enabled) {
                        stringResource(R.string.app_profile_conflict_summary)
                    } else {
                        stringResource(R.string.app_profiles_enable_summary)
                    },
                    checked = enabled,
                    onCheckedChange = {
                        AudioEffects.setAppProfilesEnabled(context, it)
                        enabled = it
                    },
                )
            }
            item {
                SwitchPreference(
                    title = stringResource(R.string.app_profiles_headphone_only),
                    summary = stringResource(R.string.app_profiles_headphone_only_summary),
                    checked = headphoneOnly,
                    enabled = enabled,
                    onCheckedChange = {
                        appProfiles.headphoneOnly = it
                        headphoneOnly = it
                    },
                )
            }
        }

        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            singleLine = true,
            placeholder = { Text(stringResource(R.string.app_profiles_search_placeholder)) },
            modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
        )

        val shown = apps.filter { query.isBlank() || it.second.contains(query, ignoreCase = true) }
            .sortedWith(compareBy({ it.first !in assigned }, { it.second.lowercase() }))
        PreferenceGroup(title = stringResource(R.string.app_profiles_subtitle)) {
            shown.forEach { (pkg, label) ->
                val profile = assigned[pkg] ?: -1
                item {
                    ClickablePreference(
                        title = label,
                        summary = profiles.firstOrNull { it.value == profile }?.label
                            ?: stringResource(R.string.app_profiles_default),
                        customIcon = { AppIcon(pkg) },
                        enabled = enabled,
                        onClick = { expanded = if (expanded == pkg) null else pkg },
                    )
                }
                if (expanded == pkg && enabled) {
                    item {
                        TilePicker(
                            tiles = listOf(defaultTile) + profiles,
                            selected = profile,
                            columns = 4,
                            onSelect = {
                                appProfiles.setAppProfile(pkg, it)
                                expanded = null
                                revision++
                            },
                        )
                    }
                }
            }
        }
        if (assigned.isNotEmpty()) {
            PreferenceGroup {
                item {
                    ClickablePreference(
                        title = stringResource(R.string.app_profiles_clear_all),
                        onClick = {
                            appProfiles.clearAllAppProfiles()
                            revision++
                        },
                    )
                }
            }
        }
    }
}

private fun launcherApps(context: Context): List<Pair<String, String>> {
    val intent = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
    return context.packageManager.queryIntentActivities(intent, PackageManager.ResolveInfoFlags.of(0))
        .map { it.activityInfo.packageName to it.loadLabel(context.packageManager).toString() }
        .distinctBy { it.first }
        .filter { it.first != context.packageName }
}
