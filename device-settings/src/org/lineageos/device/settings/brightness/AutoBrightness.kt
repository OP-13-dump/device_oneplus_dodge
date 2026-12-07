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
import java.util.Locale
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.roundToInt

/** User auto-brightness: the curve and the tuning in [SETTING]. */
object AutoBrightness {
    private const val TAG = "AutoBrightness"

    /** Read by com.android.server.display.AutoBrightnessTuning. */
    const val SETTING = "penguin_auto_brightness_tuning"

    /** One tuning value; [scale] converts the slider value. */
    enum class Tunable(
        val key: String,
        val default: Int,
        val range: IntRange,
        val scale: Float = 1f,
        val step: Int = 1,
    ) {
        BRIGHTEN_DEBOUNCE("brighten_debounce", 2500, 0..10000, step = 250),
        DARKEN_DEBOUNCE("darken_debounce", 4000, 0..15000, step = 250),
        HORIZON_SHORT("horizon_short", 2000, 250..10000, step = 250),
        HORIZON_LONG("horizon_long", 10000, 1000..30000, step = 1000),
        SENSOR_RATE("sensor_rate", 200, 50..1000, step = 50),
        BRIGHTEN_SCALE("brighten_scale", 100, 25..300, 0.01f, step = 5),
        DARKEN_SCALE("darken_scale", 100, 25..200, 0.01f, step = 5),
        BRIGHTEN_MIN_LUX("brighten_min_lux", 3, 0..30),
        DARKEN_MIN_LUX("darken_min_lux", 1, 0..20),
        LEVEL_THRESHOLD("level_threshold", 10, 0..40),
        RAMP_INCREASE("ramp_increase", 25, 2..100, 0.01f),
        RAMP_DECREASE("ramp_decrease", 10, 2..100, 0.01f),
        RAMP_INCREASE_MAX("ramp_increase_max", 3000, 250..10000, step = 250),
        RAMP_DECREASE_MAX("ramp_decrease_max", 4000, 250..15000, step = 250),
    }

    /** Ready-made response settings; anything not listed stays at its default. */
    enum class Response(val values: Map<Tunable, Int>) {
        RELAXED(
            mapOf(
                Tunable.BRIGHTEN_DEBOUNCE to 4000,
                Tunable.DARKEN_DEBOUNCE to 8000,
                Tunable.HORIZON_SHORT to 3000,
                Tunable.HORIZON_LONG to 15000,
                Tunable.BRIGHTEN_SCALE to 150,
                Tunable.DARKEN_SCALE to 120,
                Tunable.BRIGHTEN_MIN_LUX to 5,
                Tunable.DARKEN_MIN_LUX to 2,
                Tunable.LEVEL_THRESHOLD to 15,
                Tunable.RAMP_INCREASE_MAX to 5000,
                Tunable.RAMP_DECREASE_MAX to 6000,
            )
        ),
        BALANCED(emptyMap()),
        QUICK(
            mapOf(
                Tunable.BRIGHTEN_DEBOUNCE to 750,
                Tunable.DARKEN_DEBOUNCE to 2000,
                Tunable.HORIZON_SHORT to 1000,
                Tunable.HORIZON_LONG to 5000,
                Tunable.BRIGHTEN_SCALE to 60,
                Tunable.DARKEN_SCALE to 70,
                Tunable.BRIGHTEN_MIN_LUX to 1,
                Tunable.DARKEN_MIN_LUX to 1,
                Tunable.LEVEL_THRESHOLD to 5,
                Tunable.RAMP_INCREASE_MAX to 1500,
                Tunable.RAMP_DECREASE_MAX to 2500,
            )
        ),
    }

    /** The values that make up a response preset. */
    val responseTunables = Response.entries.flatMap { it.values.keys }.toSet()

    // ----- Timing and thresholds -----

    fun read(context: Context): Map<Tunable, Int> {
        val raw = Settings.Secure.getStringForUser(
            context.contentResolver, SETTING, UserHandle.USER_CURRENT,
        ).orEmpty()
        val stored = raw.split(';').mapNotNull { pair ->
            val eq = pair.indexOf('=')
            if (eq <= 0) return@mapNotNull null
            val tunable = Tunable.entries.firstOrNull { it.key == pair.substring(0, eq) }
            val value = pair.substring(eq + 1).toFloatOrNull()
            if (tunable == null || value == null) null
            else tunable to (value / tunable.scale).roundToInt().coerceIn(tunable.range)
        }.toMap()
        return Tunable.entries.associateWith { stored[it] ?: it.default }
    }

    fun write(context: Context, values: Map<Tunable, Int>) {
        val raw = values.filter { (t, v) -> v != t.default }.entries
            .sortedBy { it.key.ordinal }
            .joinToString(";") { (t, v) -> "${t.key}=${format(v * t.scale)}" }
        Settings.Secure.putStringForUser(
            context.contentResolver, SETTING, raw.ifEmpty { null }, UserHandle.USER_CURRENT,
        )
    }

    fun set(context: Context, tunable: Tunable, value: Int) {
        write(context, read(context) + (tunable to value.coerceIn(tunable.range)))
    }

    fun applyResponse(context: Context, response: Response) {
        val values = read(context).toMutableMap()
        responseTunables.forEach { values[it] = response.values[it] ?: it.default }
        write(context, values)
    }

    /** The preset the current values match, or null when they were changed by hand. */
    fun matchingResponse(values: Map<Tunable, Int>): Response? = Response.entries.firstOrNull { r ->
        responseTunables.all { values[it] == (r.values[it] ?: it.default) }
    }

    private fun format(v: Float): String =
        if (v == v.roundToInt().toFloat()) v.roundToInt().toString() else String.format(Locale.US, "%.3f", v)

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
        write(context, emptyMap())
        prefs(context).edit().remove(KEY_DARK).remove(KEY_INDOOR).remove(KEY_OUTDOOR)
            .remove(KEY_MEMORY).apply()
        applyCurve(context, Curve(), 0)
    }
}
