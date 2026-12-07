/*
 * SPDX-FileCopyrightText: 2026 The PenguinOS Project
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.hardware.display.DisplayManager
import android.provider.Settings
import android.view.Display
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.lineageos.device.settings.R
import org.lineageos.device.settings.brightness.AutoBrightness
import org.lineageos.device.settings.brightness.AutoBrightness.Tunable
import java.util.Locale
import kotlin.math.log10
import kotlin.math.roundToInt

private const val MAX_LUX = 40000f

@Composable
internal fun AutoBrightnessScreen(onBack: () -> Unit) {
    val context = LocalContext.current.applicationContext
    var curve by remember { mutableStateOf(AutoBrightness.curve(context)) }
    var memory by remember { mutableIntStateOf(AutoBrightness.memoryMinutes(context)) }
    var values by remember { mutableStateOf(AutoBrightness.read(context)) }
    val base = remember { AutoBrightness.defaultCurve(context) }
    val lux = rememberAmbientLux(context)
    val autoOn = liveSnapshot(isAutoOn(context), intervalMs = 1000L) { isAutoOn(context) }

    fun setCurve(value: AutoBrightness.Curve) {
        curve = value
        AutoBrightness.setCurve(context, value)
    }

    fun set(tunable: Tunable, value: Int) {
        AutoBrightness.set(context, tunable, value)
        values = AutoBrightness.read(context)
    }

    PartsScaffold(R.string.ab_title, onBack) { padding ->
        ScrollControls(padding) {
            ControlCard {
                SwitchRow(
                    title = stringResource(R.string.ab_enable_title),
                    summary = when {
                        !autoOn -> stringResource(R.string.ab_hero_off)
                        lux < 0f -> stringResource(R.string.ab_enable_summary)
                        else -> stringResource(R.string.ab_hero_live, formatLux(lux), screenPercent(context))
                    },
                    checked = autoOn,
                ) { enabled ->
                    Settings.System.putInt(
                        context.contentResolver,
                        Settings.System.SCREEN_BRIGHTNESS_MODE,
                        if (enabled) Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC
                        else Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
                    )
                }
            }

            ControlSection(stringResource(R.string.ab_curve_title)) {
                if (base != null) {
                    CurvePreview(base, AutoBrightness.scaledCurve(base, curve), lux)
                }
                SegmentedRow(
                    options = listOf(
                        SegmentOption("DIMMER", stringResource(R.string.ab_curve_dimmer)),
                        SegmentOption("STOCK", stringResource(R.string.ab_curve_stock)),
                        SegmentOption("BRIGHTER", stringResource(R.string.ab_curve_brighter)),
                    ),
                    selectedKey = AutoBrightness.CurvePreset.entries
                        .firstOrNull { it.curve == curve }?.name.orEmpty(),
                ) { setCurve(AutoBrightness.CurvePreset.valueOf(it).curve) }

                CurveSlider(R.string.ab_curve_dark, R.string.ab_curve_dark_summary, curve.dark) {
                    setCurve(curve.copy(dark = it))
                }
                CurveSlider(R.string.ab_curve_indoor, R.string.ab_curve_indoor_summary, curve.indoor) {
                    setCurve(curve.copy(indoor = it))
                }
                CurveSlider(R.string.ab_curve_outdoor, R.string.ab_curve_outdoor_summary, curve.outdoor) {
                    setCurve(curve.copy(outdoor = it))
                }
            }

            ControlSection(stringResource(R.string.ab_response_title)) {
                SegmentedRow(
                    options = listOf(
                        SegmentOption("RELAXED", stringResource(R.string.ab_response_relaxed)),
                        SegmentOption("BALANCED", stringResource(R.string.ab_response_balanced)),
                        SegmentOption("QUICK", stringResource(R.string.ab_response_quick)),
                    ),
                    selectedKey = AutoBrightness.matchingResponse(values)?.name.orEmpty(),
                ) {
                    AutoBrightness.applyResponse(context, AutoBrightness.Response.valueOf(it))
                    values = AutoBrightness.read(context)
                }
                TunableSlider(values, Tunable.BRIGHTEN_DEBOUNCE, R.string.ab_brighten_debounce,
                    R.string.ab_brighten_debounce_summary, ::seconds, ::set)
                TunableSlider(values, Tunable.DARKEN_DEBOUNCE, R.string.ab_darken_debounce,
                    R.string.ab_darken_debounce_summary, ::seconds, ::set)
                TunableSlider(values, Tunable.HORIZON_SHORT, R.string.ab_horizon_short,
                    R.string.ab_horizon_short_summary, ::seconds, ::set)
                TunableSlider(values, Tunable.HORIZON_LONG, R.string.ab_horizon_long,
                    R.string.ab_horizon_long_summary, ::seconds, ::set)
                TunableSlider(values, Tunable.SENSOR_RATE, R.string.ab_sensor_rate,
                    R.string.ab_sensor_rate_summary, ::millis, ::set)
            }

            ControlSection(stringResource(R.string.ab_sensitivity_title)) {
                TunableSlider(values, Tunable.BRIGHTEN_MIN_LUX, R.string.ab_brighten_min,
                    R.string.ab_brighten_min_summary, ::luxValue, ::set)
                TunableSlider(values, Tunable.DARKEN_MIN_LUX, R.string.ab_darken_min,
                    R.string.ab_darken_min_summary, ::luxValue, ::set)
                TunableSlider(values, Tunable.BRIGHTEN_SCALE, R.string.ab_brighten_scale,
                    R.string.ab_brighten_scale_summary, ::percent, ::set)
                TunableSlider(values, Tunable.DARKEN_SCALE, R.string.ab_darken_scale,
                    R.string.ab_darken_scale_summary, ::percent, ::set)
                TunableSlider(values, Tunable.LEVEL_THRESHOLD, R.string.ab_level_threshold,
                    R.string.ab_level_threshold_summary, ::percent, ::set)
            }

            ControlSection(stringResource(R.string.ab_transitions_title)) {
                TunableSlider(values, Tunable.RAMP_INCREASE, R.string.ab_ramp_increase,
                    R.string.ab_ramp_increase_summary, ::percentPerSecond, ::set)
                TunableSlider(values, Tunable.RAMP_DECREASE, R.string.ab_ramp_decrease,
                    R.string.ab_ramp_decrease_summary, ::percentPerSecond, ::set)
                TunableSlider(values, Tunable.RAMP_INCREASE_MAX, R.string.ab_ramp_increase_max,
                    R.string.ab_ramp_increase_max_summary, ::seconds, ::set)
                TunableSlider(values, Tunable.RAMP_DECREASE_MAX, R.string.ab_ramp_decrease_max,
                    R.string.ab_ramp_decrease_max_summary, ::seconds, ::set)
            }

            ControlSection(stringResource(R.string.ab_learning_title)) {
                ValueSlider(
                    title = stringResource(R.string.ab_memory),
                    summary = stringResource(R.string.ab_memory_summary),
                    value = memory,
                    range = AutoBrightness.MEMORY_RANGE,
                    label = {
                        if (it == 0) context.getString(R.string.ab_memory_default)
                        else context.getString(R.string.ab_memory_minutes, it)
                    },
                ) {
                    memory = it
                    AutoBrightness.setMemoryMinutes(context, it)
                }
                SettingDivider()
                ControlRow(
                    title = stringResource(R.string.ab_forget),
                    summary = stringResource(R.string.ab_forget_summary),
                    onClick = { AutoBrightness.forgetAdjustments(context) },
                )
                SettingDivider()
                ControlRow(
                    title = stringResource(R.string.ab_reset),
                    summary = stringResource(R.string.ab_reset_summary),
                    onClick = {
                        AutoBrightness.resetAll(context)
                        curve = AutoBrightness.curve(context)
                        memory = AutoBrightness.memoryMinutes(context)
                        values = AutoBrightness.read(context)
                    },
                )
            }
            InfoCard(stringResource(R.string.ab_note))
        }
    }
}

@Composable
private fun TunableSlider(
    values: Map<Tunable, Int>,
    tunable: Tunable,
    title: Int,
    summary: Int,
    format: (Int) -> String,
    onChange: (Tunable, Int) -> Unit,
) {
    ValueSlider(
        title = stringResource(title),
        summary = stringResource(summary) + "\n" +
            stringResource(R.string.ab_default, format(tunable.default)),
        value = values[tunable] ?: tunable.default,
        range = tunable.range,
        label = format,
        step = tunable.step,
    ) { onChange(tunable, it) }
}

@Composable
private fun CurveSlider(title: Int, summary: Int, value: Int, onChange: (Int) -> Unit) {
    ValueSlider(
        title = stringResource(title),
        summary = stringResource(summary),
        value = value,
        range = AutoBrightness.CURVE_RANGE,
        label = { "$it%" },
        onChange = onChange,
    )
}

/** Continuous slider that applies on release; no tick marks for wide ranges. */
@Composable
private fun ValueSlider(
    title: String,
    summary: String,
    value: Int,
    range: IntRange,
    label: (Int) -> String,
    step: Int = 1,
    onChange: (Int) -> Unit,
) {
    fun snap(raw: Float) = ((raw / step).roundToInt() * step).coerceIn(range)
    var draft by remember(value) { mutableFloatStateOf(value.toFloat()) }
    Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp)) {
        Text(
            text = "$title · ${label(snap(draft))}",
            style = MaterialTheme.typography.bodyLarge,
        )
        Text(
            text = summary,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Slider(
            value = draft,
            onValueChange = { draft = it },
            onValueChangeFinished = { onChange(snap(draft)) },
            valueRange = range.first.toFloat()..range.last.toFloat(),
        )
    }
}

/** Stock curve dashed, the user's solid, and where the light is now; lux on a log scale. */
@Composable
private fun CurvePreview(
    base: Pair<FloatArray, FloatArray>,
    tuned: Pair<FloatArray, FloatArray>,
    lux: Float,
) {
    val primary = MaterialTheme.colorScheme.primary
    val outline = MaterialTheme.colorScheme.outline
    val grid = MaterialTheme.colorScheme.outlineVariant
    Canvas(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 12.dp).height(140.dp)) {
        val maxNits = maxOf(base.second.maxOrNull() ?: 1f, tuned.second.maxOrNull() ?: 1f)
        fun x(l: Float) = size.width * (log10(l + 1f) / log10(MAX_LUX + 1f)).coerceIn(0f, 1f)
        fun y(n: Float) = size.height * (1f - (n / maxNits).coerceIn(0f, 1f))
        for (decade in listOf(10f, 100f, 1000f, 10000f)) {
            drawLine(grid, Offset(x(decade), 0f), Offset(x(decade), size.height), 1.dp.toPx())
        }
        fun path(curve: Pair<FloatArray, FloatArray>) = Path().apply {
            curve.first.forEachIndexed { i, l ->
                val p = Offset(x(l), y(curve.second[i]))
                if (i == 0) moveTo(p.x, p.y) else lineTo(p.x, p.y)
            }
            lineTo(size.width, y(curve.second.last()))
        }
        drawPath(
            path(base), outline,
            style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(12f, 10f))),
        )
        drawPath(path(tuned), primary, style = Stroke(3.dp.toPx()))
        if (lux >= 0f) {
            drawCircle(primary, 6.dp.toPx(), Offset(x(lux), y(interpolate(tuned, lux))))
        }
    }
}

private fun interpolate(curve: Pair<FloatArray, FloatArray>, lux: Float): Float {
    val (xs, ys) = curve
    if (lux <= xs.first()) return ys.first()
    for (i in 1 until xs.size) {
        if (lux <= xs[i]) {
            val t = (lux - xs[i - 1]) / (xs[i] - xs[i - 1])
            return ys[i - 1] + (ys[i] - ys[i - 1]) * t
        }
    }
    return ys.last()
}

@Composable
private fun rememberAmbientLux(context: Context): Float {
    var lux by remember { mutableFloatStateOf(-1f) }
    DisposableEffect(Unit) {
        val manager = context.getSystemService(SensorManager::class.java)
        val sensor = manager?.getDefaultSensor(Sensor.TYPE_LIGHT)
        val listener = object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                lux = event.values[0]
            }

            override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {}
        }
        if (sensor != null) {
            manager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_NORMAL)
        }
        onDispose { manager?.unregisterListener(listener) }
    }
    return lux
}

private fun isAutoOn(context: Context) = Settings.System.getInt(
    context.contentResolver,
    Settings.System.SCREEN_BRIGHTNESS_MODE,
    Settings.System.SCREEN_BRIGHTNESS_MODE_MANUAL,
) == Settings.System.SCREEN_BRIGHTNESS_MODE_AUTOMATIC

private fun screenPercent(context: Context): Int = runCatching {
    val display = context.getSystemService(DisplayManager::class.java)
    (display.getBrightness(Display.DEFAULT_DISPLAY).coerceIn(0f, 1f) * 100).roundToInt()
}.getOrDefault(0)

private fun formatLux(lux: Float) =
    if (lux < 10f) String.format(Locale.US, "%.1f", lux) else lux.roundToInt().toString()

private fun percent(value: Int) = "$value%"

private fun percentPerSecond(value: Int) = "$value%/s"

private fun millis(value: Int) = "$value ms"

private fun luxValue(value: Int) = "$value lx"

private fun seconds(ms: Int): String {
    val text = String.format(Locale.US, "%.2f", ms / 1000f).trimEnd('0').trimEnd('.')
    return "$text s"
}
