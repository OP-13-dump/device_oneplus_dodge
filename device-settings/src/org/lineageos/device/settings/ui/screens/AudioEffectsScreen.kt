/*
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.device.settings.ui.screens

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.IBinder
import android.os.RemoteException
import android.os.SystemProperties
import android.provider.Settings
import android.util.Log
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import com.android.axion.compose.preferences.ClickablePreference
import com.android.axion.compose.preferences.PreferenceGroup
import com.android.axion.compose.preferences.SwitchPreference
import com.oplus.audio.effectcenter.IOplusEffectService
import org.lineageos.device.settings.R
import org.lineageos.device.settings.audio.AudioEffects
import org.lineageos.device.settings.audio.AudioIcons
import org.lineageos.device.settings.ui.CustomSeekBar
import org.lineageos.device.settings.ui.IconListPreference
import org.lineageos.device.settings.ui.OnResume
import org.lineageos.device.settings.ui.SettingsScroll
import org.lineageos.device.settings.ui.arrayOptions
import org.lineageos.device.settings.ui.dolby.Tile
import org.lineageos.device.settings.ui.dolby.TilePicker
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Block
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource

private const val TAG = "AudioEffectsScreen"

@Composable
fun AudioEffectsScreen(
    contentPadding: PaddingValues,
    onOpenDolbyEqualizer: () -> Unit = {},
    onOpenDolbyAutoEq: () -> Unit = {},
    onOpenDolbyAppProfiles: () -> Unit = {},
) {
    val context = LocalContext.current
    var mode by remember { mutableIntStateOf(AudioEffects.getMode(context)) }
    OnResume { mode = AudioEffects.getMode(context) }
    val modeTiles = listOf(
        Tile(AudioEffects.MODE_OFF, stringResource(R.string.audio_effects_mode_off),
            rememberVectorPainter(Icons.Rounded.Block)),
        Tile(AudioEffects.MODE_OREALITY, stringResource(R.string.audio_effects_mode_oreality),
            painterResource(R.drawable.ic_oreality)),
        Tile(AudioEffects.MODE_DOLBY, stringResource(R.string.audio_effects_mode_dolby),
            painterResource(R.drawable.ic_dolby_qs)),
    )

    SettingsScroll(contentPadding) {
        PreferenceGroup(title = stringResource(R.string.audio_effects_mode_title)) {
            item {
                TilePicker(
                    tiles = modeTiles,
                    selected = mode,
                    onSelect = {
                        mode = it
                        AudioEffects.setMode(context, it)
                    },
                )
            }
        }
        when (mode) {
            AudioEffects.MODE_OREALITY -> OrealityControls()
            AudioEffects.MODE_DOLBY -> DolbyControls(
                onOpenEqualizer = onOpenDolbyEqualizer,
                onOpenAutoEq = onOpenDolbyAutoEq,
                onOpenAppProfiles = onOpenDolbyAppProfiles,
            )
        }
        CallsControls()
    }
}

// ----- Calls -----

private const val VOICE_ISOLATION_PROP = "ro.oplus.audio.voice_isolation"
private const val VOICE_ISOLATION_SETTING = "penguin_voice_isolation"

@Composable
private fun ColumnScope.CallsControls() {
    if (!SystemProperties.getBoolean(VOICE_ISOLATION_PROP, false)) return
    val context = LocalContext.current
    fun read() = Settings.Secure.getInt(context.contentResolver, VOICE_ISOLATION_SETTING, 0) == 1
    var voiceIsolation by remember { mutableStateOf(read()) }
    // The Quick Settings tile switches the same setting.
    OnResume { voiceIsolation = read() }
    PreferenceGroup(title = stringResource(R.string.calls_title)) {
        item {
            SwitchPreference(
                title = stringResource(R.string.voice_isolation_title),
                summary = stringResource(R.string.voice_isolation_summary),
                checked = voiceIsolation,
                onCheckedChange = {
                    voiceIsolation = it
                    Settings.Secure.putInt(
                        context.contentResolver,
                        VOICE_ISOLATION_SETTING,
                        if (it) 1 else 0,
                    )
                },
            )
        }
    }
}

// ----- O-Reality -----

private const val OREALITY_MODE_CUSTOM = 6
private const val OREALITY_EQ_MIN = -6
private const val OREALITY_EQ_MAX = 6
private val OREALITY_BANDS = listOf(
    "31 Hz", "62 Hz", "125 Hz", "250 Hz", "500 Hz",
    "1 kHz", "2 kHz", "4 kHz", "8 kHz", "16 kHz",
)

/** Stock presets, indexed by preset type - 1 (type 0 is the user's custom curve). */
private val OREALITY_PRESETS = listOf(
    intArrayOf(2, 3, 1, -1, 1, 2, 3, 2, 1, 1),      // Pop
    intArrayOf(3, 4, 2, -2, 0, 3, 4, 2, 1, 0),      // Rock
    intArrayOf(5, 5, 3, 0, 1, 2, 3, 4, 3, 2),       // Electronic
    intArrayOf(1, 1, 0, -1, 0, 2, 3, 2, 0, 1),      // Classical
    intArrayOf(-3, -2, -1, 2, 3, 4, 5, 3, 2, 1),    // Vocal enhancement
    intArrayOf(6, 5, 5, 3, 1, 0, 0, 0, 0, 0),       // Bass boost
    intArrayOf(0, 0, 0, 0, 1, 2, 4, 5, 6, 5),       // Treble boost
)

private fun isHeadsetOn(context: Context): Boolean {
    val am = context.getSystemService(AudioManager::class.java)
    return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).any {
        when (it.type) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLE_HEADSET -> true
            else -> false
        }
    }
}

@Composable
private fun ColumnScope.OrealityControls() {
    val context = LocalContext.current
    var service by remember { mutableStateOf<IOplusEffectService?>(null) }
    var effectMode by remember { mutableIntStateOf(0) }
    var preset by remember { mutableIntStateOf(0) }
    val gains = remember {
        mutableStateListOf<Int>().apply { repeat(OREALITY_BANDS.size) { add(0) } }
    }

    fun refresh(s: IOplusEffectService?) {
        if (s == null) return
        try {
            val headset = isHeadsetOn(context)
            effectMode = s.effectCategory
            preset = s.getCustomPresetEQType(headset)
            val g = s.getCustomGeqBandGains(headset)
            if (g != null && g.size == gains.size) {
                g.forEachIndexed { i, v -> gains[i] = v.coerceIn(OREALITY_EQ_MIN, OREALITY_EQ_MAX) }
            }
        } catch (e: RemoteException) {
            Log.e(TAG, "AudioEffectCenter query failed", e)
        } catch (e: RuntimeException) {
            Log.e(TAG, "AudioEffectCenter query failed", e)
        }
    }

    fun call(block: (IOplusEffectService) -> Unit) {
        val s = service ?: return
        try {
            block(s)
        } catch (e: RemoteException) {
            Log.e(TAG, "AudioEffectCenter call failed", e)
        } catch (e: RuntimeException) {
            Log.e(TAG, "AudioEffectCenter call failed", e)
        }
    }

    DisposableEffect(Unit) {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                val s = IOplusEffectService.Stub.asInterface(binder)
                service = s
                refresh(s)
            }

            override fun onServiceDisconnected(name: ComponentName) {
                service = null
            }
        }
        val intent = Intent(AudioEffects.OREALITY_ACTION).setPackage(AudioEffects.OREALITY_PACKAGE)
        val bound = try {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (e: SecurityException) {
            Log.e(TAG, "Cannot bind to AudioEffectCenter", e)
            false
        }
        onDispose {
            if (bound) context.unbindService(connection)
            service = null
        }
    }
    OnResume { refresh(service) }

    val connected = service != null
    val modeOptions = arrayOptions(context, R.array.oreality_mode_entries, R.array.oreality_mode_values)
    val presetOptions = arrayOptions(
        context, R.array.oreality_eq_preset_entries, R.array.oreality_eq_preset_values,
    )

    PreferenceGroup(title = stringResource(R.string.oreality_title)) {
        item {
            TilePicker(
                tiles = modeOptions.map { (v, label) ->
                    Tile(v.toInt(), label, rememberVectorPainter(AudioIcons.orealityMode(v.toInt())))
                },
                selected = effectMode,
                columns = 2,
                enabled = connected,
                onSelect = { v ->
                    call { it.setEffectCategory(v) }
                    effectMode = v
                },
            )
        }
        if (!connected) {
            item {
                ClickablePreference(
                    title = stringResource(R.string.oreality_unavailable),
                    enabled = false,
                    onClick = {},
                )
            }
        }
    }

    if (effectMode == OREALITY_MODE_CUSTOM) {
        PreferenceGroup(title = stringResource(R.string.oreality_eq_title)) {
            item {
                IconListPreference(
                    title = stringResource(R.string.oreality_eq_preset_title),
                    options = presetOptions,
                    value = preset.toString(),
                    enabled = connected,
                    icon = R.drawable.ic_settings_device,
                    onValueChange = { v ->
                        val p = v.toInt()
                        if (p in 1..OREALITY_PRESETS.size) {
                            OREALITY_PRESETS[p - 1].forEachIndexed { i, g -> gains[i] = g }
                        }
                        call { it.setCustomGeqBandGains(gains.toIntArray(), isHeadsetOn(context), p) }
                        preset = p
                    },
                )
            }
            OREALITY_BANDS.forEachIndexed { i, label ->
                item {
                    CustomSeekBar(
                        title = label,
                        value = gains[i],
                        min = OREALITY_EQ_MIN,
                        max = OREALITY_EQ_MAX,
                        defaultValue = 0,
                        enabled = connected,
                        formatValue = { if (it > 0) "+$it" else it.toString() },
                        onValueChange = { v ->
                            gains[i] = v
                            // Moving a band turns the curve into the user's custom one.
                            call { it.setCustomGeqBandGains(gains.toIntArray(), isHeadsetOn(context), 0) }
                            preset = 0
                        },
                    )
                }
            }
        }
    }
}
