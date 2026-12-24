package com.voicetyping.update

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.util.Log
import android.widget.Toast
import com.voicetyping.R

/**
 * Hears back from Android's installer after [AppUpdater.install].
 *
 *  - Confirmation needed: shows Android's own "Update this app?" screen.
 *  - Success: nothing to do; Android restarts the app on the new version.
 *  - Cancelled: the person said no; stay quiet.
 *  - Anything else: a short, plain message.
 *
 * Not exported: only the installer session's PendingIntent (created by this app) reaches it.
 */
class UpdateResultReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(Intent.EXTRA_INTENT, Intent::class.java)
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(Intent.EXTRA_INTENT)
                } ?: return
                context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> Unit
            else -> {
                Log.w("VoiceTypingUpdate", "Install failed: $status ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
                val message = if (status == PackageInstaller.STATUS_FAILURE_STORAGE) R.string.update_failed_storage else R.string.update_failed
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            }
        }
    }
}
