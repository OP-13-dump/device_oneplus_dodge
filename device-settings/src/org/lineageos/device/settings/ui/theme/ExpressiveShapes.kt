/*
 * Copyright (C) 2026 The LineageOS Project
 *           (C) 2026 zylhdrXP
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.lineageos.device.settings.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

internal object ExpressiveShapes {
    val CornerExtraSmall = 4.dp
    val CornerSmall = 8.dp
    val CornerMedium = 12.dp
    val CornerLarge = 16.dp
    val CornerCard = 24.dp
    val CornerExtraLarge = 28.dp

    val ShapeExtraSmall = RoundedCornerShape(CornerExtraSmall)
    val ShapeCard = RoundedCornerShape(CornerCard)
    val ShapeExtraLarge = RoundedCornerShape(CornerExtraLarge)

    val SegmentedSingle = RoundedCornerShape(CornerCard)
    val SegmentedTop = RoundedCornerShape(
        topStart = CornerCard,
        topEnd = CornerCard,
        bottomStart = CornerExtraSmall,
        bottomEnd = CornerExtraSmall,
    )
    val SegmentedMiddle = RoundedCornerShape(CornerExtraSmall)
    val SegmentedBottom = RoundedCornerShape(
        topStart = CornerExtraSmall,
        topEnd = CornerExtraSmall,
        bottomStart = CornerCard,
        bottomEnd = CornerCard,
    )

    fun segmentedItemShape(index: Int, count: Int): Shape = when {
        count <= 1 -> SegmentedSingle
        index == 0 -> SegmentedTop
        index == count - 1 -> SegmentedBottom
        else -> SegmentedMiddle
    }

    val Material3Shapes = Shapes(
        extraSmall = ShapeExtraSmall,
        small = RoundedCornerShape(CornerSmall),
        medium = RoundedCornerShape(CornerMedium),
        large = RoundedCornerShape(CornerLarge),
        extraLarge = ShapeExtraLarge,
    )
}
