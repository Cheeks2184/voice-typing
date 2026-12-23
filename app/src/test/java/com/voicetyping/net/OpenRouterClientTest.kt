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
}
