package com.voicetyping.bubble

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.InputMethod
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import com.voicetyping.R
import com.voicetyping.dictation.Clipboard
import com.voicetyping.dictation.DictationController
import com.voicetyping.dictation.DictationController.State
import com.voicetyping.dictation.Prompts
import com.voicetyping.dictation.Prompts.Choice
import com.voicetyping.settings.Prefs
import com.voicetyping.settings.SettingsActivity
import com.voicetyping.util.TextSpacing

/**
 * The floating mic button: dictation next to any keyboard (Samsung's included).
 *
 * What the accessibility access is used for, and nothing else:
 *  1. Knowing which text box is focused, through Android's accessibility input-method
 *     channel (FLAG_INPUT_METHOD_EDITOR, Android 13+). That's also how text is typed in:
 *     exactly the way a keyboard commits text, at the cursor.
 *  2. Knowing where the keyboard is on screen (the window list), so the button can sit
 *     just above it and hide when it closes.
 * It never reads the text on screen, and nothing about other apps is stored or sent.
 *
 * Visibility rules for the round button: the feature is on, a keyboard is showing, the
 * focused box is a normal text box (never a password or PIN box), the app isn't on the
 * "hidden" list, and the keyboard isn't Voice typing's own panel.
 */
class VoiceBubbleService : AccessibilityService() {

    /** Identifies a text field well enough to know whether we're still in it. */
    private data class FieldKey(val packageName: String?, val fieldId: Int, val inputType: Int)

    private lateinit var prefs: Prefs
    private lateinit var controller: DictationController
    private lateinit var overlay: BubbleOverlay

    private var field: FieldKey? = null
    private var fieldAllowsDictation = false
    /**
     * App whose "Hide the mic button here?" card is open (after a long-press), or null.
     * Kept as state, not drawn once, because update() redraws from state on every window
     * change, including the change caused by the card itself replacing the button.
     */
    private var hidePromptFor: String? = null
    /** Top edge of the on-screen keyboard in screen pixels, or null when it's closed. */
    private var keyboardTop: Int? = null

    // ------------------------------------------------------------------ setup

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = Prefs(this)
        overlay = BubbleOverlay(this, overlayCallbacks)
        controller = DictationController(this, "bubble", ui)
        controller.restoreLeftover()
        refreshKeyboard()
        update()
    }

    override fun onCreateInputMethod(): InputMethod = FieldWatcher()

    /** Android's accessibility input channel: tells us about focused text boxes, lets us type. */
    private inner class FieldWatcher : InputMethod(this) {
        override fun onStartInput(attribute: EditorInfo, restarting: Boolean) {
            super.onStartInput(attribute, restarting)
            val key = FieldKey(attribute.packageName, attribute.fieldId, attribute.inputType)
            if (key != field && controller.state == State.Listening) controller.interrupt()
            if (key.packageName != hidePromptFor) hidePromptFor = null
            field = key
            fieldAllowsDictation = isDictationField(attribute)
            update()
        }

        override fun onFinishInput() {
            super.onFinishInput()
            if (controller.state == State.Listening) controller.interrupt()
            hidePromptFor = null
            field = null
            fieldAllowsDictation = false
            update()
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Only window changes are subscribed to (see res/xml/accessibility_service.xml):
        // the keyboard opening, closing or resizing.
        if (!::overlay.isInitialized) return
        refreshKeyboard()
        update()
    }

    override fun onInterrupt() = Unit

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (::overlay.isInitialized) {
            // Rebuilds with the new orientation / light-dark colours on the next update.
            overlay.hide()
            update()
        }
    }

    override fun onUnbind(intent: Intent?): Boolean {
        if (::overlay.isInitialized) overlay.hide()
        if (::controller.isInitialized) controller.release()
        return super.onUnbind(intent)
    }

    // ------------------------------------------------------------------ decisions

    private fun refreshKeyboard() {
        val ime = try {
            windows.firstOrNull { it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        } catch (e: Exception) {
            null
        }
        keyboardTop = ime?.let { Rect().also(it::getBoundsInScreen).top }
    }

    /** A plain text box: not a password/PIN, not a number pad, not a non-text field. */
    private fun isDictationField(info: EditorInfo): Boolean {
        val type = info.inputType
        if (type == InputType.TYPE_NULL) return false
        if (type and InputType.TYPE_MASK_CLASS != InputType.TYPE_CLASS_TEXT) return false
        val variation = type and InputType.TYPE_MASK_VARIATION
        return variation != InputType.TYPE_TEXT_VARIATION_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD &&
            variation != InputType.TYPE_TEXT_VARIATION_WEB_PASSWORD
    }

    /** Voice typing's own HeliBoard panel is the active keyboard: the button would be redundant. */
    private fun ourPanelIsActive(): Boolean = try {
        Settings.Secure.getString(contentResolver, Settings.Secure.DEFAULT_INPUT_METHOD)
            ?.startsWith("$packageName/") == true
    } catch (_: Exception) {
        false
    }

    private val screenWidth get() = resources.displayMetrics.widthPixels
    private val screenHeight get() = resources.displayMetrics.heightPixels

    /** Where to anchor above: the keyboard's top, or the bottom of the screen if it's closed. */
    private val anchorTop get() = keyboardTop ?: (screenHeight - navBarAllowance())

    private fun navBarAllowance() = (56 * resources.displayMetrics.density).toInt()

    /** Re-evaluates what (if anything) should be on screen. Cheap; called on every change. */
    private fun update() {
        if (!::overlay.isInitialized) return
        val pkg = field?.packageName
        val inOurApp = pkg == packageName
        val eligibleField = prefs.bubbleEnabled && field != null && fieldAllowsDictation && !inOurApp &&
            pkg !in prefs.bubbleHiddenApps && !ourPanelIsActive()

        when (val state = controller.state) {
            // Mid-dictation: always visible so it can be finished or cancelled.
            State.Listening -> overlay.showListening(anchorTop, screenWidth)
            is State.Working -> overlay.showWorking(anchorTop, screenWidth)
            // Done: straight back to the button.
            State.Inserted -> controller.dismiss()
            State.Idle -> when {
                !eligibleField || keyboardTop == null -> { hidePromptFor = null; overlay.hide() }
                hidePromptFor == pkg -> showHidePrompt(pkg!!)
                else -> overlay.showButton(anchorTop, prefs.bubbleSide, liftPx(), screenWidth)
            }
            // Held work (a kept recording, unsent text) waits until the person is in a text box
            // where the button is allowed. One-off notices (setup, mic busy, nothing heard)
            // show in any box outside this app, right where they were triggered.
            else -> if (eligibleField || (field != null && !inOurApp && !controller.hasPending)) {
                showPrompt(state)
            } else {
                overlay.hide()
            }
        }
    }

    private fun showHidePrompt(pkg: String) {
        overlay.showCard(
            anchorTop, screenWidth,
            getString(R.string.bubble_hide_title, appLabel(pkg)),
            getString(R.string.bubble_hide_body),
            BubbleOverlay.CardAction(getString(R.string.cancel), null) {
                hidePromptFor = null
                update()
            },
            BubbleOverlay.CardAction(getString(R.string.hide), null) {
                hidePromptFor = null
                prefs.bubbleHiddenApps = prefs.bubbleHiddenApps + pkg
                update()
            },
        )
    }

    private fun liftPx(): Int = prefs.bubbleLiftPx ?: (BubbleOverlay.DEFAULT_LIFT_DP * resources.displayMetrics.density).toInt()

    // ------------------------------------------------------------------ dictation

    private inner class FieldTarget(private val key: FieldKey?) : DictationController.Target {
        override fun isCurrent() = key != null && field == key && inputMethod?.currentInputStarted == true

        /**
         * Types the text the way a keyboard does (commitText at the cursor). Then checks it
         * actually landed; a few apps ignore typed text from anything but a real keyboard,
         * and for those we fall back to pasting.
         */
        override fun insert(text: String): Boolean {
            val ic = inputMethod?.currentInputConnection ?: return false
            val before = ic.getSurroundingText(1, 0, 0)?.text
            val toCommit = TextSpacing.compose(before, text, prefs.trailingSpace)
            ic.commitText(toCommit, 1, null)
            if (landed(toCommit)) return true

            Log.i(TAG, "Typed text didn't land; trying paste")
            val previous = Clipboard.snapshot(this@VoiceBubbleService)
            Clipboard.copyPrivately(this@VoiceBubbleService, toCommit)
            ic.performContextMenuAction(android.R.id.paste)
            val ok = landed(toCommit)
            if (ok) Clipboard.restore(this@VoiceBubbleService, previous)
            return ok
        }

        /** True when the text just before the cursor ends with what we inserted. */
        private fun landed(inserted: String): Boolean {
            val ic = inputMethod?.currentInputConnection ?: return false
            val window = ic.getSurroundingText(inserted.length + 1, 0, 0) ?: return true // can't tell: assume yes
            return window.text.toString().endsWith(inserted.trimEnd()) ||
                window.text.toString().trimEnd().endsWith(inserted.trim())
        }
    }

    private val ui = object : DictationController.Ui {
        override fun render(state: State) = update()
        override fun onLevel(level: Float, elapsedMs: Long) = overlay.updateListening(level, elapsedMs)
    }

    private fun showPrompt(state: State) {
        val prompt = Prompts.forState(this, state, keyboardSurface = false) ?: return
        overlay.showCard(
            anchorTop, screenWidth, prompt.title, prompt.body,
            cardAction(prompt.secondary), cardAction(prompt.primary),
        )
    }

    private fun cardAction(choice: Choice) = BubbleOverlay.CardAction(getString(choice.label), choice.icon) {
        val target = FieldTarget(field)
        when (choice) {
            Choice.DISCARD -> controller.discard()
            Choice.RETRY -> controller.retry(target)
            Choice.INSERT -> if (controller.state is State.Unsent) controller.insertUnsent(target) else controller.retry(target)
            Choice.COPY -> {
                (controller.state as? State.Unsent)?.let { Clipboard.copyPrivately(this, it.text) }
                controller.discard()
            }
            Choice.OPEN_SETTINGS -> { if (!controller.hasPending) controller.dismiss(); openSettings(false) }
            Choice.ALLOW_MIC -> { controller.dismiss(); openSettings(true) }
            Choice.CLOSE, Choice.KEYBOARD -> controller.dismiss()
            Choice.RECORD_AGAIN, Choice.RESTART -> { controller.dismiss(); controller.start(target) }
        }
    }

    private val overlayCallbacks = object : BubbleOverlay.Callbacks {
        override fun onButtonTap() {
            hidePromptFor = null
            controller.start(FieldTarget(field))
        }

        override fun onButtonLongPress() {
            hidePromptFor = field?.packageName ?: return
            update()
        }

        override fun onButtonMoved(side: BubbleOverlay.Side, liftPx: Int) {
            prefs.bubbleSide = side
            // Stored as the gap between the button's bottom and the keyboard's top.
            prefs.bubbleLiftPx = (anchorTop - liftPx).coerceIn(0, anchorTop / 2)
            update()
        }

        override fun onCancel() = controller.discard()
        override fun onDone() = controller.finish()
    }

    private fun openSettings(requestMic: Boolean) {
        startActivity(
            Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(SettingsActivity.EXTRA_REQUEST_MIC, requestMic)
        )
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        getString(R.string.this_app)
    }

    private companion object {
        const val TAG = "VoiceTypingBubble"
    }
}
