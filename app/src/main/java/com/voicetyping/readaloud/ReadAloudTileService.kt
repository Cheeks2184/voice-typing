package com.voicetyping.readaloud

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.os.Build
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import android.annotation.TargetApi
import com.voicetyping.bubble.VoiceBubbleService
import com.voicetyping.settings.Prefs
import com.voicetyping.settings.SettingsActivity

/**
 * "Read aloud" in the quick settings panel: another way to start Read aloud for people
 * who'd rather not have the accessibility button on screen. Tapping it closes the panel,
 * then asks for a message to read.
 *
 * If Read aloud can't run yet (switched off, or accessibility access not allowed) the tile
 * opens Voice typing's settings instead, where the setup checklist says what's missing.
 */
@TargetApi(Build.VERSION_CODES.TIRAMISU) // enabled only on 13+, like the service it starts
class ReadAloudTileService : TileService() {

    override fun onTileAdded() {
        Prefs(this).tileAdded = true
    }

    override fun onTileRemoved() {
        Prefs(this).tileAdded = false
    }

    override fun onStartListening() {
        // Seeing the tile at all means it's in the panel (covers tiles added before this
        // version existed, which never got onTileAdded).
        Prefs(this).tileAdded = true
        qsTile?.apply {
            state = Tile.STATE_INACTIVE
            updateTile()
        }
    }

    override fun onClick() {
        if (VoiceBubbleService.instance?.startReadAloudFromTile() == true) return
        val intent = Intent(this, SettingsActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            startActivityAndCollapse(
                PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            )
        } else {
            openSettingsBefore14(intent)
        }
    }

    /** Android 13 only has the Intent form (the PendingIntent form arrived in 14). */
    @SuppressLint("StartActivityAndCollapseDeprecated")
    @Suppress("DEPRECATION")
    private fun openSettingsBefore14(intent: Intent) = startActivityAndCollapse(intent)
}
