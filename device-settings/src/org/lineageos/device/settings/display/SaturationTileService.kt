/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.display

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import org.lineageos.device.settings.R
import java.util.concurrent.Executors

/**
 * Tap toggles between the default saturation and the last custom level;
 * long-press opens the Display page via TileHandlerActivity.
 */
class SaturationTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        EXECUTOR.execute { refreshTile() }
    }

    override fun onClick() {
        super.onClick()
        EXECUTOR.execute {
            if (!SaturationController.toggle(this)) {
                mainExecutor.execute {
                    Toast.makeText(this, R.string.parts_write_failed, Toast.LENGTH_SHORT).show()
                }
            }
            refreshTile()
        }
    }

    private fun refreshTile() {
        val level = SaturationController.getSaved(this)
        val supported = SaturationController.isSupported()
        mainExecutor.execute {
            val tile = qsTile ?: return@execute
            tile.subtitle = getString(R.string.parts_percent, level)
            tile.state = when {
                !supported -> Tile.STATE_UNAVAILABLE
                level == SaturationController.DEFAULT -> Tile.STATE_INACTIVE
                else -> Tile.STATE_ACTIVE
            }
            tile.updateTile()
        }
    }

    companion object {
        private val EXECUTOR = Executors.newSingleThreadExecutor()
    }
}
