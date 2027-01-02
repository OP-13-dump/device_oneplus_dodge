/*
 * SPDX-FileCopyrightText: 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.media.AudioAttributes
import android.media.AudioDeviceAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import org.lineageos.device.settings.R

class DolbyTileService : TileService() {

    override fun onStartListening() {
        super.onStartListening()
        update()
    }

    override fun onClick() {
        super.onClick()
        AudioEffects.toggleEffects(this)
        update()
    }

    private fun update() {
        val tile = qsTile ?: return
        val mode = AudioEffects.getMode(this)
        tile.state = if (mode != AudioEffects.MODE_OFF) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.label = getString(R.string.audio_effects_title)
        tile.icon = android.graphics.drawable.Icon.createWithResource(
            this,
            if (mode == AudioEffects.MODE_OREALITY) R.drawable.ic_oreality else R.drawable.ic_dolby_qs,
        )
        // The profile playing now (an app profile may stand in for the user's own) and where
        // the sound goes, so the tile tells what Dolby is doing without opening its page.
        val effect =
            when (mode) {
                AudioEffects.MODE_DOLBY -> profileName(DolbyController.get(this).getProfile())
                AudioEffects.MODE_OREALITY -> getString(R.string.oreality_title)
                else -> null
            }
        tile.subtitle =
            if (effect == null) {
                getString(R.string.audio_effects_mode_off)
            } else {
                listOfNotNull(effect, outputName()).joinToString(" · ")
            }
        tile.stateDescription = tile.subtitle
        tile.updateTile()
    }

    private fun profileName(profile: Int): String? {
        val values = resources.getStringArray(R.array.dolby_profile_values)
        val names = resources.getStringArray(R.array.dolby_profile_entries)
        val index = values.indexOf(profile.toString())
        return names.getOrNull(index)
    }

    private fun outputName(): String? {
        val am = getSystemService(AudioManager::class.java) ?: return null
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val device: AudioDeviceAttributes =
            runCatching { am.getDevicesForAttributes(media).firstOrNull() }.getOrNull()
                ?: return null
        val info =
            am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
                it.type == device.type && (device.address.isEmpty() || it.address == device.address)
            }
        return when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER,
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE -> getString(R.string.dolby_tile_speaker)
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_USB_HEADSET -> getString(R.string.dolby_tile_headphones)
            else -> info?.productName?.toString()?.takeIf { it.isNotBlank() }
        }
    }
}
