package com.voicetyping.audio

import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Turns raw microphone frames into two things the panel needs:
 *  - a 0..1 loudness value for the live waveform, and
 *  - "the person has stopped talking" detection for the optional automatic finish.
 *
 * Method: each frame's RMS loudness (in dB relative to full scale) is compared with a
 * slowly adapting estimate of the room's background noise. A frame counts as speech when
 * it is clearly louder than that background. Auto-finish only arms after real speech has
 * been heard, so opening the panel and staying quiet never cuts you off.
 *
 * Pure Kotlin (no Android types) so it is unit-tested with synthetic audio.
 */
class SpeechActivityMeter(
    private val sampleRate: Int,
    /** How long a pause ends the recording; null disables automatic finishing. */
    private val finishAfterSilenceMs: Long?,
) {
    /** Background noise estimate in dBFS. Starts optimistic and settles within a few frames. */
    private var noiseFloorDb = -60.0
    private var floorInitialised = false

    /** Length of the current run of speech frames (short gaps between words allowed). */
    private var speechRunMs = 0L
    /** Non-speech time since the last speech frame. */
    private var silenceSinceSpeechMs = 0L

    /** True once enough speech was heard for a pause to mean "I'm done". */
    var heardSpeech = false
        private set

    data class Reading(val level: Float, val isSpeech: Boolean, val shouldFinish: Boolean)

    fun process(samples: ShortArray, count: Int): Reading {
        if (count <= 0) return Reading(0f, false, false)
        val frameMs = count * 1000L / sampleRate
        val db = dbfs(samples, count)

        if (!floorInitialised) {
            noiseFloorDb = db
            floorInitialised = true
        }

        // Classify against the floor as it was BEFORE this frame, so a frame can never
        // raise the bar it is judged by.
        val isSpeech = db > max(noiseFloorDb + SPEECH_MARGIN_DB, ABSOLUTE_SPEECH_DB)

        // Track background noise: drop immediately on quieter frames; rise reasonably fast
        // on non-speech frames (a noisier room is learned within a couple of seconds), but
        // only very slowly during speech, so talking for minutes never lifts the floor up
        // to the voice itself. The slow path still lets a permanently louder room re-learn.
        when {
            db < noiseFloorDb -> noiseFloorDb = db
            isSpeech -> noiseFloorDb += (db - noiseFloorDb) * FLOOR_RISE_DURING_SPEECH
            else -> noiseFloorDb += (db - noiseFloorDb) * FLOOR_RISE_PER_FRAME
        }

        if (isSpeech) {
            speechRunMs += frameMs
            silenceSinceSpeechMs = 0
            if (speechRunMs >= MIN_SPEECH_MS) heardSpeech = true
        } else {
            silenceSinceSpeechMs += frameMs
            // Before real speech has been heard, scattered blips (a cough, a door) don't
            // add up: the run resets after a short gap.
            if (!heardSpeech && silenceSinceSpeechMs > RUN_GAP_MS) speechRunMs = 0
        }

        val shouldFinish = finishAfterSilenceMs != null &&
            heardSpeech &&
            silenceSinceSpeechMs >= finishAfterSilenceMs

        return Reading(level = levelFor(db), isSpeech = isSpeech, shouldFinish = shouldFinish)
    }

    companion object {
        private const val SPEECH_MARGIN_DB = 12.0
        /** Anything quieter than this is never speech, however silent the room. */
        private const val ABSOLUTE_SPEECH_DB = -50.0
        /** ~2 s time constant at 20 ms frames, for non-speech frames. */
        private const val FLOOR_RISE_PER_FRAME = 0.01
        /** ~40 s time constant: only a lasting change in the room moves the floor mid-speech. */
        private const val FLOOR_RISE_DURING_SPEECH = 0.0005
        /** Continuous-ish speech needed before a pause can end the recording. */
        private const val MIN_SPEECH_MS = 250L
        /** Gaps up to this long still count as one run of speech (between syllables/words). */
        private const val RUN_GAP_MS = 300L

        private const val QUIET_DB = -60.0
        private const val LOUD_DB = -12.0

        fun dbfs(samples: ShortArray, count: Int): Double {
            var sum = 0.0
            for (i in 0 until count) {
                val s = samples[i].toDouble()
                sum += s * s
            }
            val rms = sqrt(sum / count)
            return if (rms < 1.0) -96.0 else 20.0 * log10(rms / 32768.0)
        }

        /** Maps loudness to 0..1 for drawing; quiet rooms sit near 0, normal speech fills most of it. */
        fun levelFor(db: Double): Float =
            ((db - QUIET_DB) / (LOUD_DB - QUIET_DB)).coerceIn(0.0, 1.0).toFloat()
    }
}
