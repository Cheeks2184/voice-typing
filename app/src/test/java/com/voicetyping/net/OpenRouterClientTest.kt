package com.voicetyping.net

import com.voicetyping.net.OpenRouterClient.Problem
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Unit tests for the pure helpers in [OpenRouterClient]'s companion: HTTP status
 * classification, network-error classification, and model-list parsing. No network calls.
 */
class OpenRouterClientTest {

    private fun problemFor(code: Int, message: String? = null): Problem =
        OpenRouterClient.classify(code, message).first

    // --- classify: HTTP status -> user-facing category -----------------------------------

    @Test
    fun `401 means the key was rejected`() {
        assertEquals(Problem.KEY_REJECTED, problemFor(401))
    }

    @Test
    fun `402 means out of credit`() {
        assertEquals(Problem.OUT_OF_CREDIT, problemFor(402))
    }

    @Test
    fun `403 with a spend limit message means out of credit`() {
        assertEquals(Problem.OUT_OF_CREDIT, problemFor(403, "Spend limit reached for this key"))
    }

    @Test
    fun `403 mentioning credit means out of credit`() {
        assertEquals(Problem.OUT_OF_CREDIT, problemFor(403, "Insufficient credits"))
    }

    @Test
    fun `403 for a disabled key means the key was rejected`() {
        assertEquals(Problem.KEY_REJECTED, problemFor(403, "This key is disabled"))
    }

    @Test
    fun `403 with no message means the key was rejected`() {
        assertEquals(Problem.KEY_REJECTED, problemFor(403, null))
    }

    @Test
    fun `404 means the model is unavailable`() {
        assertEquals(Problem.MODEL_UNAVAILABLE, problemFor(404))
    }

    @Test
    fun `400 and 413 mean the audio was rejected`() {
        assertEquals(Problem.AUDIO_REJECTED, problemFor(400))
        assertEquals(Problem.AUDIO_REJECTED, problemFor(413))
    }

    @Test
    fun `415 and 422 also mean the audio was rejected`() {
        assertEquals(Problem.AUDIO_REJECTED, problemFor(415))
        assertEquals(Problem.AUDIO_REJECTED, problemFor(422))
    }

    @Test
    fun `429 means rate limited`() {
        assertEquals(Problem.RATE_LIMITED, problemFor(429))
    }

    @Test
    fun `502 and 503 mean the service is down`() {
        assertEquals(Problem.SERVICE_DOWN, problemFor(502))
        assertEquals(Problem.SERVICE_DOWN, problemFor(503))
    }

    @Test
    fun `524 and 408 mean timed out`() {
        assertEquals(Problem.TIMED_OUT, problemFor(524))
        assertEquals(Problem.TIMED_OUT, problemFor(408))
    }

    @Test
    fun `an unrecognised status such as 418 is unknown`() {
        assertEquals(Problem.UNKNOWN, problemFor(418))
    }

    @Test
    fun `classify passes the service message through as the detail`() {
        assertEquals("Bad gateway upstream", OpenRouterClient.classify(502, "Bad gateway upstream").second)
        assertNull(OpenRouterClient.classify(502, null).second)
    }

    // --- problemFor: IOException -> category ----------------------------------------------

    @Test
    fun `socket timeout means timed out`() {
        assertEquals(Problem.TIMED_OUT, OpenRouterClient.problemFor(SocketTimeoutException("read timed out")))
    }

    @Test
    fun `unknown host means offline`() {
        assertEquals(Problem.OFFLINE, OpenRouterClient.problemFor(UnknownHostException("openrouter.ai")))
    }

    @Test
    fun `other network failures also count as offline`() {
        assertEquals(Problem.OFFLINE, OpenRouterClient.problemFor(IOException("connection reset")))
    }

    // --- parseModels ---------------------------------------------------------------------

    @Test
    fun `parseModels sorts by name case-insensitively and skips entries without an id`() {
        val json = """{"data":[
            {"id":"b/x","name":"Zed"},
            {"id":"a/y","name":"alpha"},
            {"id":"","name":"skip"},
            {"name":"noid"}
        ]}"""
        val models = OpenRouterClient.parseModels(json)
        assertEquals(
            listOf(
                OpenRouterClient.SpeechModel(id = "a/y", name = "alpha"),
                OpenRouterClient.SpeechModel(id = "b/x", name = "Zed"),
            ),
            models,
        )
    }

    @Test
    fun `parseModels sorts mixed-case names alphabetically`() {
        val json = """{"data":[
            {"id":"m/c","name":"charlie"},
            {"id":"m/a","name":"Alpha"},
            {"id":"m/b","name":"beta"}
        ]}"""
        assertEquals(listOf("m/a", "m/b", "m/c"), OpenRouterClient.parseModels(json).map { it.id })
    }

    @Test
    fun `parseModels uses the id as the name when the name is blank or missing`() {
        val json = """{"data":[
            {"id":"c/z","name":""},
            {"id":"d/w"}
        ]}"""
        val models = OpenRouterClient.parseModels(json)
        assertEquals(listOf("c/z", "d/w"), models.map { it.name })
        assertEquals(listOf("c/z", "d/w"), models.map { it.id })
    }

    @Test
    fun `parseModels returns an empty list when data is missing`() {
        assertTrue(OpenRouterClient.parseModels("""{"error":"nope"}""").isEmpty())
    }

    @Test
    fun `parseModels returns an empty list for an empty data array`() {
        assertTrue(OpenRouterClient.parseModels("""{"data":[]}""").isEmpty())
    }

    // --- parseVoiceModels (text-to-speech catalog) -------------------------------------
    // Tests added with the Read aloud feature. speechJson() builds the smallest speech model
    // the parser accepts; each test adds only the fields it is checking.

    /** A minimal text-to-speech catalog entry with one response format and no voices, speed or limits. */
    private fun speechJson(id: String, name: String, formats: String = """["mp3"]"""): String =
        """{"id":"$id","name":"$name","output_modalities":[{"type":"speech","supported_parameters":{"response_format":{"type":"enum","values":$formats}}}]}"""

    @Test
    fun `parseVoiceModels reads voices formats speed range and max characters`() {
        val json = """{"data":[{
            "id":"heygen/x","name":"Heygen X",
            "input_modalities":[{"type":"text","max_characters":5000}],
            "output_modalities":[{"type":"speech","supported_parameters":{
                "voice":{"type":"enum","values":["Ava","Ben"]},
                "response_format":{"type":"enum","values":["mp3","pcm"]},
                "speed":{"type":"range","min":0.7,"max":1.2}}}]}]}"""

        val models = OpenRouterClient.parseVoiceModels(json)

        assertEquals(1, models.size)
        val model = models.single()
        assertEquals("heygen/x", model.id)
        assertEquals("Heygen X", model.name)
        assertEquals(listOf("Ava", "Ben"), model.voices)
        assertEquals(listOf("mp3", "pcm"), model.formats)
        assertEquals(0.7..1.2, model.speedRange)
        assertEquals(5000, model.maxChars)
        assertNull(model.dollarsPerThousandChars)
    }

    @Test
    fun `parseVoiceModels drops a speech model with no response format`() {
        val json = """{"data":[{"id":"x/no-format","name":"No format","output_modalities":[
            {"type":"speech","supported_parameters":{"voice":{"type":"enum","values":["Ava"]}}}]}]}"""

        assertTrue(OpenRouterClient.parseVoiceModels(json).isEmpty())
    }

    @Test
    fun `parseVoiceModels drops a model that only outputs text`() {
        val json = """{"data":[{"id":"x/stt","name":"Transcriber","output_modalities":[{"type":"text"}]}]}"""

        assertTrue(OpenRouterClient.parseVoiceModels(json).isEmpty())
    }

    @Test
    fun `parseVoiceModels leaves speed range null when speed is not offered`() {
        val json = """{"data":[${speechJson("a/bee", "Bee")}]}"""

        assertNull(OpenRouterClient.parseVoiceModels(json).single().speedRange)
    }

    @Test
    fun `parseVoiceModels leaves voices and max characters empty when not published`() {
        val json = """{"data":[${speechJson("a/bee", "Bee")}]}"""
        val model = OpenRouterClient.parseVoiceModels(json).single()

        assertTrue(model.voices.isEmpty())
        assertNull(model.maxChars)
    }

    @Test
    fun `parseVoiceModels sorts models by name case-insensitively`() {
        val json = """{"data":[${speechJson("z/one", "zeta")},${speechJson("a/two", "Alpha")}]}"""

        assertEquals(listOf("a/two", "z/one"), OpenRouterClient.parseVoiceModels(json).map { it.id })
    }

    // --- parseVoicePrices --------------------------------------------------------------

    @Test
    fun `parseVoicePrices converts the per character price to dollars per thousand characters`() {
        val json = """{"data":[
            {"id":"x/tts","pricing":{"prompt":"0.00004","completion":"0"}},
            {"id":"x/nopricing"}
        ]}"""

        val prices = OpenRouterClient.parseVoicePrices(json)

        assertEquals(setOf("x/tts"), prices.keys)
        assertEquals(0.04, prices.getValue("x/tts"), 1e-9)
    }

    @Test
    fun `parseVoicePrices leaves out models that also charge for output`() {
        val json = """{"data":[{"id":"x/paid-output","pricing":{"prompt":"0.00001","completion":"0.00002"}}]}"""

        assertTrue(OpenRouterClient.parseVoicePrices(json).isEmpty())
    }

    // --- pickFormat and pcmSampleRate --------------------------------------------------

    @Test
    fun `pickFormat prefers mp3`() {
        assertEquals("mp3", OpenRouterClient.pickFormat(listOf("mp3", "pcm")))
    }

    @Test
    fun `pickFormat takes wav over raw pcm`() {
        assertEquals("wav", OpenRouterClient.pickFormat(listOf("pcm", "wav")))
    }

    @Test
    fun `pickFormat uses pcm when it is the only format offered`() {
        assertEquals("pcm", OpenRouterClient.pickFormat(listOf("pcm")))
    }

    @Test
    fun `pickFormat assumes mp3 when no formats are listed`() {
        assertEquals("mp3", OpenRouterClient.pickFormat(emptyList()))
    }

    @Test
    fun `pcmSampleRate is 44100 for HeyGen models`() {
        assertEquals(44_100, OpenRouterClient.pcmSampleRate("heygen/x"))
    }

    @Test
    fun `pcmSampleRate is 24000 for other models`() {
        assertEquals(24_000, OpenRouterClient.pcmSampleRate("openai/tts-1"))
    }
}
