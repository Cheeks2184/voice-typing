package com.voicetyping.dictation

import android.content.Context
import com.voicetyping.R
import com.voicetyping.dictation.DictationController.State
import com.voicetyping.dictation.DictationController.UnsentReason
import com.voicetyping.net.OpenRouterClient.Problem

/**
 * The words and the two choices shown for every "message" state, shared by the HeliBoard
 * panel and the floating mic button so both say exactly the same thing.
 *
 * Each surface maps [Choice] to its own behaviour (e.g. CLOSE returns to HeliBoard in the
 * panel, but just collapses the bar for the mic button).
 */
object Prompts {

    enum class Choice(val label: Int, val icon: Int?) {
        DISCARD(R.string.discard, null),
        RETRY(R.string.try_again, R.drawable.ic_retry),
        INSERT(R.string.insert, null),
        COPY(R.string.copy_text, null),
        /** "It's there, I'm done": drops the held text without copying it. */
        DONE(R.string.done, null),
        OPEN_SETTINGS(R.string.open_settings, null),
        ALLOW_MIC(R.string.allow, null),
        CLOSE(R.string.close, null),
        RECORD_AGAIN(R.string.record_again, R.drawable.ic_mic),
        KEYBOARD(R.string.keyboard, R.drawable.ic_keyboard),
        RESTART(R.string.try_again, R.drawable.ic_retry),
    }

    data class Prompt(
        val status: String,
        val title: String,
        val body: String,
        val secondary: Choice,
        val primary: Choice,
    )

    /** Returns null for states that aren't messages (Idle, Listening, Working). */
    fun forState(context: Context, state: State, keyboardSurface: Boolean): Prompt? = with(context) {
        when (state) {
            is State.Held -> {
                val status = getString(R.string.status_recorded, formatDuration(state.recordedMs))
                if (state.interrupted) {
                    Prompt(status, getString(R.string.held_title), getString(R.string.held_body), Choice.DISCARD, Choice.INSERT)
                } else {
                    val problem = state.problem ?: Problem.UNKNOWN
                    val (title, body) = problemText(context, problem)
                    // Key and model problems can't be fixed by retrying: point to settings.
                    // The recording is still kept, so "Try again" works once they're fixed.
                    val primary = if (problem == Problem.KEY_REJECTED || problem == Problem.MODEL_UNAVAILABLE) {
                        Choice.OPEN_SETTINGS
                    } else {
                        Choice.RETRY
                    }
                    Prompt(status, title, body, Choice.DISCARD, primary)
                }
            }
            is State.Unsent -> when (state.reason) {
                UnsentReason.REFUSED -> Prompt(
                    getString(R.string.status_unsent),
                    getString(R.string.refused_title),
                    getString(R.string.refused_body),
                    Choice.DISCARD,
                    Choice.COPY,
                )
                // The app took the text but wouldn't say whether it arrived. Usually it did;
                // if not, the person can still copy it instead of losing it.
                UnsentReason.UNCONFIRMED -> Prompt(
                    "",
                    getString(R.string.unconfirmed_title),
                    getString(R.string.unconfirmed_body),
                    Choice.DONE,
                    Choice.COPY,
                )
                UnsentReason.FIELD_CHANGED -> Prompt(
                    getString(R.string.status_unsent),
                    getString(R.string.unsent_title),
                    quote(state.text),
                    Choice.DISCARD,
                    Choice.INSERT,
                )
            }
            State.Inserted -> Prompt(
                "", getString(R.string.inserted_title), getString(R.string.inserted_body),
                if (keyboardSurface) Choice.KEYBOARD else Choice.CLOSE, Choice.RECORD_AGAIN,
            )
            is State.Setup -> if (state.needsKey) {
                Prompt("", getString(R.string.setup_key_title), getString(R.string.setup_key_body), Choice.CLOSE, Choice.OPEN_SETTINGS)
            } else {
                Prompt("", getString(R.string.setup_mic_title), getString(R.string.setup_mic_body), Choice.CLOSE, Choice.ALLOW_MIC)
            }
            State.MicBusy -> Prompt("", getString(R.string.err_mic_busy_title), getString(R.string.err_mic_busy_body), Choice.CLOSE, Choice.RESTART)
            State.NothingHeard -> Prompt("", getString(R.string.nothing_title), getString(R.string.nothing_body), Choice.CLOSE, Choice.RECORD_AGAIN)
            State.Idle, State.Listening, is State.Working -> null
        }
    }

    private fun problemText(context: Context, problem: Problem): Pair<String, String> = when (problem) {
        Problem.OFFLINE -> R.string.err_offline_title to R.string.err_offline_body
        Problem.TIMED_OUT -> R.string.err_timeout_title to R.string.err_timeout_body
        Problem.KEY_REJECTED -> R.string.err_key_title to R.string.err_key_body
        Problem.OUT_OF_CREDIT -> R.string.err_credit_title to R.string.err_credit_body
        Problem.MODEL_UNAVAILABLE -> R.string.err_model_title to R.string.err_model_body
        Problem.AUDIO_REJECTED -> R.string.err_audio_title to R.string.err_audio_body
        Problem.RATE_LIMITED -> R.string.err_rate_title to R.string.err_rate_body
        Problem.SERVICE_DOWN -> R.string.err_service_title to R.string.err_service_body
        Problem.UNKNOWN -> R.string.err_unknown_title to R.string.err_unknown_body
    }.let { (t, b) -> context.getString(t) to context.getString(b) }

    private fun quote(text: String): String =
        "“" + text.take(120) + (if (text.length > 120) "…" else "") + "”"

    fun formatDuration(ms: Long): String {
        val totalSeconds = Math.round(ms / 1000.0).toInt().coerceAtLeast(0)
        return "%d:%02d".format(totalSeconds / 60, totalSeconds % 60)
    }
}
