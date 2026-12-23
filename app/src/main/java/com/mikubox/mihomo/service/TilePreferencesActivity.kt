package com.mikubox.mihomo.service

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.miku.ray.ui.preference.activity.SettingsActivity

/**
 * Exported relay for [android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES]
 * so long-pressing the Quick Settings tile opens settings while
 * [com.miku.ray.ui.main.MainActivity] stays non-exported.
 */
class TilePreferencesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        startActivity(Intent(this, SettingsActivity::class.java))
        finish()
    }
}
