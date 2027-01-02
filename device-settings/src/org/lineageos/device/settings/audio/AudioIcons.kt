/*
 * SPDX-FileCopyrightText: 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.Icon
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.AutoAwesome
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.MusicNote
import androidx.compose.material.icons.rounded.Nightlight
import androidx.compose.material.icons.rounded.RecordVoiceOver
import androidx.compose.material.icons.rounded.SportsEsports
import androidx.compose.material.icons.rounded.SurroundSound
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Weekend
import androidx.compose.material.icons.rounded.Work
import androidx.compose.ui.graphics.PathFillType
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.VectorGroup
import androidx.compose.ui.graphics.vector.VectorPath
import androidx.compose.ui.graphics.vector.toPath

/** The icons of the Dolby profiles and O-Reality sound effects, shared by every place shows them. */
object AudioIcons {
    const val OREALITY_SMART = 0
    const val OREALITY_IMMERSIVE = 4
    const val OREALITY_FIDELITY = 5
    const val OREALITY_CUSTOM = 6

    private val dolbyProfiles = mapOf(
        0 to Icons.Rounded.AutoAwesome,
        1 to Icons.Rounded.Movie,
        2 to Icons.Rounded.MusicNote,
        3 to Icons.Rounded.SportsEsports,
        4 to Icons.Rounded.Work,
        5 to Icons.Rounded.Weekend,
        6 to Icons.Rounded.Nightlight,
        8 to Icons.Rounded.RecordVoiceOver,
    )

    fun dolbyProfile(profile: Int): ImageVector = dolbyProfiles[profile] ?: Icons.Rounded.Tune

    fun orealityMode(mode: Int): ImageVector =
        when (mode) {
            OREALITY_IMMERSIVE -> Icons.Rounded.SurroundSound
            OREALITY_FIDELITY -> Icons.Rounded.GraphicEq
            OREALITY_CUSTOM -> Icons.Rounded.Tune
            else -> Icons.Rounded.AutoAwesome
        }

    /** [vector] drawn white into a bitmap, for a process that cannot draw Compose vectors. */
    fun toIcon(vector: ImageVector, sizePx: Int = 96): Icon {
        val bitmap = Bitmap.createBitmap(sizePx, sizePx, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.scale(sizePx / vector.viewportWidth, sizePx / vector.viewportHeight)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        fun draw(group: VectorGroup) {
            for (node in group) {
                when (node) {
                    is VectorPath -> {
                        val path = node.pathData.toPath().also {
                            it.fillType =
                                if (node.pathFillType == PathFillType.EvenOdd) PathFillType.EvenOdd
                                else PathFillType.NonZero
                        }
                        canvas.drawPath(path.asAndroidPath(), paint)
                    }
                    is VectorGroup -> draw(node)
                }
            }
        }
        draw(vector.root)
        return Icon.createWithBitmap(bitmap)
    }
}
