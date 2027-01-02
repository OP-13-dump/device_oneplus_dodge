/*
 * Copyright (C) 2024-2025 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.content.Context
import android.content.SharedPreferences
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log

/** Dolby settings remembered per audio device: the speaker, wired headphones and each Bluetooth device. */
class DeviceMemory(context: Context) {

    private val appContext = context.applicationContext
    private val settings = appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
    private var currentKey: String? = null

    var enabled: Boolean
        get() = settings.getBoolean(KEY_ENABLED, false)
        set(value) {
            settings.edit().putBoolean(KEY_ENABLED, value).apply()
            currentKey = if (value) outputKey() else null
        }

    fun deviceKey(device: AudioDeviceInfo): String = when (device.type) {
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
        AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER,
        AudioDeviceInfo.TYPE_BLE_BROADCAST -> {
            val addr = device.address?.takeIf { it.isNotBlank() } ?: "unknown"
            "bt_${addr.replace(":", "_")}"
        }
        AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
        AudioDeviceInfo.TYPE_WIRED_HEADSET,
        AudioDeviceInfo.TYPE_USB_HEADSET,
        AudioDeviceInfo.TYPE_USB_DEVICE -> "wired_headphones"
        AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "builtin_speaker"
        else -> "device_type_${device.type}"
    }

    fun deviceDisplayName(device: AudioDeviceInfo): String {
        val productName = device.productName?.toString()?.takeIf { it.isNotBlank() }
        return when (device.type) {
            AudioDeviceInfo.TYPE_BUILTIN_SPEAKER -> "Phone Speaker"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_WIRED_HEADSET -> productName ?: "Wired Headphones"
            AudioDeviceInfo.TYPE_USB_HEADSET,
            AudioDeviceInfo.TYPE_USB_DEVICE -> productName ?: "USB Audio"
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_SPEAKER,
            AudioDeviceInfo.TYPE_BLE_BROADCAST -> productName ?: "Bluetooth Device"
            else -> productName ?: "Audio Device"
        }
    }

    /** The device media plays on now. */
    fun currentDevice(): AudioDeviceInfo? {
        val am = appContext.getSystemService(AudioManager::class.java)
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val target = try {
            am.getAudioDevicesForAttributes(media).firstOrNull()
        } catch (e: RuntimeException) {
            null
        } ?: return null
        return am.getDevices(AudioManager.GET_DEVICES_OUTPUTS).firstOrNull {
            it.type == target.type && (target.address.isEmpty() || it.address == target.address)
        }
    }

    private fun outputKey(): String? = currentDevice()?.let { deviceKey(it) }

    /** Starts tracking the device in use, so the first change knows what to save. */
    fun prime() {
        if (enabled) currentKey = outputKey()
    }

    /**
     * Called when the output changes: remembers the settings of the device left and brings back
     * those of the new one. Returns true when the stored settings changed.
     */
    fun onOutputChanged(): Boolean {
        if (!enabled) return false
        val newKey = outputKey() ?: return false
        val oldKey = currentKey
        if (newKey == oldKey) return false
        oldKey?.let { saveSnapshot(it) }
        currentKey = newKey
        return restoreSnapshot(newKey)
    }

    fun saveSnapshot(deviceKey: String) {
        val dolby = DolbyController.get(appContext)
        val profile = dolby.getSelectedProfile()
        val editor = devicePrefs(deviceKey).edit().clear()
        editor.putInt(KEY_VERSION, SNAPSHOT_VERSION)
        copy(dolby.mainPrefs(), editor, prefix = "main.")
        copy(dolby.profilePrefsFor(profile), editor, prefix = "profile.")
        editor.apply()
        Log.d(TAG, "Snapshot saved for device=$deviceKey profile=$profile")
    }

    fun restoreSnapshot(deviceKey: String): Boolean {
        val stored = devicePrefs(deviceKey)
        if (stored.getInt(KEY_VERSION, -1) != SNAPSHOT_VERSION) {
            Log.d(TAG, "No snapshot for device=$deviceKey")
            return false
        }
        val dolby = DolbyController.get(appContext)
        val main = dolby.mainPrefs().edit()
        val all = stored.all
        all.filterKeys { it.startsWith("main.") }.forEach { (k, v) -> put(main, k.removePrefix("main."), v) }
        main.commit()
        val profileEditor = dolby.profilePrefsFor(dolby.getSelectedProfile()).edit().clear()
        all.filterKeys { it.startsWith("profile.") }
            .forEach { (k, v) -> put(profileEditor, k.removePrefix("profile."), v) }
        profileEditor.commit()
        Log.d(TAG, "Snapshot restored for device=$deviceKey")
        return true
    }

    fun clearSnapshot(deviceKey: String) {
        devicePrefs(deviceKey).edit().clear().apply()
    }

    private fun copy(from: SharedPreferences, to: SharedPreferences.Editor, prefix: String) {
        from.all.forEach { (k, v) -> put(to, prefix + k, v) }
    }

    private fun put(editor: SharedPreferences.Editor, key: String, value: Any?) {
        when (value) {
            is Boolean -> editor.putBoolean(key, value)
            is Int -> editor.putInt(key, value)
            is Long -> editor.putLong(key, value)
            is Float -> editor.putFloat(key, value)
            is String -> editor.putString(key, value)
        }
    }

    private fun devicePrefs(deviceKey: String): SharedPreferences =
        appContext.getSharedPreferences("device_state_$deviceKey", Context.MODE_PRIVATE)

    companion object {
        private const val TAG = "DolbyDeviceMemory"
        private const val PREFS_SETTINGS = "dolby_device_memory"
        private const val KEY_ENABLED = "device_state_memory_enabled"
        private const val KEY_VERSION = "snapshot_version"
        private const val SNAPSHOT_VERSION = 1
    }
}
