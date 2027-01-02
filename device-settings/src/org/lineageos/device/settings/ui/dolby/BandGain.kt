/*
 * Copyright (C) 2024-2025 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui.dolby

data class BandGain(
    val frequency: Int,
    val gain: Int = 0
)
