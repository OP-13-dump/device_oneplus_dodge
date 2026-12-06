/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.charging

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import org.lineageos.device.settings.ui.BypassChargingScreen
import org.lineageos.device.settings.ui.ChargingScreen
import org.lineageos.device.settings.ui.theme.ExpressiveTheme

class ChargingSettingsActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            ExpressiveTheme {
                var showBypass by rememberSaveable { mutableStateOf(false) }
                BackHandler(enabled = showBypass) { showBypass = false }
                if (showBypass) {
                    BypassChargingScreen { showBypass = false }
                } else {
                    ChargingScreen(::finish) { showBypass = true }
                }
            }
        }
    }
}
