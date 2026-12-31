/*
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 */

package com.grinch.rivorecorder.service

import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import com.grinch.rivorecorder.R
import com.grinch.rivorecorder.calls.RecorderSettings
import com.grinch.rivorecorder.daemon.DaemonClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Android Quick Settings tile to toggle automatic call recording straight from the shade.
 */
class AutoRecordTileService : TileService() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    override fun onStartListening() {
        super.onStartListening()
        refreshTile()
    }

    override fun onClick() {
        super.onClick()
        val next = !RecorderSettings.isAutoRecordEnabled(this)
        RecorderSettings.setAutoRecordEnabled(this, next)
        DaemonClient.setAutoRecordEnabled(this, next)
        refreshTile()
        scope.launch {
            runCatching { DaemonClient.syncMode(this@AutoRecordTileService) }
        }
    }

    private fun refreshTile() {
        val tile = qsTile ?: return
        val enabled = RecorderSettings.isAutoRecordEnabled(this)
        tile.label = getString(R.string.tile_auto_record_label)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            tile.subtitle = getString(
                if (enabled) R.string.tile_auto_record_on else R.string.tile_auto_record_off
            )
        }
        tile.state = if (enabled) Tile.STATE_ACTIVE else Tile.STATE_INACTIVE
        tile.updateTile()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }
}
