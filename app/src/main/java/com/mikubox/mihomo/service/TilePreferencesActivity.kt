package com.mikubox.mihomo.service

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import androidx.core.content.IntentCompat
import com.miku.ray.ui.preference.activity.SettingsActivity

/**
 * Exported relay for [android.service.quicksettings.TileService.ACTION_QS_TILE_PREFERENCES]
 * so long-pressing the Quick Settings tile opens settings while
 * [com.miku.ray.ui.main.MainActivity] stays non-exported.
 */
class TilePreferencesActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (intent?.hasExtra(Intent.EXTRA_COMPONENT_NAME) == true) {
            val target = IntentCompat.getParcelableExtra(
                intent,
                Intent.EXTRA_COMPONENT_NAME,
                ComponentName::class.java,
            )
            if (target != ComponentName(this, MikuTileService::class.java)) {
                finish()
                return
            }
        }
        startActivity(
            Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        finish()
    }
}
