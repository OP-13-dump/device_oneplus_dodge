/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.otg

import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import org.lineageos.device.settings.R
import java.util.concurrent.Executors

class OtgTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        EXECUTOR.execute { refreshTile() }
    }

    override fun onClick() {
        super.onClick()
        EXECUTOR.execute {
            val current = OtgController.getState() ?: run {
                refreshTile()
                return@execute
            }
            if (!OtgController.setEnabled(this, !current)) {
                mainExecutor.execute {
                    Toast.makeText(this, R.string.parts_write_failed, Toast.LENGTH_SHORT).show()
                }
            }
            refreshTile()
        }
    }

    private fun refreshTile() {
        val state = OtgController.getState()
        mainExecutor.execute {
            val tile = qsTile ?: return@execute
            tile.state = when (state) {
                true -> Tile.STATE_ACTIVE
                false -> Tile.STATE_INACTIVE
                null -> Tile.STATE_UNAVAILABLE
            }
            tile.updateTile()
        }
    }

    companion object {
        private val EXECUTOR = Executors.newSingleThreadExecutor()
    }
}
