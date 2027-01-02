/*
 * Copyright (C) 2024-2025 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import java.io.IOException
import org.json.JSONArray
import org.json.JSONObject
import org.lineageos.device.settings.audio.DolbyController.BandMode

/** The user's own equalizer presets, stored as 20 engine bands, and their .ldp files. */
class DolbyPresets(private val context: Context) {

    data class Preset(val name: String, val gains: IntArray, val mode: BandMode)

    private val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun all(): List<Preset> = prefs.all.mapNotNull { (name, value) ->
        val parts = (value as? String)?.split("|") ?: return@mapNotNull null
        val gains = parts[0].split(",").mapNotNull { it.trim().toIntOrNull() }
        if (gains.size != DolbyController.GEQ_BANDS) return@mapNotNull null
        val mode = parts.getOrNull(1)?.let { modeOf(it) } ?: BandMode.TEN
        Preset(name, gains.toIntArray(), mode)
    }.sortedBy { it.name.lowercase() }

    fun save(name: String, gains: IntArray, mode: BandMode) {
        prefs.edit().putString(name, "${gains.joinToString(",")}|${mode.bands}").apply()
    }

    fun delete(name: String) {
        prefs.edit().remove(name).apply()
    }

    fun toJson(preset: Preset): JSONObject = JSONObject().apply {
        put("version", FILE_VERSION)
        put("name", preset.name)
        put("timestamp", System.currentTimeMillis())
        put("createdBy", "Lunaris Dolby Manager")
        put("bandMode", preset.mode.bands.toString())
        put("bandCount", preset.mode.bands)
        put("bandGains", JSONArray().apply {
            preset.mode.indices.forEachIndexed { i, engineBand ->
                put(JSONObject().apply {
                    put("frequency", preset.mode.frequencies[i])
                    put("gain", preset.gains[engineBand])
                })
            }
        })
    }

    fun fromJson(json: JSONObject): Preset {
        if (json.optInt("version", 1) > FILE_VERSION) {
            throw IllegalArgumentException("Preset version not supported")
        }
        val mode = modeOf(json.optString("bandMode", "10")) ?: BandMode.TEN
        val array = json.getJSONArray("bandGains")
        if (array.length() != mode.bands) {
            throw IllegalArgumentException(
                "Band count mismatch: expected ${mode.bands}, got ${array.length()}"
            )
        }
        val bands = IntArray(mode.bands) { array.getJSONObject(it).getInt("gain") }
        val engine = DolbyController.get(context).toEngineBands(bands, mode)
        return Preset(json.getString("name"), engine, mode)
    }

    /** One preset, or every preset of a multi-preset file. */
    fun parse(text: String): List<Preset> {
        val json = JSONObject(text)
        if (!json.has("presets")) return listOf(fromJson(json))
        val array = json.getJSONArray("presets")
        return List(array.length()) { fromJson(array.getJSONObject(it)) }
    }

    fun export(presets: List<Preset>, uri: Uri) {
        val json = if (presets.size == 1) {
            toJson(presets[0])
        } else {
            JSONObject().apply {
                put("version", FILE_VERSION)
                put("count", presets.size)
                put("timestamp", System.currentTimeMillis())
                put("supportsBandModes", true)
                put("presets", JSONArray().apply { presets.forEach { put(toJson(it)) } })
            }
        }
        context.contentResolver.openOutputStream(uri)?.bufferedWriter()?.use {
            it.write(json.toString(2))
        } ?: throw IOException("Cannot open $uri")
    }

    fun import(uri: Uri): List<Preset> {
        val text = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            ?: throw IOException("Cannot open $uri")
        return parse(text).onEach { save(it.name, it.gains, it.mode) }
    }

    fun copyToClipboard(preset: Preset) {
        val clipboard = context.getSystemService(ClipboardManager::class.java)
        clipboard.setPrimaryClip(
            ClipData.newPlainText("Dolby Preset: ${preset.name}", toJson(preset).toString(2))
        )
    }

    fun importFromClipboard(): List<Preset> {
        val clip = context.getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
            ?: throw IllegalStateException("No data in clipboard")
        return parse(text).onEach { save(it.name, it.gains, it.mode) }
    }

    private fun modeOf(value: String) = BandMode.entries.firstOrNull { it.bands.toString() == value }

    companion object {
        private const val PREFS = "dolby_presets"
        private const val FILE_VERSION = 2
        const val MIME_TYPE = "application/json"
        const val FILE_EXTENSION = ".ldp"
    }
}
