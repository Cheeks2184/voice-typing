package com.voicetyping.ime

import android.content.Intent
import android.content.res.Configuration
import android.util.Log
import android.inputmethodservice.InputMethodService
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import com.voicetyping.dictation.Clipboard
import com.voicetyping.dictation.DictationController
import com.voicetyping.dictation.DictationController.State
import com.voicetyping.dictation.Prompts
import com.voicetyping.dictation.Prompts.Choice
import com.voicetyping.settings.Prefs
import com.voicetyping.settings.SettingsActivity
import com.voicetyping.util.TextSpacing

/**
 * The voice "keyboard" HeliBoard hands over to when you tap its mic key.
 *
 * Flow: panel opens → recording starts immediately → Done (or a pause, if automatic
 * finish is on) → text is inserted → we switch straight back to HeliBoard.
 *
 * All recording/sending logic lives in [DictationController]; this class only connects
 * it to the keyboard lifecycle and the panel view.
 */
class VoiceTypingIme : InputMethodService() {

    /** Identifies a text field well enough to know whether we're still in it. */
    private data class FieldKey(val packageName: String?, val fieldId: Int, val inputType: Int)

    private lateinit var prefs: Prefs
    private lateinit var controller: DictationController
    private var panel: PanelView? = null
    private var currentField: FieldKey? = null
    private var inputViewShown = false

    /** Inserts into the field the panel is open on, as long as it's still that field. */
    private inner class FieldTarget(private val key: FieldKey?) : DictationController.Target {
        override fun isCurrent() = inputViewShown && currentField == key

        /**
         * Commits at the cursor, then reads back to make sure the app is still listening.
         * commitText() returning true only means the call was sent: an app that has quietly
         * dropped its connection discards the text and also stops answering reads. When
         * neither the read before nor the read after gets an answer, we can't vouch for the
         * text, so the person is asked to check (with a Copy option) instead of it silently
         * vanishing.
         *
         * A readback that differs from what we sent is NOT treated as a failure here: this
         * is the real keyboard connection, and apps legitimately reformat text (emoji,
         * auto-capitalisation, length limits).
         */
        override fun insert(text: String): DictationController.Insertion {
            val ic = currentInputConnection ?: return DictationController.Insertion.REFUSED
            val before = ic.getTextBeforeCursor(1, 0)
            val toCommit = TextSpacing.compose(before, text, prefs.trailingSpace)
            if (toCommit.isEmpty()) return DictationController.Insertion.INSERTED
            if (!ic.commitText(toCommit, 1)) {
                Log.w(TAG, "Field connection rejected the text")
                return DictationController.Insertion.REFUSED
            }
            val after = ic.getTextBeforeCursor(toCommit.length + 1, 0)
            return if (before == null && after == null) {
                Log.w(TAG, "Field isn't answering; can't confirm the text arrived")
                DictationController.Insertion.UNCONFIRMED
            } else {
                DictationController.Insertion.INSERTED
            }
        }
    }

    private val ui = object : DictationController.Ui {
        override fun render(state: State) = renderState(state)
        override fun onLevel(level: Float, elapsedMs: Long) {
            panel?.pushLevel(level)
            panel?.updateListening(elapsedMs, nearLimit = elapsedMs >= com.voicetyping.audio.Recorder.LIMIT_WARNING_MS)
        }
    }

    override fun onCreate() {
        super.onCreate()
        prefs = Prefs(this)
        controller = DictationController(this, "keyboard", ui)
        controller.restoreLeftover()
    }

    override fun onCreateInputView(): View {
        val view = PanelView(this).also { panel = it }
        view.onCancel { controller.discard(); backToKeyboard() }
        view.onDone { controller.finish() }
        view.setContentHeight(panelHeightPx())
        return view.root
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        panel?.setContentHeight(panelHeightPx())
    }

    /** Never take over the whole screen in landscape: dictation needs to show the text field. */
    override fun onEvaluateFullscreenMode(): Boolean = false

    override fun onStartInput(attribute: EditorInfo?, restarting: Boolean) {
        super.onStartInput(attribute, restarting)
        currentField = attribute?.let { FieldKey(it.packageName, it.fieldId, it.inputType) }
    }

    override fun onStartInputView(info: EditorInfo?, restarting: Boolean) {
        super.onStartInputView(info, restarting)
        inputViewShown = true
        panel?.setContentHeight(panelHeightPx())
        when (controller.state) {
            // Same session continuing (e.g. the field restarted), or something waiting for a decision.
            State.Listening, is State.Working, is State.Held, is State.Unsent -> renderState(controller.state)
            else -> {
                panel?.resetWave()
                controller.start(FieldTarget(currentField))
            }
        }
    }

    override fun onFinishInputView(finishingInput: Boolean) {
        super.onFinishInputView(finishingInput)
        inputViewShown = false
        if (controller.state == State.Listening) controller.interrupt() else controller.dismiss()
    }

    override fun onDestroy() {
        controller.release()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ rendering

    private fun renderState(state: State) {
        val p = panel ?: return
        when (state) {
            State.Idle -> Unit
            State.Listening -> p.showListening(0, nearLimit = false)
            is State.Working -> p.showWorking(state.recordedMs)
            State.Inserted -> if (prefs.returnToKeyboard) backToKeyboard() else showPrompt(p, state)
            else -> showPrompt(p, state)
        }
    }

    private fun showPrompt(p: PanelView, state: State) {
        val prompt = Prompts.forState(this, state, keyboardSurface = true) ?: return
        p.showMessage(prompt.status, prompt.title, prompt.body, action(prompt.secondary), action(prompt.primary))
    }

    private fun action(choice: Choice) = PanelView.Action(getString(choice.label), choice.icon) {
        val field = FieldTarget(currentField)
        when (choice) {
            Choice.DISCARD -> { controller.discard(); backToKeyboard() }
            Choice.RETRY -> controller.retry(field)
            Choice.INSERT -> if (controller.state is State.Unsent) controller.insertUnsent(field) else controller.retry(field)
            Choice.COPY -> {
                (controller.state as? State.Unsent)?.let { Clipboard.copyPrivately(this, it.text) }
                controller.discard(); backToKeyboard()
            }
            Choice.DONE -> { controller.discard(); backToKeyboard() }
            Choice.OPEN_SETTINGS -> openSettings(requestMic = false)
            Choice.ALLOW_MIC -> openSettings(requestMic = true)
            Choice.CLOSE -> { controller.dismiss(); backToKeyboard() }
            Choice.KEYBOARD -> { controller.dismiss(); backToKeyboard() }
            Choice.RECORD_AGAIN, Choice.RESTART -> { controller.dismiss(); panel?.resetWave(); controller.start(field) }
        }
    }

    // ------------------------------------------------------------------ leaving

    /**
     * Hands the field back to the keyboard we came from. If Android can't tell which one
     * that was (we were opened some other way), show the keyboard picker instead of
     * leaving the person stranded on a panel with no keys.
     */
    private fun backToKeyboard() {
        if (!switchToPreviousInputMethod()) {
            getSystemService(InputMethodManager::class.java)?.showInputMethodPicker()
        }
    }

    private fun openSettings(requestMic: Boolean) {
        startActivity(
            Intent(this, SettingsActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(SettingsActivity.EXTRA_REQUEST_MIC, requestMic)
        )
        // Our panel can't type into the settings screen, so hand the keyboard back first.
        backToKeyboard()
    }

    /**
     * Matches HeliBoard's default keyboard height: on the S23 its keys + suggestion strip
     * measure 783 px of a 2340 px tall screen (≈33.5%). Landscape is capped so the text
     * being dictated into stays visible.
     */
    private fun panelHeightPx(): Int {
        val bounds = getSystemService(WindowManager::class.java).maximumWindowMetrics.bounds
        val portrait = bounds.height() >= bounds.width()
        val minPx = (220 * resources.displayMetrics.density).toInt()
        return if (portrait) {
            maxOf(minPx, (bounds.height() * HEIGHT_FRACTION).toInt())
        } else {
            maxOf(minPx, (bounds.height() * 0.5f).toInt())
        }
    }

    private companion object {
        const val TAG = "VoiceTypingIme"
        const val HEIGHT_FRACTION = 783f / 2340f
    }
}
