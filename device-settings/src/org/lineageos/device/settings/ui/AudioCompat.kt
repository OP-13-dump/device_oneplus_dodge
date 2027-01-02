/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.device.settings.ui

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import androidx.annotation.ArrayRes
import androidx.annotation.DrawableRes
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.graphics.drawable.toBitmap
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.android.axion.compose.preferences.ClickablePreference
import com.android.axion.compose.preferences.LocalPreferencePosition
import com.android.axion.compose.preferences.preferenceShape
import org.lineageos.device.settings.ui.picker.RadioChoiceDialog
import kotlin.math.roundToInt

@Composable
internal fun PrefIcon(@DrawableRes id: Int) {
    val context = LocalContext.current
    val uiMode = context.resources.configuration.uiMode
    val drawable = remember(id, uiMode) {
        ContextCompat.getDrawable(context, id)?.mutate()
    } ?: return
    Icon(
        painter = rememberDrawablePainter(drawable),
        contentDescription = null,
        modifier = Modifier.size(24.dp),
        tint = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
internal fun IconListPreference(
    title: String,
    options: List<Pair<String, String>>,
    value: String,
    onValueChange: (String) -> Unit,
    @DrawableRes icon: Int,
    enabled: Boolean = true,
) {
    var show by remember { mutableStateOf(false) }
    val selectedLabel = options.firstOrNull { it.first == value }?.second
    ClickablePreference(
        title = title,
        summary = selectedLabel,
        enabled = enabled,
        customIcon = { PrefIcon(icon) },
        onClick = { show = true },
    )
    if (show && enabled) {
        RadioChoiceDialog(
            title = title,
            options = options,
            selectedKey = value,
            onSelect = {
                onValueChange(it)
                show = false
            },
            onDismiss = { show = false },
        )
    }
}

@Composable
internal fun rememberAppPainter(packageName: String): Painter? {
    val context = LocalContext.current
    val drawable = remember(packageName) {
        try {
            context.packageManager.getApplicationIcon(packageName)
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }
    } ?: return null
    return rememberDrawablePainter(drawable)
}

@Composable
internal fun rememberDrawablePainter(drawable: Drawable): Painter {
    val bitmap = remember(drawable) { drawable.toBitmap().asImageBitmap() }
    return BitmapPainter(bitmap)
}

@Composable
internal fun AppIcon(packageName: String) {
    val painter = rememberAppPainter(packageName)
    if (painter != null) {
        Image(
            painter = painter,
            contentDescription = null,
            modifier = Modifier.size(32.dp),
        )
    }
}

@Composable
internal fun SettingsScroll(
    contentPadding: PaddingValues,
    content: @Composable ColumnScope.() -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        content = content,
    )
}

@Composable
internal fun OnResume(block: () -> Unit) {
    val latest by rememberUpdatedState(block)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) latest()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
}

internal fun arrayOptions(
    context: Context,
    @ArrayRes entriesRes: Int,
    @ArrayRes valuesRes: Int,
): List<Pair<String, String>> {
    val entries = context.resources.getStringArray(entriesRes)
    val values = context.resources.getStringArray(valuesRes)
    return values.zip(entries)
}

internal fun appLabel(context: Context, packageName: String): String = try {
    val info = context.packageManager.getApplicationInfo(packageName, 0)
    context.packageManager.getApplicationLabel(info).toString()
} catch (_: PackageManager.NameNotFoundException) {
    packageName
}

@Composable
internal fun CustomSeekBar(
    title: String,
    value: Int,
    onValueChange: (Int) -> Unit,
    min: Int = 0,
    max: Int = 100,
    modifier: Modifier = Modifier,
    summary: String? = null,
    interval: Int = 1,
    defaultValue: Int? = null,
    enabled: Boolean = true,
    continuousUpdates: Boolean = false,
    formatValue: ((Int) -> String)? = null,
    customIcon: @Composable (() -> Unit)? = null,
) {
    val upper = max.coerceAtLeast(min)
    val step = interval.coerceAtLeast(1)
    val latestOnValueChange by rememberUpdatedState(onValueChange)
    var current by remember { mutableIntStateOf(value.coerceIn(min, upper)) }

    LaunchedEffect(value, min, upper) {
        current = value.coerceIn(min, upper)
    }

    val shape = preferenceShape(LocalPreferencePosition.current)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceBright)
            .alpha(if (enabled) 1f else 0.38f)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurface,
            )
            Text(
                text = formatValue?.invoke(current) ?: current.toString(),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }
        if (!summary.isNullOrEmpty()) {
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        val stepsCount = if (upper > min && step > 0) ((upper - min) / step - 1).coerceAtLeast(0) else 0
        Slider(
            value = current.toFloat(),
            onValueChange = { raw ->
                val snapped = (min + ((raw - min) / step).roundToInt() * step).coerceIn(min, upper)
                if (snapped != current) {
                    current = snapped
                    if (continuousUpdates) latestOnValueChange(snapped)
                }
            },
            onValueChangeFinished = {
                if (!continuousUpdates) latestOnValueChange(current)
            },
            valueRange = min.toFloat()..upper.toFloat(),
            steps = stepsCount,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}
