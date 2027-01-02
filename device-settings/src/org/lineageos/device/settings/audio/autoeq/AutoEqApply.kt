/*
 * Copyright (C) 2024-2026 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio.autoeq

import android.content.Context
import org.lineageos.device.settings.R
import org.lineageos.device.settings.audio.DolbyController
import org.lineageos.device.settings.audio.DolbyPresets

/** Turns an AutoEQ GraphicEQ curve into the equalizer bands and applies it as a preset. */
object AutoEqApply {
    private const val PREFS = "dolby_autoeq"
    private const val KEY_LAST_APPLIED = "last_applied_id"

    fun lastAppliedId(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_LAST_APPLIED, null)

    fun apply(context: Context, id: String, profile: AutoEqProfile): Boolean {
        val parsed = parseAutoEqString(profile.graphicEq)
        if (parsed.isEmpty()) return false
        val dolby = DolbyController.get(context)
        val mode = dolby.getBandMode()
        val bands = IntArray(mode.bands) {
            interpolateGainForFrequency(mode.frequencies[it], parsed)
                .coerceIn(-DolbyController.GEQ_LIMIT, DolbyController.GEQ_LIMIT)
        }
        val gains = dolby.toEngineBands(bands, mode)
        val name = context.getString(R.string.dolby_autoeq_preset_name, profile.name)
        DolbyPresets(context).save(name, gains, mode)
        dolby.setGeq(gains)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putString(KEY_LAST_APPLIED, id).apply()
        return true
    }

    private fun parseAutoEqString(eqString: String): Map<Int, Int> {
        val map = mutableMapOf<Int, Int>()
        val cleanString = eqString.removePrefix("GraphicEQ:").trim()
        for (pair in cleanString.split(";")) {
            val parts = pair.trim().split(Regex("\\s+"))
            if (parts.size == 2) {
                val hz = parts[0].toIntOrNull()
                val db = parts[1].toFloatOrNull()
                if (hz != null && db != null) map[hz] = (db * 10).toInt()
            }
        }
        return map
    }

    private fun interpolateGainForFrequency(targetHz: Int, autoEqData: Map<Int, Int>): Int {
        autoEqData[targetHz]?.let { return it }
        val sortedFreqs = autoEqData.keys.sorted()
        val lowerHz = sortedFreqs.lastOrNull { it < targetHz }
        val upperHz = sortedFreqs.firstOrNull { it > targetHz }
        if (lowerHz == null) return autoEqData[upperHz] ?: 0
        if (upperHz == null) return autoEqData[lowerHz] ?: 0
        val lowerGain = autoEqData.getValue(lowerHz)
        val upperGain = autoEqData.getValue(upperHz)
        val ratio = (targetHz - lowerHz).toFloat() / (upperHz - lowerHz)
        return (lowerGain + ratio * (upperGain - lowerGain)).toInt()
    }
}
