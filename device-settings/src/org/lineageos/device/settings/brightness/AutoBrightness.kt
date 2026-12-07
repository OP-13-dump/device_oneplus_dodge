/*
 * SPDX-FileCopyrightText: 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.device.settings.brightness

import android.content.Context
import android.hardware.display.BrightnessConfiguration
import android.hardware.display.DisplayManager
import android.os.UserHandle
import android.provider.Settings
import android.util.Log
import androidx.preference.PreferenceManager
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

/** User auto-brightness curve, handed to the display manager. */
object AutoBrightness {
    private const val TAG = "AutoBrightness"

    // ----- Curve -----

    private const val KEY_DARK = "ab_curve_dark"
    private const val KEY_INDOOR = "ab_curve_indoor"
    private const val KEY_OUTDOOR = "ab_curve_outdoor"
    private const val KEY_MEMORY = "ab_memory_minutes"
    val CURVE_RANGE = 40..200
    val MEMORY_RANGE = 0..60

    /** Brightness of each light range against the stock curve, in percent. */
    data class Curve(val dark: Int = 100, val indoor: Int = 100, val outdoor: Int = 100) {
        val isDefault get() = dark == 100 && indoor == 100 && outdoor == 100
    }

    enum class CurvePreset(val curve: Curve) {
        DIMMER(Curve(70, 80, 90)),
        STOCK(Curve()),
        BRIGHTER(Curve(130, 120, 110)),
    }

    private fun prefs(context: Context) = PreferenceManager.getDefaultSharedPreferences(context)

    fun curve(context: Context): Curve = prefs(context).run {
        Curve(getInt(KEY_DARK, 100), getInt(KEY_INDOOR, 100), getInt(KEY_OUTDOOR, 100))
    }

    /** How long the user's own slider moves are kept, in minutes; 0 keeps the system default. */
    fun memoryMinutes(context: Context): Int = prefs(context).getInt(KEY_MEMORY, 0)

    fun setCurve(context: Context, curve: Curve) {
        prefs(context).edit()
            .putInt(KEY_DARK, curve.dark)
            .putInt(KEY_INDOOR, curve.indoor)
            .putInt(KEY_OUTDOOR, curve.outdoor)
            .apply()
        applyCurve(context, curve, memoryMinutes(context))
    }

    fun setMemoryMinutes(context: Context, minutes: Int) {
        prefs(context).edit().putInt(KEY_MEMORY, minutes).apply()
        applyCurve(context, curve(context), minutes)
    }

    /** The stock curve, lux to nits. */
    fun defaultCurve(context: Context): Pair<FloatArray, FloatArray>? = runCatching {
        context.getSystemService(DisplayManager::class.java)
            .defaultBrightnessConfiguration?.curve?.let { it.first to it.second }
    }.onFailure { Log.w(TAG, "No default brightness curve", it) }.getOrNull()

    /** The stock curve with [curve] laid over it: each light range scaled, blended in between. */
    fun scaledCurve(base: Pair<FloatArray, FloatArray>, curve: Curve): Pair<FloatArray, FloatArray> {
        val (lux, nits) = base
        val out = FloatArray(nits.size)
        for (i in nits.indices) {
            out[i] = nits[i] * factor(lux[i], curve)
            if (i > 0) out[i] = max(out[i], out[i - 1])
        }
        return lux.copyOf() to out
    }

    /** Dark below 5 lux, indoors 50 to 300 lux, outdoors above 3000 lux, smooth in between. */
    private fun factor(lux: Float, c: Curve): Float {
        fun blend(from: Int, to: Int, a: Float, b: Float): Float {
            val t = ((log10(lux.coerceAtLeast(0.1f)) - log10(a)) / (log10(b) - log10(a)))
                .coerceIn(0f, 1f)
            return (from + (to - from) * t) / 100f
        }
        return when {
            lux <= 50f -> blend(c.dark, c.indoor, 5f, 50f)
            lux <= 300f -> c.indoor / 100f
            else -> blend(c.indoor, c.outdoor, 300f, 3000f)
        }
    }

    /** Hands the curve to the display manager; the stock curve and timeout clear it. */
    fun applyCurve(context: Context, curve: Curve, memoryMinutes: Int, tag: String = "") {
        val dm = context.getSystemService(DisplayManager::class.java)
        runCatching {
            if (curve.isDefault && memoryMinutes == 0 && tag.isEmpty()) {
                dm.setBrightnessConfiguration(null)
                return
            }
            val base = defaultCurve(context) ?: return
            val (lux, nits) = scaledCurve(base, curve)
            val builder = BrightnessConfiguration.Builder(lux, nits)
                .setDescription("dodge$tag")
            if (memoryMinutes > 0) {
                builder.setShortTermModelTimeoutMillis(memoryMinutes * 60_000L)
            }
            dm.setBrightnessConfiguration(builder.build())
        }.onFailure { Log.e(TAG, "Cannot set the brightness curve", it) }
    }

    /** Re-applies the curve after boot (the display manager keeps it, this only repairs). */
    fun restore(context: Context) {
        val curve = curve(context)
        val memory = memoryMinutes(context)
        if (!curve.isDefault || memory > 0) applyCurve(context, curve, memory)
    }

    /** Drops what was learned from the user's own slider moves. */
    fun forgetAdjustments(context: Context) {
        Settings.System.putFloatForUser(
            context.contentResolver,
            Settings.System.SCREEN_AUTO_BRIGHTNESS_ADJ,
            0f,
            UserHandle.USER_CURRENT,
        )
        // A new configuration resets the short-term model.
        applyCurve(context, curve(context), memoryMinutes(context), System.currentTimeMillis().toString())
    }

    /** Back to the device's own auto-brightness. */
    fun resetAll(context: Context) {
        prefs(context).edit().remove(KEY_DARK).remove(KEY_INDOOR).remove(KEY_OUTDOOR)
            .remove(KEY_MEMORY).apply()
        applyCurve(context, Curve(), 0)
    }
}
