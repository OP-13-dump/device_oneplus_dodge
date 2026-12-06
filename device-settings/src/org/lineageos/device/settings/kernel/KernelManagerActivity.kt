/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.kernel

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import org.lineageos.device.settings.ui.CoreControlScreen
import org.lineageos.device.settings.ui.CpuKernelScreen
import org.lineageos.device.settings.ui.theme.ExpressiveTheme

class KernelManagerActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ExpressiveTheme {
                var showCores by rememberSaveable { mutableStateOf(false) }
                BackHandler(enabled = showCores) { showCores = false }
                if (showCores) {
                    CoreControlScreen { showCores = false }
                } else {
                    CpuKernelScreen(::finish) { showCores = true }
                }
            }
        }
    }
}
