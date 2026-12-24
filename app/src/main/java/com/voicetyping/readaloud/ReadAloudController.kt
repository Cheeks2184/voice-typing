package com.voicetyping.readaloud

import android.accessibilityservice.AccessibilityService
import android.content.Intent
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import com.voicetyping.R
import com.voicetyping.net.OpenRouterClient.Problem
import com.voicetyping.settings.Prefs
import com.voicetyping.settings.SecretStore
import com.voicetyping.settings.SettingsActivity

/**
 * Read aloud, start to finish: the person presses the accessibility button (or the quick
 * settings tile) → "Tap a message to hear it" → they tap → the message under their finger
 * is found ([MessageFinder]) and outlined → it's read in their chosen voice
 * ([ReadAloudPlayer]) with a small player bar ([ReadAloudOverlay]).
 *
 * Owned by [ReadAloudService], which supplies screen access and where the bar should
 * sit. Reading screen content happens only here, only for the one message the
 * person tapped, and only after they asked for it; the text goes to the voice service and
 * nowhere else.
 */
class ReadAloudController(
    private val service: AccessibilityService,
    /** Top edge to sit above: the keyboard's top, or just above the navigation bar. */
    private val anchorTop: () -> Int,
    /** [isBusy] changed: the service hides its mic button while Read aloud is on screen. */
    private val onBusyChanged: () -> Unit = {},
) : ReadAloudOverlay.Callbacks, ReadAloudPlayer.Listener {

    private val main = Handler(Looper.getMainLooper())
    private val overlay = ReadAloudOverlay(service, this)
    private val player = ReadAloudPlayer(service, this)
    private val secrets = SecretStore(service)
    private val prefs = Prefs(service)

    private var picking = false
    /** The last message read, for "Try again" after a problem. */
    private var lastText: String? = null

    private val pickTimeout = Runnable { onPickCancelled() }

    private val screenWidth get() = service.resources.displayMetrics.widthPixels

    /** Picking, reading, or showing a message: anything of ours is on screen. */
    val isBusy: Boolean get() = overlay.isShowing

    // ------------------------------------------------------------------ triggers

    /**
     * The accessibility button or tile was pressed. While picking, a second press cancels.
     * While reading, it stops and lets the person pick another message.
     */
    fun onTrigger(delayMs: Long = 0) {
        if (picking) {
            onPickCancelled()
            return
        }
        player.stop()
        overlay.hidePanel()
        overlay.hideHighlight()
        if (!prefs.readAloudEnabled) {
            showTurnedOff()
            return
        }
        if (!secrets.hasApiKey()) {
            showNoKey()
            return
        }
        // From the quick settings tile, wait for the shade to finish closing first.
        main.postDelayed({ startPicking() }, delayMs)
    }

    /** Feature switched off, or the service is going away. */
    fun stopAll() {
        // Also drops a pick or tile start still waiting to run, so nothing appears after shutdown.
        main.removeCallbacksAndMessages(null)
        picking = false
        player.stop()
        overlay.hideAll()
    }

    /** The keyboard opened or closed, or the screen rotated: move the bar or card to match. */
    fun reposition() = overlay.reposition(anchorTop(), screenWidth)

    fun release() {
        stopAll()
        player.release()
    }

    private fun startPicking() {
        picking = true
        overlay.showPicker(statusBarHeight())
        main.removeCallbacks(pickTimeout)
        main.postDelayed(pickTimeout, PICK_TIMEOUT_MS)
    }

    // ------------------------------------------------------------------ overlay callbacks

    override fun onPick(x: Int, y: Int) {
        main.removeCallbacks(pickTimeout)
        picking = false
        overlay.hidePicker()
        // Let the picker window leave the window list before reading what's underneath.
        main.postDelayed({ readAt(x, y) }, 60)
    }

    override fun onShownChanged() = onBusyChanged()

    override fun onPickCancelled() {
        main.removeCallbacks(pickTimeout)
        picking = false
        overlay.hidePicker()
    }

    override fun onStop() {
        player.stop()
        overlay.hidePanel()
        overlay.hideHighlight()
    }

    override fun onPauseResume() {
        if (player.isActive && !isPaused) player.pause() else player.resume()
    }

    // ------------------------------------------------------------------ player callbacks

    private var isPaused = false

    override fun onPhase(phase: ReadAloudPlayer.Phase) {
        isPaused = phase == ReadAloudPlayer.Phase.PAUSED
        when (phase) {
            ReadAloudPlayer.Phase.PREPARING -> overlay.showPreparing(anchorTop(), screenWidth)
            ReadAloudPlayer.Phase.PLAYING -> overlay.showPlaying(anchorTop(), screenWidth)
            ReadAloudPlayer.Phase.PAUSED -> overlay.showPaused(anchorTop(), screenWidth)
        }
    }

    override fun onFinished() {
        isPaused = false
        overlay.hidePanel()
    }

    override fun onFailed(problem: Problem) {
        isPaused = false
        showProblem(problem, canRetry = true)
    }

    // ------------------------------------------------------------------ reading

    private fun readAt(x: Int, y: Int) {
        val found = try {
            findMessage(x, y)
        } catch (e: Exception) {
            Log.w(TAG, "Couldn't look at the screen", e)
            null
        }
        if (found == null) {
            showNothingThere()
            return
        }
        Log.i(TAG, "Found a message of ${found.text.length} chars")
        // Its shape (classes and lengths, no text) for diagnosing apps whose messages come
        // out wrong: adb logcat -s VoiceTypingReadAloud
        Log.d(TAG, "Message layout:\n${found.outline}")
        overlay.flashHighlight(found.bounds.left, found.bounds.top, found.bounds.right, found.bounds.bottom)
        lastText = found.text
        player.play(found.text)
    }

    /** Looks through the app windows under the point, topmost first. */
    private fun findMessage(x: Int, y: Int): MessageFinder.Found? {
        // Only window changes are subscribed to, so cached node details can be stale:
        // start from a fresh view of the screen.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) service.clearCache()
        val candidates = service.windows
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY && it.type != AccessibilityWindowInfo.TYPE_INPUT_METHOD }
            .filter { w -> Rect().also(w::getBoundsInScreen).contains(x, y) }
            .sortedByDescending { it.layer }
        for (window in candidates) {
            val root = window.root ?: continue
            MessageFinder.find(NodeAdapter(root), x, y)?.let { return it }
        }
        return null
    }

    /** Presents an AccessibilityNodeInfo to [MessageFinder]. Children are fetched only when visited. */
    private class NodeAdapter(private val node: AccessibilityNodeInfo) : MessageFinder.Node {
        override val bounds: MessageFinder.Box by lazy {
            val r = Rect().also(node::getBoundsInScreen)
            MessageFinder.Box(r.left, r.top, r.right, r.bottom)
        }
        override val text: CharSequence? get() = if (node.isShowingHintText) null else node.text
        override val contentDescription: CharSequence? get() = node.contentDescription
        override val className: CharSequence? get() = node.className
        override val isEditable: Boolean get() = node.isEditable || node.isPassword
        override val isVisible: Boolean get() = node.isVisibleToUser
        override val isList: Boolean get() = node.isScrollable || node.collectionInfo != null
        override val children: List<MessageFinder.Node> by lazy {
            (0 until node.childCount).mapNotNull { node.getChild(it)?.let(::NodeAdapter) }
        }
    }

    // ------------------------------------------------------------------ messages

    private fun showNothingThere() {
        overlay.showCard(
            anchorTop(), screenWidth,
            service.getString(R.string.read_nothing_title),
            service.getString(R.string.read_nothing_body),
            ReadAloudOverlay.CardAction(service.getString(R.string.close)) { overlay.hidePanel() },
            ReadAloudOverlay.CardAction(service.getString(R.string.try_again)) { overlay.hidePanel(); startPicking() },
        )
    }

    /**
     * Problems in plain words. Ones fixed in settings (key, voice) offer Open settings;
     * passing ones (connection, busy service) offer Try again with the same message.
     */
    private fun showProblem(problem: Problem, canRetry: Boolean) {
        val (title, body) = when (problem) {
            Problem.KEY_REJECTED -> R.string.read_err_key_title to R.string.read_err_key_body
            Problem.MODEL_UNAVAILABLE -> R.string.read_err_voice_title to R.string.read_err_voice_body
            Problem.AUDIO_REJECTED -> R.string.read_err_text_title to R.string.read_err_text_body
            Problem.OUT_OF_CREDIT -> R.string.err_credit_title to R.string.err_credit_body
            Problem.OFFLINE -> R.string.err_offline_title to R.string.err_offline_body
            Problem.TIMED_OUT -> R.string.read_err_timeout_title to R.string.err_service_body
            Problem.RATE_LIMITED -> R.string.err_rate_title to R.string.err_rate_body
            Problem.SERVICE_DOWN -> R.string.read_err_service_title to R.string.err_service_body
            Problem.UNKNOWN -> R.string.err_unknown_title to R.string.err_unknown_body
        }
        val fixInSettings = problem == Problem.KEY_REJECTED || problem == Problem.MODEL_UNAVAILABLE ||
            problem == Problem.AUDIO_REJECTED || problem == Problem.OUT_OF_CREDIT
        val primary = if (fixInSettings || !canRetry || lastText == null) {
            ReadAloudOverlay.CardAction(service.getString(R.string.open_settings)) { overlay.hidePanel(); openSettings() }
        } else {
            ReadAloudOverlay.CardAction(service.getString(R.string.try_again)) {
                overlay.hidePanel()
                lastText?.let { player.play(it) }
            }
        }
        overlay.showCard(
            anchorTop(), screenWidth, service.getString(title), service.getString(body),
            ReadAloudOverlay.CardAction(service.getString(R.string.close)) { overlay.hidePanel() },
            primary,
        )
    }

    /**
     * The shortcut is set up but Read aloud is switched off in the app (or was never
     * switched on there): offer to switch it on right here and carry on.
     */
    private fun showTurnedOff() {
        overlay.showCard(
            anchorTop(), screenWidth,
            service.getString(R.string.read_off_title),
            service.getString(R.string.read_off_body),
            ReadAloudOverlay.CardAction(service.getString(R.string.close)) { overlay.hidePanel() },
            ReadAloudOverlay.CardAction(service.getString(R.string.turn_on)) {
                overlay.hidePanel()
                prefs.readAloudEnabled = true
                onTrigger()
            },
        )
    }

    /** No key saved yet: not a failure, just the one thing left to set up. */
    private fun showNoKey() {
        overlay.showCard(
            anchorTop(), screenWidth,
            service.getString(R.string.read_err_nokey_title),
            service.getString(R.string.read_err_nokey_body),
            ReadAloudOverlay.CardAction(service.getString(R.string.close)) { overlay.hidePanel() },
            ReadAloudOverlay.CardAction(service.getString(R.string.open_settings)) { overlay.hidePanel(); openSettings() },
        )
    }

    private fun openSettings() {
        service.startActivity(
            Intent(service, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
        )
    }

    private fun statusBarHeight(): Int = try {
        service.getSystemService(WindowManager::class.java).currentWindowMetrics
            .windowInsets.getInsets(WindowInsets.Type.statusBars()).top
    } catch (_: Exception) {
        (24 * service.resources.displayMetrics.density).toInt()
    }

    private companion object {
        const val TAG = "VoiceTypingReadAloud"
        /** The picker gives up by itself if nothing is tapped, so the screen is never left dimmed. */
        const val PICK_TIMEOUT_MS = 20_000L
    }
}
