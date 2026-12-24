package com.voicetyping.dictation

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.VibratorManager
import android.util.Log
import com.voicetyping.audio.Recorder
import com.voicetyping.audio.WavFile
import com.voicetyping.net.OpenRouterClient
import com.voicetyping.net.OpenRouterClient.Problem
import com.voicetyping.net.OpenRouterClient.TranscriptionResult
import com.voicetyping.settings.Prefs
import com.voicetyping.settings.SecretStore
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

/**
 * Everything about a dictation except how it looks: recording, sending, retrying,
 * holding results, inserting. Shared by both surfaces:
 *  - the HeliBoard panel (ime/VoiceTypingIme), and
 *  - the floating mic button (bubble/VoiceBubbleService).
 *
 * Each surface supplies a [Ui] that draws [State] and a [Target] that knows how to put
 * text into the field it was opened for.
 *
 * Reliability rules (same for both surfaces):
 *  - A recording is never lost on failure: the WAV stays on disk until the text is
 *    inserted or the person taps Discard; "Try again" re-sends the same file.
 *  - Text is only inserted into the field the recording was made for. If the person
 *    moved elsewhere, the text is held ([State.Unsent]) and offered next time.
 *
 * Main-thread only (all public calls and all callbacks).
 */
class DictationController(
    private val context: Context,
    /** Distinguishes the two surfaces' recording files so they can never clash. */
    name: String,
    private val ui: Ui,
) {
    /** Where finished text goes. Implemented per surface. */
    interface Target {
        /** True while the person is still in the field this dictation was started for. */
        fun isCurrent(): Boolean
        /**
         * Inserts at the cursor and reports what actually happened. Implementations must
         * never claim [Insertion.INSERTED] on faith: some apps (Discord, messaging apps)
         * stop answering on their text connection after a while, and anything sent down a
         * dead connection is silently dropped. See [Insertion].
         */
        fun insert(text: String): Insertion
    }

    /** The outcome of [Target.insert]. */
    enum class Insertion {
        /** The text is in the field (read back, or accepted by a channel that reports success). */
        INSERTED,
        /** Sent, but the app gave no way to check it arrived: the person is asked to look. */
        UNCONFIRMED,
        /** The app ignored or rejected it: offered as "Copy text". */
        REFUSED,
    }

    /** Why finished text is being held instead of inserted. */
    enum class UnsentReason {
        /** The person moved to another field or app before the text came back. */
        FIELD_CHANGED,
        /** The app ignored or rejected the text. */
        REFUSED,
        /** The text was sent but the app couldn't confirm it arrived. */
        UNCONFIRMED,
    }

    interface Ui {
        fun render(state: State)
        /** ~50×/s while listening. */
        fun onLevel(level: Float, elapsedMs: Long)
    }

    sealed interface State {
        data object Idle : State
        data object Listening : State
        data class Working(val recordedMs: Long) : State
        /** Audio kept after a failure, or after leaving mid-recording ([interrupted]). */
        data class Held(val recordedMs: Long, val problem: Problem?, val interrupted: Boolean) : State
        /** Finished text that wasn't (or may not have been) inserted; see [UnsentReason]. */
        data class Unsent(val text: String, val reason: UnsentReason) : State
        data object Inserted : State
        data class Setup(val needsKey: Boolean) : State
        data object MicBusy : State
        data object NothingHeard : State
    }

    private val prefs = Prefs(context)
    private val secrets = SecretStore(context)
    private val client = OpenRouterClient()
    private val network: ExecutorService = Executors.newSingleThreadExecutor { Thread(it, "voice-typing-$name") }
    private val main = Handler(Looper.getMainLooper())
    private val audioFile = File(context.cacheDir, "recording-$name.wav")

    private var recorder: Recorder? = null
    private var target: Target? = null
    /** Bumped on cancel so a late transcription result is ignored. */
    private var generation = 0

    var state: State = State.Idle
        private set(value) {
            field = value
            ui.render(value)
        }

    /** Leftover audio from a crash or a kill is offered rather than silently deleted. */
    fun restoreLeftover() {
        if (state == State.Idle && audioFile.exists() && audioFile.length() > WavFile.HEADER_BYTES) {
            state = State.Held(durationOf(audioFile), problem = null, interrupted = true)
        }
    }

    /** Is there something from an earlier dictation waiting for a decision? */
    val hasPending: Boolean get() = state is State.Held || state is State.Unsent

    // ------------------------------------------------------------------ recording

    fun start(target: Target) {
        if (state == State.Listening || state is State.Working) return
        this.target = target
        if (!secrets.hasApiKey()) {
            state = State.Setup(needsKey = true)
            return
        }
        audioFile.delete()
        val rec = Recorder(context, audioFile, prefs.effectiveAutoFinishMs, recorderListener)
        if (!rec.hasPermission()) {
            state = State.Setup(needsKey = false)
            return
        }
        recorder = rec
        state = State.Listening
        if (rec.start() && prefs.vibrateOnStart) vibrate()
        // start() failures arrive through recorderListener.onFailed.
    }

    private val recorderListener = object : Recorder.Listener {
        override fun onProgress(level: Float, elapsedMs: Long) {
            if (state == State.Listening) ui.onLevel(level, elapsedMs)
        }

        override fun onAutoFinished(file: File, reason: Recorder.AutoFinishReason) {
            if (state == State.Listening) finish()
        }

        override fun onFailed(problem: Recorder.RecorderProblem) {
            recorder = null
            state = when (problem) {
                Recorder.RecorderProblem.NO_PERMISSION -> State.Setup(needsKey = false)
                Recorder.RecorderProblem.MIC_BUSY -> State.MicBusy
            }
        }
    }

    /** Done tapped (or a pause detected): stop recording and send it. */
    fun finish() {
        val rec = recorder ?: return
        recorder = null
        val file = rec.finish()
        if (file == null) {
            state = State.NothingHeard
            return
        }
        transcribe(file, durationOf(file))
    }

    /**
     * The person left mid-recording (back gesture, app switch): stop the mic right away
     * and keep what was said, to offer next time.
     */
    fun interrupt() {
        val rec = recorder ?: return
        recorder = null
        val file = rec.finish()
        state = if (file != null) State.Held(durationOf(file), problem = null, interrupted = true) else State.Idle
    }

    // ------------------------------------------------------------------ sending

    /** Re-sends held audio, inserting into [target] (the field the person is in now). */
    fun retry(target: Target) {
        if (state !is State.Held || !audioFile.exists()) return
        this.target = target
        transcribe(audioFile, durationOf(audioFile))
    }

    private fun transcribe(file: File, recordedMs: Long) {
        val apiKey = secrets.getApiKey()
        if (apiKey == null) {
            state = State.Held(recordedMs, Problem.KEY_REJECTED, interrupted = false)
            return
        }
        val gen = ++generation
        state = State.Working(recordedMs)
        val model = prefs.model
        val language = prefs.language
        val vocabulary = prefs.vocabulary
        // Spelled-out numbers ("twenty two") become digits before the text is inserted;
        // models differ in how they write numbers, so this is done here for all of them.
        val writeDigits = prefs.numbersAsDigits && SpokenNumbers.appliesTo(language)
        network.execute {
            var result = client.transcribe(apiKey, model, file, language, vocabulary)
            if (writeDigits && result is TranscriptionResult.Success) {
                result = TranscriptionResult.Success(SpokenNumbers.toDigits(result.text, vocabulary))
            }
            val done = result
            main.post { onTranscribed(done, gen, recordedMs) }
        }
    }

    private fun onTranscribed(result: TranscriptionResult, gen: Int, recordedMs: Long) {
        if (gen != generation || state !is State.Working) return // cancelled meanwhile
        when (result) {
            is TranscriptionResult.Failure -> {
                Log.w(TAG, "Transcription failed: ${result.problem} ${result.detail}")
                state = State.Held(recordedMs, result.problem, interrupted = false)
            }
            is TranscriptionResult.Success -> {
                audioFile.delete()
                if (result.text.isBlank()) {
                    state = State.NothingHeard
                } else {
                    deliver(result.text)
                }
            }
        }
    }

    private fun deliver(text: String) {
        val t = target
        state = if (t == null || !t.isCurrent()) {
            State.Unsent(text, UnsentReason.FIELD_CHANGED)
        } else {
            when (t.insert(text)) {
                Insertion.INSERTED -> State.Inserted
                Insertion.UNCONFIRMED -> State.Unsent(text, UnsentReason.UNCONFIRMED)
                Insertion.REFUSED -> State.Unsent(text, UnsentReason.REFUSED)
            }
        }
    }

    /** Inserts held text into the field the person is in now. */
    fun insertUnsent(target: Target) {
        val s = state as? State.Unsent ?: return
        this.target = target
        deliver(s.text)
    }

    // ------------------------------------------------------------------ ending

    /** Cancel / Discard: drop whatever is in progress or held, including the audio. */
    fun discard() {
        recorder?.cancel()
        recorder = null
        generation++
        audioFile.delete()
        target = null
        state = State.Idle
    }

    /** Acknowledges a transient state (Inserted, NothingHeard, Setup, MicBusy) without losing held work. */
    fun dismiss() {
        if (state == State.Listening || state is State.Working || hasPending) return
        state = State.Idle
    }

    fun release() {
        recorder?.cancel()
        recorder = null
        network.shutdownNow()
    }

    // ------------------------------------------------------------------ helpers

    private fun durationOf(file: File): Long =
        ((file.length() - WavFile.HEADER_BYTES).coerceAtLeast(0) / 2) * 1000 / Recorder.SAMPLE_RATE

    private fun vibrate() {
        val vibrator = context.getSystemService(VibratorManager::class.java)?.defaultVibrator ?: return
        vibrator.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_CLICK))
    }

    private companion object {
        const val TAG = "VoiceTyping"
    }
}
