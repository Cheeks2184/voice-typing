package com.voicetyping.net

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL
import java.net.URLEncoder
import java.net.UnknownHostException
import java.util.concurrent.ConcurrentHashMap
import javax.net.ssl.SSLException

/**
 * Talks to OpenRouter's speech-to-text API.
 *
 * Blocking calls: always invoke from a background thread. Uses the platform's
 * HttpURLConnection so the app needs no networking libraries.
 *
 * API reference: https://openrouter.ai/docs/api/api-reference/stt/create-transcription
 */
class OpenRouterClient(private val baseUrl: String = DEFAULT_BASE_URL) {

    /** Outcome of a transcription. Failures carry a category the panel turns into plain words. */
    sealed interface TranscriptionResult {
        data class Success(val text: String) : TranscriptionResult
        data class Failure(val problem: Problem, val detail: String? = null) : TranscriptionResult
    }

    enum class Problem {
        OFFLINE,          // no connection / DNS / TLS failure
        TIMED_OUT,        // the service took too long
        KEY_REJECTED,     // 401, or 403 for a disabled key
        OUT_OF_CREDIT,    // 402, or 403 for a spend limit
        MODEL_UNAVAILABLE,// 404: unknown model or nobody can serve it right now
        AUDIO_REJECTED,   // 400/413: audio the service couldn't use
        RATE_LIMITED,     // 429
        SERVICE_DOWN,     // 5xx
        UNKNOWN,
    }

    enum class KeyCheck { VALID, REJECTED, UNREACHABLE }

    data class SpeechModel(val id: String, val name: String)

    /**
     * Sends a WAV recording for transcription.
     *
     * Vocabulary hints go in the documented `keyterms[]` field. Not every speech model
     * supports it; if the service rejects the request because of it, we retry once without
     * hints and remember that model so later recordings skip the wasted round trip.
     */
    fun transcribe(
        apiKey: String,
        model: String,
        audio: File,
        language: String?,
        keyterms: List<String>,
    ): TranscriptionResult {
        val useTerms = keyterms.isNotEmpty() && model !in modelsWithoutKeyterms
        val first = postTranscription(apiKey, model, audio, language, if (useTerms) keyterms else emptyList())
        if (useTerms && first is TranscriptionResult.Failure && first.problem == Problem.AUDIO_REJECTED) {
            val retry = postTranscription(apiKey, model, audio, language, emptyList())
            if (retry is TranscriptionResult.Success) modelsWithoutKeyterms += model
            return retry
        }
        return first
    }

    private fun postTranscription(
        apiKey: String,
        model: String,
        audio: File,
        language: String?,
        keyterms: List<String>,
    ): TranscriptionResult {
        val body = Multipart()
            .text("model", model)
            .apply { if (!language.isNullOrBlank()) text("language", language) }
            .apply { keyterms.forEach { text("keyterms[]", it) } }
            .file("file", "recording.wav", "audio/wav", audio)

        val conn = open("audio/transcriptions", apiKey).apply {
            requestMethod = "POST"
            doOutput = true
            readTimeout = TRANSCRIBE_READ_TIMEOUT_MS
            setRequestProperty("Content-Type", body.contentType)
            setFixedLengthStreamingMode(body.contentLength())
        }
        return try {
            conn.outputStream.use { body.writeTo(it) }
            val code = conn.responseCode
            if (code in 200..299) {
                val json = JSONObject(conn.inputStream.bufferedReader().use { it.readText() })
                TranscriptionResult.Success(json.optString("text", ""))
            } else {
                val (problem, detail) = classify(code, readError(conn))
                TranscriptionResult.Failure(problem, detail)
            }
        } catch (e: IOException) {
            TranscriptionResult.Failure(problemFor(e), e.javaClass.simpleName)
        } catch (e: org.json.JSONException) {
            TranscriptionResult.Failure(Problem.UNKNOWN, "Unreadable response")
        } finally {
            conn.disconnect()
        }
    }

    /** Confirms a key works without spending anything. */
    fun checkKey(apiKey: String): KeyCheck {
        val conn = open("key", apiKey).apply { requestMethod = "GET" }
        return try {
            when (conn.responseCode) {
                in 200..299 -> KeyCheck.VALID
                401, 403 -> KeyCheck.REJECTED
                else -> KeyCheck.UNREACHABLE
            }
        } catch (e: IOException) {
            KeyCheck.UNREACHABLE
        } finally {
            conn.disconnect()
        }
    }

    /** Lists only speech-to-text models. Public endpoint: no key needed. */
    fun listSpeechModels(): List<SpeechModel> {
        val query = "output_modalities=" + URLEncoder.encode("transcription", "UTF-8")
        val conn = open("models?$query", apiKey = null).apply { requestMethod = "GET" }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return parseModels(conn.inputStream.bufferedReader().use { it.readText() })
        } finally {
            conn.disconnect()
        }
    }

    private fun open(path: String, apiKey: String?): HttpURLConnection =
        (URL(baseUrl.trimEnd('/') + "/" + path).openConnection() as HttpURLConnection).apply {
            connectTimeout = CONNECT_TIMEOUT_MS
            readTimeout = DEFAULT_READ_TIMEOUT_MS
            setRequestProperty("Accept", "application/json")
            setRequestProperty("User-Agent", USER_AGENT)
            // Optional attribution shown in the OpenRouter activity log, so these calls are
            // easy to tell apart from other apps using the same account.
            setRequestProperty("X-Title", "Voice Typing (Android)")
            if (apiKey != null) setRequestProperty("Authorization", "Bearer $apiKey")
        }

    private fun readError(conn: HttpURLConnection): String? = try {
        val raw = conn.errorStream?.bufferedReader()?.use { it.readText() }
        raw?.let { JSONObject(it).optJSONObject("error")?.optString("message") }
    } catch (_: Exception) {
        null
    }

    companion object {
        const val DEFAULT_BASE_URL = "https://openrouter.ai/api/v1/"
        const val DEFAULT_MODEL = "assemblyai/universal-3-6-pro"

        private const val CONNECT_TIMEOUT_MS = 15_000
        private const val DEFAULT_READ_TIMEOUT_MS = 20_000
        /** The service itself gives up after ~60 s of processing; allow for upload time too. */
        private const val TRANSCRIBE_READ_TIMEOUT_MS = 90_000
        private const val USER_AGENT = "VoiceTyping/1.0 (Android)"

        /** Models that rejected vocabulary hints during this app session. */
        private val modelsWithoutKeyterms: MutableSet<String> = ConcurrentHashMap.newKeySet()

        /** Maps HTTP status (+ the service's message) to a user-facing category. */
        fun classify(code: Int, message: String?): Pair<Problem, String?> {
            val m = message?.lowercase().orEmpty()
            val problem = when (code) {
                401 -> Problem.KEY_REJECTED
                402 -> Problem.OUT_OF_CREDIT
                // 403 covers both "spend limit reached" and "key disabled"; only spending
                // wording means credit. Anything else is treated as a key problem.
                403 -> if ("credit" in m || "spend" in m || "insufficient" in m) Problem.OUT_OF_CREDIT else Problem.KEY_REJECTED
                404 -> Problem.MODEL_UNAVAILABLE
                400, 413, 415, 422 -> Problem.AUDIO_REJECTED
                408, 524 -> Problem.TIMED_OUT
                429 -> Problem.RATE_LIMITED
                in 500..599 -> Problem.SERVICE_DOWN
                else -> Problem.UNKNOWN
            }
            return problem to message
        }

        fun problemFor(e: IOException): Problem = when (e) {
            is SocketTimeoutException -> Problem.TIMED_OUT
            is UnknownHostException, is SSLException, is java.net.ConnectException,
            is java.net.NoRouteToHostException -> Problem.OFFLINE
            else -> Problem.OFFLINE
        }

        fun parseModels(json: String): List<SpeechModel> {
            val data = JSONObject(json).optJSONArray("data") ?: return emptyList()
            return (0 until data.length()).mapNotNull { i ->
                val o = data.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                SpeechModel(id = id, name = o.optString("name").ifBlank { id })
            }.sortedBy { it.name.lowercase() }
        }
    }
}
