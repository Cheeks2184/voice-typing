package com.voicetyping.audio

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Unit tests for [SpeechActivityMeter] using synthetic audio: digital silence, and a 440 Hz
 * sine at amplitude 8000 (about -15 dBFS RMS) standing in for speech.
 *
 * Frames are 320 samples at 16 kHz (20 ms), the same size the recorder delivers.
 */
class SpeechActivityMeterTest {

    private val rate = 16_000
    private val frameSamples = 320
    private val frameMs = 20L

    private fun silentFrame() = ShortArray(frameSamples)

    /** Continuous sine across frames: [index] is the frame number, so frames join without clicks. */
    private fun toneFrame(index: Int): ShortArray = ShortArray(frameSamples) { i ->
        val n = index * frameSamples + i
        (8000.0 * sin(2 * PI * 440.0 * n / rate)).roundToInt().toShort()
    }

    private fun framesFor(ms: Long) = (ms / frameMs).toInt()

    /** Feeds consecutive 20 ms frames and keeps every reading so tests can check frame by frame. */
    private inner class Harness(finishAfterSilenceMs: Long?) {
        val meter = SpeechActivityMeter(rate, finishAfterSilenceMs)
        private var toneIndex = 0

        fun silence(ms: Long): List<SpeechActivityMeter.Reading> =
            List(framesFor(ms)) { meter.process(silentFrame(), frameSamples) }

        fun tone(ms: Long): List<SpeechActivityMeter.Reading> =
            List(framesFor(ms)) { meter.process(toneFrame(toneIndex++), frameSamples) }
    }

    // --- dBFS and level mapping (static helpers) -----------------------------------------

    @Test
    fun `all-zero frame measures as -96 dBFS`() {
        assertEquals(-96.0, SpeechActivityMeter.dbfs(ShortArray(frameSamples), frameSamples), 0.0)
    }

    @Test
    fun `full-scale square wave measures about 0 dBFS`() {
        val square = ShortArray(frameSamples) { i -> (if (i % 2 == 0) 32767 else -32767).toShort() }
        assertEquals(0.0, SpeechActivityMeter.dbfs(square, frameSamples), 0.01)
    }

    @Test
    fun `dbfs only measures the first count samples`() {
        val half = frameSamples / 2
        // Loud first half, silent second half.
        val samples = ShortArray(frameSamples)
        for (i in 0 until half) samples[i] = 32767.toShort()
        assertEquals(0.0, SpeechActivityMeter.dbfs(samples, half), 0.01)
        // Whole buffer: RMS is sqrt(1/2) of full scale, about -3.01 dBFS.
        assertEquals(-3.01, SpeechActivityMeter.dbfs(samples, frameSamples), 0.01)
    }

    @Test
    fun `levelFor clamps to the 0 to 1 range`() {
        assertEquals(0f, SpeechActivityMeter.levelFor(-200.0), 0f)
        assertEquals(0f, SpeechActivityMeter.levelFor(-96.0), 0f)
        assertEquals(1f, SpeechActivityMeter.levelFor(0.0), 0f)
        assertEquals(1f, SpeechActivityMeter.levelFor(20.0), 0f)
    }

    @Test
    fun `levelFor is linear between -60 dBFS (empty) and -12 dBFS (full)`() {
        assertEquals(0f, SpeechActivityMeter.levelFor(-60.0), 1e-6f)
        assertEquals(0.5f, SpeechActivityMeter.levelFor(-36.0), 1e-6f)
        assertEquals(1f, SpeechActivityMeter.levelFor(-12.0), 1e-6f)
    }

    // --- per-frame readings --------------------------------------------------------------

    @Test
    fun `level is near zero for silence and high for a loud tone`() {
        val h = Harness(finishAfterSilenceMs = 1500)
        assertTrue(h.silence(200).all { it.level == 0f })
        val toneLevel = h.tone(200).last().level
        assertTrue("tone level was $toneLevel", toneLevel > 0.8f && toneLevel <= 1f)
    }

    @Test
    fun `zero-length frame is reported as neither speech nor finish`() {
        val meter = SpeechActivityMeter(rate, finishAfterSilenceMs = 1500)
        val reading = meter.process(silentFrame(), 0)
        assertEquals(0f, reading.level, 0f)
        assertFalse(reading.isSpeech)
        assertFalse(reading.shouldFinish)
    }

    // --- automatic finish ----------------------------------------------------------------

    @Test
    fun `null finishAfterSilence never requests finishing, even after speech and long silence`() {
        val h = Harness(finishAfterSilenceMs = null)
        h.silence(500)
        h.tone(1000)
        assertTrue("speech must have been heard for this test to mean anything", h.meter.heardSpeech)
        val pause = h.silence(10_000)
        assertTrue(pause.none { it.shouldFinish })
    }

    @Test
    fun `silence alone never finishes, even after 10 seconds`() {
        val h = Harness(finishAfterSilenceMs = 1500)
        val readings = h.silence(10_000)
        assertTrue(readings.none { it.isSpeech })
        assertTrue(readings.none { it.shouldFinish })
        assertFalse(h.meter.heardSpeech)
    }

    @Test
    fun `finishes only once 1500 ms of silence follows speech`() {
        val h = Harness(finishAfterSilenceMs = 1500)
        h.silence(500) // room tone, so the noise floor settles before speech starts
        val speech = h.tone(1000)
        assertTrue("every speech frame is detected", speech.all { it.isSpeech })
        assertTrue("no finish while speaking", speech.none { it.shouldFinish })

        val pause = h.silence(2000)
        val firstFinish = pause.indexOfFirst { it.shouldFinish }
        // Frame k of the pause ends k * 20 ms after speech stopped; 1500 ms is frame 75 (index 74).
        assertEquals("first finishing frame", 74, firstFinish)
        assertEquals("finish happens at exactly 1500 ms", 1500L, (firstFinish + 1) * frameMs)
        assertTrue("once armed it stays armed", pause.drop(firstFinish).all { it.shouldFinish })
    }

    @Test
    fun `a 100 ms blip of speech does not arm auto-finish`() {
        val h = Harness(finishAfterSilenceMs = 1500)
        h.silence(500)
        val blip = h.tone(100)
        assertTrue("the blip is detected as speech", blip.all { it.isSpeech })
        assertFalse("but 100 ms is below the 250 ms minimum", h.meter.heardSpeech)
        val after = h.silence(3000)
        assertTrue(after.none { it.shouldFinish })
    }

    @Test
    fun `speech arms auto-finish at the 250 ms minimum, not before`() {
        val h = Harness(finishAfterSilenceMs = 1500)
        h.silence(500)
        h.tone(240)
        assertFalse(h.meter.heardSpeech)
        h.tone(20) // 260 ms of speech in total
        assertTrue(h.meter.heardSpeech)
    }

    // --- known issue: sustained speech (see report; these assert the intended behaviour) -------

    @Test
    fun `steady speech for 6 seconds keeps being detected as speech`() {
        val h = Harness(finishAfterSilenceMs = 1500)
        h.silence(500)
        val speech = h.tone(6000)
        val firstMissed = speech.indexOfFirst { !it.isSpeech }
        assertEquals("first frame of sustained speech not detected as speech (-1 = none)", -1, firstMissed)
    }

    @Test
    fun `steady speech for 6 seconds does not request finishing`() {
        val h = Harness(finishAfterSilenceMs = 1500)
        h.silence(500)
        val speech = h.tone(6000)
        val firstFinish = speech.indexOfFirst { it.shouldFinish }
        assertEquals("finish requested mid-speech at frame (-1 = never)", -1, firstFinish)
    }
}
