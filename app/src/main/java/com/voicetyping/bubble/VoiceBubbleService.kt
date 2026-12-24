package com.voicetyping.bubble

import android.accessibilityservice.AccessibilityButtonController
import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.AccessibilityServiceInfo
import android.accessibilityservice.InputMethod
import android.content.SharedPreferences
import android.content.ClipData
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.os.Build
import android.provider.Settings
import android.text.InputType
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.EditorInfo
import com.voicetyping.R
import com.voicetyping.dictation.Clipboard
import com.voicetyping.dictation.DictationController
import com.voicetyping.dictation.DictationController.State
import com.voicetyping.dictation.Prompts
import com.voicetyping.dictation.Prompts.Choice
import com.voicetyping.readaloud.ReadAloudController
import com.voicetyping.settings.Prefs
import com.voicetyping.settings.SettingsActivity
import com.voicetyping.util.TextSpacing

/**
 * Voice typing's accessibility service. It hosts two independent features, each with its
 * own switch in settings:
 *  - the floating mic button: dictation next to any keyboard (Samsung's included), and
 *  - Read aloud ([ReadAloudController]): tap a message, hear it in a natural voice.
 * (The class keeps its original name: renaming it would switch the service off for
 * everyone who already allowed it.)
 *
 * What the accessibility access is used for, and nothing else:
 *  1. Knowing which text box is focused, through Android's accessibility input-method
 *     channel (FLAG_INPUT_METHOD_EDITOR, Android 13+). That's also how text is typed in:
 *     exactly the way a keyboard commits text, at the cursor.
 *  2. Knowing where the keyboard is on screen (the window list), so the button can sit
 *     just above it and hide when it closes.
 *  3. Read aloud only: reading the one message the person taps, after they press the
 *     accessibility button or the quick settings tile.
 * Nothing else on screen is read, and nothing about other apps is stored or sent.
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

    private var readAloud: ReadAloudController? = null

    /** The accessibility button (or gesture) for Read aloud. */
    private val buttonCallback = object : AccessibilityButtonController.AccessibilityButtonCallback() {
        override fun onClicked(controller: AccessibilityButtonController) {
            readAloud?.onTrigger()
        }

        override fun onAvailabilityChanged(controller: AccessibilityButtonController, available: Boolean) {
            prefs.a11yButtonReady = available
        }
    }
    private var buttonRegistered = false

    /** Applies switches flipped in the settings screen while the service is running. */
    private val prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == Prefs.READ_ALOUD_ENABLED) syncReadAloud()
    }

    // ------------------------------------------------------------------ setup

    override fun onServiceConnected() {
        super.onServiceConnected()
        prefs = Prefs(this)
        overlay = BubbleOverlay(this, overlayCallbacks)
        controller = DictationController(this, "bubble", ui)
        controller.restoreLeftover()
        instance = this
        prefs.listen(prefsListener)
        syncReadAloud()
        refreshKeyboard()
        update()
    }

    /**
     * Read aloud on: ask Android for the accessibility button and listen to it. Off: give
     * the button back and stop anything being read.
     */
    private fun syncReadAloud() {
        val on = prefs.readAloudEnabled
        serviceInfo?.let { info ->
            val has = info.flags and AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON != 0
            if (on != has) {
                info.flags = if (on) {
                    info.flags or AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON
                } else {
                    info.flags and AccessibilityServiceInfo.FLAG_REQUEST_ACCESSIBILITY_BUTTON.inv()
                }
                serviceInfo = info
            }
        }
        if (on) {
            if (readAloud == null) readAloud = ReadAloudController(this, anchorTop = { anchorTop }, onBusyChanged = { update() })
            if (!buttonRegistered) {
                accessibilityButtonController.registerAccessibilityButtonCallback(buttonCallback)
                buttonRegistered = true
            }
            prefs.a11yButtonReady = accessibilityButtonController.isAccessibilityButtonAvailable
        } else {
            if (buttonRegistered) {
                accessibilityButtonController.unregisterAccessibilityButtonCallback(buttonCallback)
                buttonRegistered = false
            }
            readAloud?.release()
            readAloud = null
        }
    }

    /** Called by the quick settings tile. Returns false if Read aloud is switched off. */
    fun startReadAloudFromTile(): Boolean {
        val r = readAloud ?: return false
        performGlobalAction(GLOBAL_ACTION_DISMISS_NOTIFICATION_SHADE)
        r.onTrigger(delayMs = SHADE_CLOSE_MS)
        return true
    }

    override fun onCreateInputMethod(): InputMethod = FieldWatcher()

    /** Android's accessibility input channel: tells us about focused text boxes, lets us type. */
    @android.annotation.TargetApi(Build.VERSION_CODES.TIRAMISU)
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
        if (::overlay.isInitialized) overlay.hide()
        if (::controller.isInitialized) controller.release()
        readAloud?.release()
        readAloud = null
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
        // Read aloud's bar follows the same keyboard edge and screen width as the mic button.
        readAloud?.reposition()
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
                // Read aloud's picker, bar or card is up: step aside instead of overlapping it.
                readAloud?.isBusy == true -> overlay.hide()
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

    @android.annotation.TargetApi(Build.VERSION_CODES.TIRAMISU)
    private inner class FieldTarget(private val key: FieldKey?) : DictationController.Target {
        override fun isCurrent() = key != null && field == key && inputMethod?.currentInputStarted == true

        /**
         * Puts the text in, trying three routes in order and only reporting success when it
         * can actually tell:
         *
         *  1. Type it through Android's input-method channel (commitText at the cursor, the
         *     way a keyboard does), then read the end back to confirm it landed.
         *  2. If the app answered but the text isn't there (it ignores typed text from
         *     anything but a real keyboard), paste through the same channel.
         *  3. If the channel doesn't answer at all, paste straight into the focused text box
         *     with an accessibility action.
         *
         * Route 3 is the important one. Some apps (seen in Discord and messaging apps) stop
         * answering on this channel after a while, typically after sending a message, until
         * the app is closed and reopened. Anything typed down it is silently dropped. Older
         * versions treated "no answer" as "it worked", so dictations vanished without a word.
         * A channel that won't answer the first read is now skipped entirely, and nothing is
         * typed blind, so text is never doubled up or lost.
         */
        override fun insert(text: String): DictationController.Insertion {
            val ic = inputMethod?.currentInputConnection
            val before = ic?.getSurroundingText(1, 0, 0)?.text
            if (ic == null || before == null) {
                Log.w(TAG, "Field isn't answering on the input channel (connected=${ic != null}); pasting directly")
                return pasteIntoFocusedField(text)
            }

            val toCommit = TextSpacing.compose(before, text, prefs.trailingSpace)
            if (toCommit.isEmpty()) return DictationController.Insertion.INSERTED
            val span = toCommit.length + LANDED_CONTEXT
            val untouched = ic.getSurroundingText(span, 0, 0)?.text?.toString()
            ic.commitText(toCommit, 1, null)
            // null = it answered a moment ago but not now: assume it went in rather than risk
            // pasting a second copy.
            if (landed(ic, toCommit, span, untouched) != false) return DictationController.Insertion.INSERTED

            Log.i(TAG, "Typed text didn't land; trying paste")
            val previous = Clipboard.snapshot(this@VoiceBubbleService)
            Clipboard.copyPrivately(this@VoiceBubbleService, toCommit)
            ic.performContextMenuAction(android.R.id.paste)
            if (landed(ic, toCommit, span, untouched) != false) {
                Clipboard.restoreLater(this@VoiceBubbleService, previous, toCommit)
                return DictationController.Insertion.INSERTED
            }
            Log.i(TAG, "Paste through the input channel didn't land either; pasting directly")
            return pasteIntoFocusedField(text, previous)
        }

        /**
         * Whether the text went in: true when the text before the cursor ends with it, or has
         * changed at all since [untouched] was read (an app that reformats input, say emoji
         * shortcodes or smart quotes, still took it). False only when nothing changed, so a
         * fallback never pastes a second copy. Null when the app won't say.
         */
        private fun landed(
            ic: InputMethod.AccessibilityInputConnection,
            inserted: String,
            span: Int,
            untouched: String?,
        ): Boolean? {
            val window = ic.getSurroundingText(span, 0, 0)?.text?.toString() ?: return null
            if (window.endsWith(inserted.trimEnd()) || window.trimEnd().endsWith(inserted.trim())) return true
            return untouched != null && window != untouched
        }

        /**
         * Pastes into the focused text box with ACTION_PASTE, which goes through the app's
         * accessibility support instead of its input connection, so it still works when the
         * connection has gone quiet. Only the cursor position is looked at (for spacing),
         * never the box's text. The app's answer to the action is the confirmation.
         *
         * @param previousClip what was on the clipboard before an earlier paste attempt in
         *                     this same insert, so it's restored rather than our own text.
         */
        private fun pasteIntoFocusedField(
            text: String,
            previousClip: ClipData? = Clipboard.snapshot(this@VoiceBubbleService),
        ): DictationController.Insertion {
            val node = try {
                findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            } catch (e: Exception) {
                null
            }
            // Only paste into an editable box in the app this dictation was made for.
            if (node == null || !node.isEditable || node.packageName?.toString() != key?.packageName) {
                Log.w(TAG, "No matching focused text box to paste into (found=${node != null})")
                return DictationController.Insertion.REFUSED
            }
            val cursor = minOf(node.textSelectionStart, node.textSelectionEnd)
            val cursorAtStart = when {
                node.isShowingHintText -> true // empty box showing its placeholder
                cursor < 0 -> null
                else -> cursor == 0
            }
            val toPaste = TextSpacing.composeAtCursor(cursorAtStart, text, prefs.trailingSpace)
            if (toPaste.isEmpty()) return DictationController.Insertion.INSERTED

            Clipboard.copyPrivately(this@VoiceBubbleService, toPaste)
            val ok = try {
                node.performAction(AccessibilityNodeInfo.ACTION_PASTE)
            } catch (e: Exception) {
                false
            }
            // Some apps (web-based text boxes especially) finish the paste a moment after
            // performAction returns, so the old clipboard goes back shortly afterwards. On
            // failure our text stays there (marked private), ready to paste by hand.
            if (ok) Clipboard.restoreLater(this@VoiceBubbleService, previousClip, toPaste)
            Log.i(TAG, "Direct paste ${if (ok) "worked" else "was refused"}")
            return if (ok) DictationController.Insertion.INSERTED else DictationController.Insertion.REFUSED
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
            Choice.DONE -> controller.discard()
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

    companion object {
        private const val TAG = "VoiceTypingBubble"
        /** Time for the notification shade to slide away before the picker appears. */
        private const val SHADE_CLOSE_MS = 350L
        /** Extra characters read before the cursor when checking that text went in. */
        private const val LANDED_CONTEXT = 32

        /** The running service, for the quick settings tile; null when access is off. */
        @Volatile
        var instance: VoiceBubbleService? = null
            private set
    }
}
