/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */
package org.lineageos.device.settings.oreality

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import org.lineageos.device.settings.Constants
import org.lineageos.device.settings.DeviceSettingsActivity
import org.lineageos.device.settings.PartsPage

class OrealityActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(
            Intent(this, DeviceSettingsActivity::class.java)
                .putExtra(Constants.EXTRA_INITIAL_PAGE, PartsPage.AUDIO_EFFECTS.name),
        )
        finish()
    }
}
