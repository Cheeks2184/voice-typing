package com.voicetyping.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.io.File

/**
 * Records the microphone to a WAV file on a background thread.
 *
 * Every ~20 ms it reports loudness (for the waveform) and elapsed time back on the
 * main thread, and it ends the recording by itself when the person stops talking
 * (if automatic finish is on) or when the length limit is reached.
 *
 * Lifecycle: create → [start] → exactly one of [finish] (keep the audio) or [cancel]
 * (throw it away). A Recorder is single-use.
 */
class Recorder(
    private val context: Context,
    private val output: File,
    finishAfterSilenceMs: Long?,
    private val listener: Listener,
) {
    interface Listener {
        fun onProgress(level: Float, elapsedMs: Long)
        /** The recorder stopped itself (pause detected or length limit); the file is complete. */
        fun onAutoFinished(file: File, reason: AutoFinishReason)
        fun onFailed(problem: RecorderProblem)
    }

    enum class AutoFinishReason { PAUSE, LENGTH_LIMIT }
    enum class RecorderProblem { NO_PERMISSION, MIC_BUSY }

    private val main = Handler(Looper.getMainLooper())
    private val meter = SpeechActivityMeter(SAMPLE_RATE, finishAfterSilenceMs)

    @Volatile private var running = false
    @Volatile private var discard = false
    private var thread: Thread? = null
    private var record: AudioRecord? = null

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Returns false (and reports why through the listener) if the mic can't be opened. */
    @SuppressLint("MissingPermission") // checked explicitly via hasPermission()
    fun start(): Boolean {
        check(thread == null) { "Recorder is single-use" }
        if (!hasPermission()) {
            listener.onFailed(RecorderProblem.NO_PERMISSION)
            return false
        }
        val minBuffer = AudioRecord.getMinBufferSize(SAMPLE_RATE, CHANNEL, ENCODING)
        val audio = try {
            // VOICE_RECOGNITION is the input Android tunes for speech-to-text: no automatic
            // gain swings or heavy noise suppression that smear consonants.
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                SAMPLE_RATE, CHANNEL, ENCODING,
                maxOf(minBuffer, FRAME_SAMPLES * 2 * 4),
            )
        } catch (e: Exception) {
            Log.w(TAG, "AudioRecord construction failed", e)
            null
        }
        if (audio == null || audio.state != AudioRecord.STATE_INITIALIZED) {
            audio?.release()
            listener.onFailed(RecorderProblem.MIC_BUSY)
            return false
        }
        try {
            audio.startRecording()
        } catch (e: IllegalStateException) {
            audio.release()
            listener.onFailed(RecorderProblem.MIC_BUSY)
            return false
        }
        if (audio.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
            // Another app (a call, a voice assistant) holds the microphone.
            audio.release()
            listener.onFailed(RecorderProblem.MIC_BUSY)
            return false
        }

        record = audio
        running = true
        thread = Thread({ loop(audio) }, "voice-typing-recorder").apply { start() }
        return true
    }

    /** Stops and keeps the audio. Blocks briefly while the last buffer is flushed. */
    fun finish(): File? {
        if (thread == null) return null
        running = false
        thread?.join(JOIN_TIMEOUT_MS)
        return if (output.exists() && output.length() > WavFile.HEADER_BYTES) output else null
    }

    /** Stops and deletes the audio. */
    fun cancel() {
        discard = true
        running = false
        thread?.join(JOIN_TIMEOUT_MS)
        output.delete()
    }

    private fun loop(audio: AudioRecord) {
        val buffer = ShortArray(FRAME_SAMPLES)
        var autoReason: AutoFinishReason? = null
        // Loudest sample seen. All zeros means Android silently withheld the microphone
        // (it does that instead of failing when an app isn't allowed to listen right now).
        var peak = 0
        try {
            WavFile(output, SAMPLE_RATE).use { wav ->
                while (running) {
                    val n = audio.read(buffer, 0, buffer.size)
                    if (n <= 0) continue
                    wav.write(buffer, n)
                    for (i in 0 until n) peak = maxOf(peak, kotlin.math.abs(buffer[i].toInt()))
                    val reading = meter.process(buffer, n)
                    val elapsed = wav.durationMs
                    main.post { if (!discard) listener.onProgress(reading.level, elapsed) }

                    if (reading.shouldFinish) autoReason = AutoFinishReason.PAUSE
                    if (elapsed >= MAX_DURATION_MS) autoReason = AutoFinishReason.LENGTH_LIMIT
                    if (autoReason != null) running = false
                }
            }
        } catch (e: Exception) {
            Log.e(TAG, "Recording loop failed", e)
        } finally {
            try { audio.stop() } catch (_: IllegalStateException) {}
            audio.release()
            record = null
        }
        Log.i(TAG, "Recording ended: ${output.length() / 2 / (SAMPLE_RATE / 1000)} ms, peak sample $peak")
        val reason = autoReason
        if (reason != null && !discard) {
            main.post { listener.onAutoFinished(output, reason) }
        }
    }

    companion object {
        private const val TAG = "VoiceTypingRecorder"

        /** 16 kHz mono is what speech models are trained on; more only makes uploads slower. */
        const val SAMPLE_RATE = 16_000
        private const val CHANNEL = AudioFormat.CHANNEL_IN_MONO
        private const val ENCODING = AudioFormat.ENCODING_PCM_16BIT
        /** 20 ms frames: smooth waveform without waking the UI thread too often. */
        private const val FRAME_SAMPLES = SAMPLE_RATE / 50

        /**
         * Hard length limit. The speech service gives up on requests that take longer than
         * about a minute to process, so very long single recordings risk failing outright.
         */
        const val MAX_DURATION_MS = 5 * 60 * 1000L
        /** When the panel starts warning that the limit is near. */
        const val LIMIT_WARNING_MS = MAX_DURATION_MS - 30_000L

        private const val JOIN_TIMEOUT_MS = 1_500L
    }
}
