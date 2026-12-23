package com.voicetyping.ime

import android.annotation.SuppressLint
import android.content.Context
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.TextView
import com.voicetyping.R

/**
 * Thin wrapper over res/layout/ime_panel.xml. Knows how to *show* each panel state;
 * knows nothing about recording or networking (that's VoiceTypingIme's job).
 */
class PanelView(context: Context) {

    /** A labelled action for the pill buttons. */
    data class Action(val label: String, val icon: Int? = null, val run: () -> Unit)

    @SuppressLint("InflateParams") // input views have no parent at inflation time
    val root: View = LayoutInflater.from(context).inflate(R.layout.ime_panel, null)

    private val content: View = root.findViewById(R.id.panel_content)
    private val recDot: View = root.findViewById(R.id.rec_dot)
    private val status: TextView = root.findViewById(R.id.status)
    private val timer: TextView = root.findViewById(R.id.timer)
    private val wave: WaveformView = root.findViewById(R.id.wave)
    private val message: View = root.findViewById(R.id.message)
    private val messageTitle: TextView = root.findViewById(R.id.message_title)
    private val messageBody: TextView = root.findViewById(R.id.message_body)
    private val roundRow: View = root.findViewById(R.id.round_row)
    private val pillRow: View = root.findViewById(R.id.pill_row)
    private val cancel: ImageButton = root.findViewById(R.id.cancel)
    private val done: ImageButton = root.findViewById(R.id.done)
    private val doneLabel: TextView = root.findViewById(R.id.done_label)
    private val spinner: View = root.findViewById(R.id.spinner)
    private val secondary: Button = root.findViewById(R.id.secondary)
    private val primary: Button = root.findViewById(R.id.primary)

    private val res = context.resources

    init {
        wave.barColor = context.getColor(R.color.accent)
        applyWindowInsets()
    }

    fun onCancel(action: () -> Unit) = cancel.setOnClickListener { action() }
    fun onDone(action: () -> Unit) = done.setOnClickListener { action() }

    /**
     * Sets the panel's height (excluding the navigation-bar padding added from insets)
     * so it occupies exactly the space HeliBoard's keyboard did.
     */
    fun setContentHeight(px: Int) {
        content.layoutParams = content.layoutParams.apply { height = px }
    }

    fun showListening(elapsedMs: Long, nearLimit: Boolean) {
        shownSecond = elapsedMs / 1000
        shownNearLimit = nearLimit
        recDot.visibility = View.VISIBLE
        status.text = res.getString(if (nearLimit) R.string.status_near_limit else R.string.status_listening)
        timer.text = formatDuration(elapsedMs)
        wave.visibility = View.VISIBLE
        message.visibility = View.GONE
        roundRow.visibility = View.VISIBLE
        pillRow.visibility = View.GONE
        done.isEnabled = true
        done.setImageResource(R.drawable.ic_check)
        doneLabel.text = res.getString(R.string.done)
        done.contentDescription = res.getString(R.string.done)
        spinner.visibility = View.GONE
    }

    /**
     * Called ~50×/s while recording: only touches the text views when the shown second
     * (or the near-limit warning) actually changes, to keep the UI thread idle.
     */
    fun updateListening(elapsedMs: Long, nearLimit: Boolean) {
        val second = elapsedMs / 1000
        if (second == shownSecond && nearLimit == shownNearLimit) return
        shownSecond = second
        shownNearLimit = nearLimit
        timer.text = formatDuration(elapsedMs)
        status.text = res.getString(if (nearLimit) R.string.status_near_limit else R.string.status_listening)
    }

    private var shownSecond = -1L
    private var shownNearLimit = false

    fun pushLevel(level: Float) = wave.push(level)

    fun resetWave() = wave.reset()

    fun showWorking(recordedMs: Long) {
        recDot.visibility = View.GONE
        status.text = res.getString(R.string.status_recorded, formatDuration(recordedMs))
        timer.text = ""
        wave.visibility = View.GONE
        message.visibility = View.VISIBLE
        messageTitle.text = res.getString(R.string.working_title)
        messageBody.text = res.getString(R.string.working_body)
        roundRow.visibility = View.VISIBLE
        pillRow.visibility = View.GONE
        done.isEnabled = false
        done.setImageDrawable(null)
        done.contentDescription = res.getString(R.string.working_title)
        doneLabel.text = " "
        spinner.visibility = View.VISIBLE
    }

    /** Errors, setup prompts and unsent recordings: a short message and two choices. */
    fun showMessage(statusText: String, title: String, body: String, secondaryAction: Action, primaryAction: Action) {
        recDot.visibility = View.GONE
        status.text = statusText
        timer.text = ""
        wave.visibility = View.GONE
        message.visibility = View.VISIBLE
        messageTitle.text = title
        messageBody.text = body
        roundRow.visibility = View.GONE
        pillRow.visibility = View.VISIBLE
        bind(secondary, secondaryAction)
        bind(primary, primaryAction)
    }

    private fun bind(button: Button, action: Action) {
        button.text = action.label
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(action.icon ?: 0, 0, 0, 0)
        button.setOnClickListener { action.run() }
    }

    /**
     * Keeps every button above the navigation bar.
     *
     * Since Android 15 the keyboard window is drawn edge-to-edge, so the panel has to
     * pad itself. We take the largest bottom inset among the navigation bar and the
     * "tappable" system area (which covers Samsung's 3-button bar, including its
     * keyboard-switch and hide-keyboard buttons). Recomputed from the XML base value on
     * every pass so repeated inset events never grow the padding.
     */
    private fun applyWindowInsets() {
        val base = root.paddingBottom
        root.setOnApplyWindowInsetsListener { view, insets ->
            val nav = insets.getInsets(android.view.WindowInsets.Type.navigationBars())
            val tappable = insets.getInsets(android.view.WindowInsets.Type.tappableElement())
            val bottom = maxOf(nav.bottom, tappable.bottom)
            // Logged so the padding can be checked on a real device with `adb logcat -s VoiceTypingPanel`.
            Log.d(TAG, "insets nav=${nav.bottom} tappable=${tappable.bottom} applied=$bottom")
            view.setPadding(view.paddingLeft, view.paddingTop, view.paddingRight, base + bottom)
            insets
        }
    }

    companion object {
        private const val TAG = "VoiceTypingPanel"

        fun formatDuration(ms: Long): String = com.voicetyping.dictation.Prompts.formatDuration(ms)
    }
}
