package com.voicetyping.debug

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.WindowManager
import java.io.File

/**
 * DEBUG BUILDS ONLY (src/debug). Draws every window this app has open (the settings
 * screen, its pop-ups, the mic button and Read aloud overlays) into one PNG, the way they
 * sit on screen, with pop-up dimming. For emulators whose screen capture is black.
 *
 *   adb shell settings put global hidden_api_policy 1
 *   adb shell am broadcast -a com.voicetyping.debug.SNAP --es name home -p com.voicetyping
 *   adb shell run-as com.voicetyping cat files/snap/home.png > home.png
 *
 * Optional: --ei scroll <px> scrolls the settings screen first.
 */
class SnapshotInit : ContentProvider() {

    override fun onCreate(): Boolean {
        val ctx = context ?: return false
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context, intent: Intent) {
                val name = intent.getStringExtra("name") ?: "snap"
                val scroll = intent.getIntExtra("scroll", -1)
                val main = Handler(Looper.getMainLooper())
                if (scroll >= 0) {
                    roots().forEach { findScroll(it)?.scrollTo(0, scroll) }
                    main.postDelayed({ capture(c, name) }, 400)
                } else {
                    capture(c, name)
                }
            }
        }
        // Only senders holding DUMP (adb shell has it; other apps can't) may trigger it.
        ctx.registerReceiver(receiver, IntentFilter(ACTION), android.Manifest.permission.DUMP, null, Context.RECEIVER_EXPORTED)
        return true
    }

    private fun findScroll(v: View): android.widget.ScrollView? {
        if (v is android.widget.ScrollView) return v
        if (v is android.view.ViewGroup) for (i in 0 until v.childCount) findScroll(v.getChildAt(i))?.let { return it }
        return null
    }

    @SuppressLint("PrivateApi", "DiscouragedPrivateApi")
    private fun roots(): List<View> {
        val cls = Class.forName("android.view.WindowManagerGlobal")
        val global = cls.getMethod("getInstance").invoke(null)
        val field = cls.getDeclaredField("mViews").apply { isAccessible = true }
        @Suppress("UNCHECKED_CAST")
        return (field.get(global) as List<View>).filter { it.isShown && it.width > 0 }
    }

    private fun capture(c: Context, name: String) {
        val dm = c.resources.displayMetrics
        val out = Bitmap.createBitmap(dm.widthPixels, realHeight(c), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.rgb(40, 44, 52)) // anything not covered by our windows
        val loc = IntArray(2)
        for (root in roots()) {
            val lp = root.layoutParams as? WindowManager.LayoutParams
            if (lp != null && lp.flags and WindowManager.LayoutParams.FLAG_DIM_BEHIND != 0) {
                canvas.drawColor(Color.argb((lp.dimAmount * 255).toInt(), 0, 0, 0))
            }
            root.getLocationOnScreen(loc)
            canvas.save()
            canvas.translate(loc[0].toFloat(), loc[1].toFloat())
            root.draw(canvas)
            canvas.restore()
        }
        // Drawing needs the main thread; compressing and writing the file doesn't.
        val dir = File(c.filesDir, "snap").apply { mkdirs() }
        Thread {
            File(dir, "$name.png").outputStream().use { out.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }.start()
    }

    private fun realHeight(c: Context): Int =
        c.getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds.height()

    override fun query(u: Uri, p: Array<String>?, s: String?, a: Array<String>?, o: String?) = null
    override fun getType(uri: Uri) = null
    override fun insert(uri: Uri, values: ContentValues?) = null
    override fun delete(uri: Uri, s: String?, a: Array<String>?) = 0
    override fun update(uri: Uri, v: ContentValues?, s: String?, a: Array<String>?) = 0

    private companion object {
        const val ACTION = "com.voicetyping.debug.SNAP"
    }
}
