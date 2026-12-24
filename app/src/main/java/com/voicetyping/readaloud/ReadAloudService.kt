package com.voicetyping.readaloud

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import com.voicetyping.bubble.VoiceBubbleService
import com.voicetyping.settings.Prefs

/**
 * "Voice typing Read aloud" in Android's accessibility list: Read aloud's own
 * accessibility service, separate from the mic button's (VoiceBubbleService).
 *
 * Why separate: Read aloud is started from Android's accessibility shortcut (the
 * on-screen accessibility button, gesture or volume keys). Android only passes a shortcut
 * press to a service that declares flagRequestAccessibilityButton in its XML. It ignores
 * the flag when set at runtime on Android 11+. A service without it gets its whole
 * accessibility access switched off and on by the shortcut instead; that's what 1.2.0 did
 * to the mic button. Declaring the flag also changes Android's settings page for the
 * service: there is no separate switch, and turning the shortcut on is what turns the
 * service on. That suits Read aloud, which is useless without the shortcut, but it would
 * be wrong for the mic button, so each gets its own service.
 *
 * Settings page entry: one shortcut switch. Turning it on grants access and assigns the
 * shortcut in one go. See res/xml/read_aloud_service.xml for what it can see.
 */
class ReadAloudService : AccessibilityService() {

    private lateinit var prefs: Prefs
    private var controller: ReadAloudController? = null

    private val buttonCallback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            this@ReadAloudService.controller?.onTrigger()
        }
    }

    /** Switched off in the app: stop anything being read straight away. */
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.READ_ALOUD_ENABLED && !prefs.readAloudEnabled) controller?.stopAll()
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = Prefs(this)
        controller = ReadAloudController(
            this,
            anchorTop = ::anchorTop,
            // The mic button steps aside while the picker, bar or a card is up.
            onBusyChanged = { VoiceBubbleService.instance?.onReadAloudChanged() },
        )
        accessibilityButtonController.registerAccessibilityButtonCallback(buttonCallback)
        prefs.listen(prefsListener)
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only window changes are subscribed to: the keyboard opening, closing or resizing,
        // or the screen rotating. Keep the bar above the keyboard.
        controller?.reposition()
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        controller?.reposition()
    }

    /** Called by the quick settings tile: close the panel, then let the person pick. */
    fun startFromTile() {
        performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        controller?.onTrigger(delayMs = SHADE_CLOSE_MS)
    }

    /** Picking, reading, or showing a message: the mic button keeps out of the way. */
    val isBusy: Boolean get() = controller?.isBusy == true

    /** Top edge for the bar: the keyboard's top, or just above the navigation bar. */
    private fun anchorTop(): Int {
        val ime = try {
            windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        } catch (_: Exception) {
            null
        }
        return ime?.let { Rect().also(it::getBoundsInScreen).top }
            ?: (resources.displayMetrics.heightPixels - (56 * resources.displayMetrics.density).toInt())
    }

    override fun onUnbind(intent: Intent?): Boolean {
        shutDown()
        return super.onUnbind(intent)
    }

    override fun onDestroy() {
        shutDown()
        super.onDestroy()
    }

    private fun shutDown() {
        if (instance === this) instance = null
        if (::prefs.isInitialized) prefs.unlisten(prefsListener)
        try {
            accessibilityButtonController.unregisterAccessibilityButtonCallback(buttonCallback)
        } catch (_: Exception) {
            // Already gone with the connection.
        }
        controller?.release()
        controller = null
        VoiceBubbleService.instance?.onReadAloudChanged()
    }

    companion object {
        /** Time for the notification shade to slide away before the picker appears. */
        private const val SHADE_CLOSE_MS = 350L

        /** The running service, for the tile and the mic button; null when it's off. */
        @Volatile
        var instance: ReadAloudService? = null
            private set
    }
}
