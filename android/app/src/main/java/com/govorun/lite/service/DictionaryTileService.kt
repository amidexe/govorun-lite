package com.govorun.lite.service

import android.app.Activity
import android.app.StatusBarManager
import android.content.ComponentName
import android.content.Intent
import android.graphics.drawable.Icon
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.widget.Toast
import com.govorun.lite.R
import com.govorun.lite.ui.DictionaryActivity

class DictionaryTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        val openDictionary = Runnable {
            launchFromTile(Intent(this, DictionaryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP))
        }
        if (isLocked) unlockAndRun(openDictionary) else openDictionary.run()
    }
}

internal fun Activity.requestDictionaryTile() {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
        showTileMessage(R.string.dict_tile_manual_add)
        return
    }
    val statusBar = getSystemService(StatusBarManager::class.java)
    if (statusBar == null) {
        showTileMessage(R.string.dict_tile_manual_add)
        return
    }
    statusBar.requestAddTileService(
        ComponentName(this, DictionaryTileService::class.java),
        getString(R.string.dict_title),
        Icon.createWithResource(this, com.product.ui.R.drawable.ic_dict_tile),
        mainExecutor,
    ) { result ->
        when (result) {
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> showTileMessage(R.string.dict_tile_already_added)
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED,
            StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED,
            StatusBarManager.TILE_ADD_REQUEST_ERROR_REQUEST_IN_PROGRESS -> Unit
            else -> showTileMessage(R.string.dict_tile_manual_add)
        }
    }
}

private fun Activity.showTileMessage(message: Int) {
    if (!isFinishing && !isDestroyed) Toast.makeText(this, message, Toast.LENGTH_LONG).show()
}
