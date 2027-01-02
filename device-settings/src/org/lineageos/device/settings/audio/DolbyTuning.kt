/*
 * SPDX-FileCopyrightText: 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.util.Log
import android.util.Xml
import java.io.File
import org.xmlpull.v1.XmlPullParser

/** Per-profile defaults of the device's Dolby tuning, for settings the user never changed. */
object DolbyTuning {
    private const val TAG = "DolbyTuning"
    private const val FILE = "/vendor/etc/dolby/dax-default.xml"
    private const val PROFILE_WIDE = "*"

    enum class Endpoint(val id: String) { SPEAKER("speaker"), HEADPHONE("headphone") }

    /** profile id -> endpoint id -> tag -> value; profile-wide values under [PROFILE_WIDE]. */
    private val defaults: Map<String, Map<String, Map<String, String>>> by lazy { load() }

    fun get(profile: Int, endpoint: Endpoint, tag: String): String? =
        defaults[profile.toString()]?.get(endpoint.id)?.get(tag)

    fun bool(profile: Int, endpoint: Endpoint, tag: String): Boolean? =
        get(profile, endpoint, tag)?.toBooleanStrictOrNull()

    fun int(profile: Int, endpoint: Endpoint, tag: String): Int? =
        get(profile, endpoint, tag)?.toIntOrNull()

    /** A value set for the whole profile, outside its endpoints. */
    fun profileInt(profile: Int, tag: String): Int? =
        defaults[profile.toString()]?.get(PROFILE_WIDE)?.get(tag)?.toIntOrNull()

    /** The IEQ preset the engine starts the profile with: 0 when IEQ is off. */
    fun ieq(profile: Int, endpoint: Endpoint): Int? {
        val enabled = bool(profile, endpoint, "ieq-enable") ?: return null
        if (!enabled) return 0
        return get(profile, endpoint, "ieq")?.let { id ->
            id.toIntOrNull() ?: when {
                "detailed" in id -> 1
                "balanced" in id -> 2
                "warm" in id -> 3
                else -> null
            }
        }
    }

    /** Where media plays now: the engine keeps separate speaker and headphone settings. */
    private fun mediaDevice(context: Context): AudioDeviceInfo? {
        val am = context.getSystemService(AudioManager::class.java)
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        return try {
            am.getAudioDevicesForAttributes(media).firstOrNull()
        } catch (e: RuntimeException) {
            null
        }
    }

    /** Address of the Bluetooth headphones media plays to, or null. */
    fun currentBluetoothAddress(context: Context): String? =
        mediaDevice(context)?.takeIf {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }?.address?.takeIf { it.isNotEmpty() }

    /** Earbud tunings in dax-default.xml as (device id, label). */
    val earbudTunings: List<Pair<String, String>> by lazy {
        bluetoothDevices.filterKeys { !it.startsWith("default_") }
            .map { (id, tuning) -> id to label(tuning) }
            .sortedBy { it.second.lowercase() }
    }

    private fun label(tuning: String): String =
        tuning.removePrefix("headphone_OPLUS_")
            .replace("Budspro2", "Buds Pro 2")
            .replace("_BEON", " (bass on)")
            .replace("_BEOFF", " (bass off)")
            .replace(Regex("(?<=[a-z])(?=[A-Z0-9])"), " ")

    /** Bluetooth `<device_id>` -> its `<tuning>` name. */
    private val bluetoothDevices: Map<String, String> by lazy {
        val result = linkedMapOf<String, String>()
        try {
            File(FILE).inputStream().use { input ->
                val parser = Xml.newPullParser()
                parser.setInput(input, null)
                var tuning: String? = null
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    if (parser.eventType == XmlPullParser.START_TAG) when (parser.name) {
                        "tuning" -> tuning = parser.getAttributeValue(null, "name")
                        "device_id" -> {
                            val id = parser.getAttributeValue(null, "id")
                            if (tuning != null && id != null &&
                                parser.getAttributeValue(null, "endpoint_port") == "bluetooth"
                            ) result[id] = tuning
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read $FILE", e)
        }
        result
    }

    /** The DMS port of the headphones media plays to, with its tuning device prefix, or null. */
    fun currentHeadphonePort(context: Context): Pair<Int, String>? {
        return when (mediaDevice(context)?.type) {
            AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLE_HEADSET,
            AudioDeviceInfo.TYPE_BLE_BROADCAST -> DolbyAudioEffect.PORT_BLUETOOTH to "bluetooth"
            AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_DEVICE ->
                DolbyAudioEffect.PORT_USB to "usb"
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_WIRED_HEADSET ->
                DolbyAudioEffect.PORT_HEADPHONE to "headphone"
            else -> null
        }
    }

    fun currentEndpoint(context: Context): Endpoint {
        val am = context.getSystemService(AudioManager::class.java)
        val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
        val type = try {
            am.getAudioDevicesForAttributes(media).firstOrNull()?.type
        } catch (e: RuntimeException) {
            null
        }
        return when (type) {
            null, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER_SAFE,
            AudioDeviceInfo.TYPE_BUILTIN_EARPIECE -> Endpoint.SPEAKER
            else -> Endpoint.HEADPHONE
        }
    }

    private fun load(): Map<String, Map<String, Map<String, String>>> {
        val result = mutableMapOf<String, MutableMap<String, MutableMap<String, String>>>()
        try {
            File(FILE).inputStream().use { input ->
                val parser = Xml.newPullParser()
                parser.setInput(input, null)
                var profile: String? = null
                var endpoint: MutableMap<String, String>? = null
                while (parser.next() != XmlPullParser.END_DOCUMENT) {
                    when (parser.eventType) {
                        XmlPullParser.START_TAG -> when {
                            parser.name == "profile" -> profile = parser.getAttributeValue(null, "id")
                            parser.name == "endpoint_type" && profile != null -> {
                                val id = parser.getAttributeValue(null, "id")
                                endpoint = result.getOrPut(profile) { mutableMapOf() }
                                    .getOrPut(id) { mutableMapOf() }
                            }
                            endpoint != null && parser.name == "include" -> {
                                (parser.getAttributeValue(null, "ieq_preset")
                                    ?: parser.getAttributeValue(null, "preset"))
                                    ?.let { endpoint["ieq"] = it }
                            }
                            endpoint != null -> parser.getAttributeValue(null, "value")
                                ?.let { endpoint[parser.name] = it }
                            profile != null -> parser.getAttributeValue(null, "value")?.let {
                                result.getOrPut(profile) { mutableMapOf() }
                                    .getOrPut(PROFILE_WIDE) { mutableMapOf() }[parser.name] = it
                            }
                        }
                        XmlPullParser.END_TAG -> when (parser.name) {
                            "endpoint_type" -> endpoint = null
                            "profile" -> profile = null
                        }
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Cannot read $FILE", e)
        }
        return result
    }
}
