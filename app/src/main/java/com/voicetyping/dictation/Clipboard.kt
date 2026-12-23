package com.voicetyping.dictation

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.os.PersistableBundle

/**
 * Clipboard use is a last resort: it's only touched when an app refuses typed text,
 * or when the person explicitly taps "Copy text".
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
}
