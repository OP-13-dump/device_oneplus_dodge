/*
 * Copyright (C) 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.Spatializer
import android.os.SystemProperties
import android.provider.Settings
import android.util.Log

/** Android spatial audio (the Dolby spatializer) for the headphones media plays to. */
object SpatialAudio {

    private const val TAG = "SpatialAudio"

    /** Read by the audio policy: send stereo media to the spatializer too. */
    private const val STEREO_PROP = "persist.audio.stereo_spatialization"
    private const val PREFS = "spatial_audio"
    private const val KEY_STEREO = "stereo"
    /** Where the switch lived before it moved here. */
    private const val LEGACY_STEREO_SETTING = "spatial_audio_stereo"

    private val HEADPHONE_TYPES = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_BROADCAST,
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
    )

    private val MEDIA = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()

    data class State(
        /** The device has a spatializer at all. */
        val supported: Boolean,
        /** Headphones media currently plays to, or null. */
        val device: AudioDeviceAttributes?,
        /** Spatial audio is on for [device]. */
        val on: Boolean,
        /** The spatializer can render for [device] right now. */
        val available: Boolean,
        /** Head tracking is on for [device]. */
        val headTracking: Boolean,
    )

    private fun spatializer(context: Context): Spatializer? =
        context.getSystemService(AudioManager::class.java)?.spatializer

    private fun headphones(context: Context): AudioDeviceAttributes? {
        val am = context.getSystemService(AudioManager::class.java) ?: return null
        return try {
            am.getDevicesForAttributes(MEDIA).firstOrNull { it.type in HEADPHONE_TYPES }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot read the media device", e)
            null
        }
    }

    private fun mediaDevice(context: Context): AudioDeviceAttributes? {
        val am = context.getSystemService(AudioManager::class.java) ?: return null
        return try {
            am.getDevicesForAttributes(MEDIA).firstOrNull()
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot read the media device", e)
            null
        }
    }

    fun state(context: Context): State {
        val s = spatializer(context)
        if (s == null ||
            s.immersiveAudioLevel == Spatializer.SPATIALIZER_IMMERSIVE_LEVEL_NONE
        ) {
            return State(false, null, false, false, false)
        }
        val device = headphones(context) ?: return State(true, null, false, false, false)
        return try {
            val on = s.isEnabled && s.compatibleAudioDevices.contains(device)
            State(
                supported = true,
                device = device,
                on = on,
                available = on && s.isAvailableForDevice(device),
                headTracking = on && s.hasHeadTracker(device) && s.isHeadTrackerEnabled(device),
            )
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot read the spatializer state", e)
            State(true, device, false, false, false)
        }
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    /** The "Spatialize stereo audio" switch. */
    fun isStereoEnabled(context: Context): Boolean =
        prefs(context).getBoolean(
            KEY_STEREO,
            Settings.Global.getInt(context.contentResolver, LEGACY_STEREO_SETTING, 0) != 0,
        )

    fun setStereoEnabled(context: Context, on: Boolean) {
        prefs(context).edit().putBoolean(KEY_STEREO, on).apply()
        applyStereo(context)
    }

    /** Spatializes stereo media on any output spatial audio is on for, except under O-Reality. */
    fun applyStereo(context: Context) {
        val want =
            isStereoEnabled(context) &&
                AudioEffects.getMode(context) != AudioEffects.MODE_OREALITY &&
                isOnForMediaDevice(context)
        if (SystemProperties.getBoolean(STEREO_PROP, false) == want) return
        try {
            SystemProperties.set(STEREO_PROP, want.toString())
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot set $STEREO_PROP", e)
            return
        }
        reroute(context)
    }

    private fun isOnForMediaDevice(context: Context): Boolean {
        val s = spatializer(context) ?: return false
        val device = mediaDevice(context) ?: return false
        return try {
            s.isEnabled && s.compatibleAudioDevices.contains(device)
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot read the spatializer state", e)
            false
        }
    }

    /** Has the spatializer route playing media again, so the new stereo choice takes effect. */
    private fun reroute(context: Context) {
        val s = spatializer(context) ?: return
        val device = mediaDevice(context) ?: return
        try {
            if (s.isEnabled && s.compatibleAudioDevices.contains(device)) {
                s.removeCompatibleAudioDevice(device)
                s.addCompatibleAudioDevice(device)
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot reroute media through the spatializer", e)
        }
    }

    /** Turns spatial audio on or off for the headphones media plays to. */
    fun setEnabled(context: Context, on: Boolean) {
        val s = spatializer(context) ?: return
        val device = headphones(context) ?: return
        try {
            if (on) {
                s.addCompatibleAudioDevice(device)
                if (!s.isEnabled) s.setEnabled(true)
            } else {
                s.removeCompatibleAudioDevice(device)
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot switch spatial audio", e)
        }
    }
}
