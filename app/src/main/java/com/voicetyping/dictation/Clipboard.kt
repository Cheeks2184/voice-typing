package com.voicetyping.dictation

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.PersistableBundle

/**
 * Clipboard use is a last resort: it's only touched when an app refuses typed text or
 * stops answering on its text connection (the mic button then pastes instead), or when
 * the person explicitly taps "Copy text".
 *
 * Clips are marked sensitive (Android 13+ convention), which tells the system and
 * well-behaved keyboards not to show the text in clipboard previews.
 */
object Clipboard {

    fun copyPrivately(context: Context, text: String) {
        val cm = context.getSystemService(ClipboardManager::class.java) ?: return
        val clip = ClipData.newPlainText("Dictation", text).apply {
            description.extras = PersistableBundle().apply {
                putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true)
            }
        }
        cm.setPrimaryClip(clip)
    }

    /**
     * Snapshot of whatever is on the clipboard now, so a paste fallback can put it back.
     * Returns null when Android doesn't let us read it (background apps usually can't),
     * in which case the dictation simply stays on the clipboard, still marked sensitive.
     */
    fun snapshot(context: Context): ClipData? = try {
        context.getSystemService(ClipboardManager::class.java)?.primaryClip
    } catch (_: SecurityException) {
        null
    }

    fun restore(context: Context, previous: ClipData?) {
        if (previous == null) return
        context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(previous)
    }

    /**
     * [restore], but after the receiving app has surely finished pasting (some finish a
     * moment after the paste call returns). Skipped if the clipboard no longer holds [ours],
     * so something the person copied in the meantime is never overwritten.
     */
    fun restoreLater(context: Context, previous: ClipData?, ours: String) {
        if (previous == null) return
        Handler(Looper.getMainLooper()).postDelayed({
            val now = try {
                context.getSystemService(ClipboardManager::class.java)?.primaryClip
            } catch (_: SecurityException) {
                null
            }
            val stillOurs = now == null || (now.itemCount > 0 && now.getItemAt(0).text?.toString() == ours)
            if (stillOurs) restore(context, previous)
        }, RESTORE_DELAY_MS)
    }

    private const val RESTORE_DELAY_MS = 600L
}
