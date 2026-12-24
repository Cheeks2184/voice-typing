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
 * Talks to OpenRouter: speech-to-text for dictation, and text-to-speech for Read aloud.
 *
 * Blocking calls: always invoke from a background thread. Uses the platform's
 * HttpURLConnection so the app needs no networking libraries.
 *
 * API references:
 *  - https://openrouter.ai/docs/api/api-reference/stt/create-transcription
 *  - https://openrouter.ai/docs/guides/overview/multimodal/tts (POST /audio/speech and the
 *    public voice catalog at GET /audio/speech/models)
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
     * A text-to-speech model from the public catalog, with what it accepts.
     *
     * @property voices voice IDs the model publishes (empty: it has one default voice, or
     *                  doesn't publish a list).
     * @property formats audio formats it can return (mp3, wav, pcm...).
     * @property speedRange allowed speed multipliers, or null when speed can't be changed.
     * @property maxChars longest text one request may carry, or null when not published.
     * @property dollarsPerThousandChars price for 1,000 characters, or null when it isn't
     *                  priced per character (some are priced by audio length instead).
     */
    data class VoiceModel(
        val id: String,
        val name: String,
        val voices: List<String>,
        val formats: List<String>,
        val speedRange: ClosedFloatingPointRange<Double>?,
        val maxChars: Int?,
        val dollarsPerThousandChars: Double? = null,
    )

    /** Outcome of a text-to-speech request. */
    sealed interface SpeechResult {
        /** The audio was written to the given file in [format]. */
        data class Success(val format: String) : SpeechResult
        data class Failure(val problem: Problem, val detail: String? = null) : SpeechResult
    }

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

    // ------------------------------------------------------------------ text to speech

    /**
     * Lists text-to-speech models with their voices and limits, merged with per-character
     * prices from the general model list. Both are public endpoints: no key needed. A price
     * lookup failure isn't fatal; the models are still returned without prices.
     */
    fun listVoiceModels(): List<VoiceModel> {
        val catalog = getPublic("audio/speech/models")
        val prices = try {
            parseVoicePrices(getPublic("models?output_modalities=" + URLEncoder.encode("speech", "UTF-8")))
        } catch (_: Exception) {
            emptyMap()
        }
        return parseVoiceModels(catalog).map { it.copy(dollarsPerThousandChars = prices[it.id]) }
    }

    /**
     * Voices [text] and streams the audio into [out].
     *
     * @param voice a voice ID from the model's list, or null to let the model use its default.
     * @param speed a multiplier, or null to leave the model's normal pace (sent only when
     *              not 1.0, since some models reject the field entirely).
     */
    fun synthesize(
        apiKey: String,
        model: String,
        voice: String?,
        speed: Double?,
        text: String,
        format: String,
        out: File,
    ): SpeechResult {
        val body = JSONObject().apply {
            put("model", model)
            put("input", text)
            put("response_format", format)
            if (!voice.isNullOrBlank()) put("voice", voice)
            if (speed != null && speed != 1.0) put("speed", speed)
        }.toString().toByteArray(Charsets.UTF_8)

        val conn = open("audio/speech", apiKey).apply {
            requestMethod = "POST"
            doOutput = true
            readTimeout = SPEECH_READ_TIMEOUT_MS
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Accept", "audio/*")
            setFixedLengthStreamingMode(body.size)
        }
        return try {
            conn.outputStream.use { it.write(body) }
            val code = conn.responseCode
            if (code in 200..299) {
                conn.inputStream.use { input -> out.outputStream().use { input.copyTo(it) } }
                if (out.length() == 0L) SpeechResult.Failure(Problem.UNKNOWN, "Empty audio") else SpeechResult.Success(format)
            } else {
                val (problem, detail) = classify(code, readError(conn))
                SpeechResult.Failure(problem, detail)
            }
        } catch (e: IOException) {
            SpeechResult.Failure(problemFor(e), e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    private fun getPublic(path: String): String {
        val conn = open(path, apiKey = null).apply { requestMethod = "GET" }
        try {
            if (conn.responseCode !in 200..299) throw IOException("HTTP ${conn.responseCode}")
            return conn.inputStream.bufferedReader().use { it.readText() }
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
        /** A speech piece is at most ~1,200 characters; voices for that come back well within this. */
        private const val SPEECH_READ_TIMEOUT_MS = 45_000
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

        /** Parses GET /audio/speech/models (see [VoiceModel]). Models without any audio format are dropped. */
        fun parseVoiceModels(json: String): List<VoiceModel> {
            val data = JSONObject(json).optJSONArray("data") ?: return emptyList()
            return (0 until data.length()).mapNotNull { i ->
                val o = data.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                val speech = o.optJSONArray("output_modalities")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }.firstOrNull { it.optString("type") == "speech" }
                } ?: return@mapNotNull null
                val params = speech.optJSONObject("supported_parameters") ?: JSONObject()
                fun enumValues(name: String): List<String> {
                    val p = params.optJSONObject(name) ?: return emptyList()
                    if (p.optString("type") != "enum") return emptyList()
                    val v = p.optJSONArray("values") ?: return emptyList()
                    return (0 until v.length()).mapNotNull { v.optString(it).takeIf { s -> s.isNotBlank() } }
                }
                val formats = enumValues("response_format")
                if (formats.isEmpty()) return@mapNotNull null
                val speed = params.optJSONObject("speed")?.takeIf { it.optString("type") == "range" }?.let {
                    val min = it.optDouble("min", Double.NaN)
                    val max = it.optDouble("max", Double.NaN)
                    if (min.isNaN() || max.isNaN() || min >= max) null else min..max
                }
                val maxChars = o.optJSONArray("input_modalities")?.let { arr ->
                    (0 until arr.length()).mapNotNull { arr.optJSONObject(it) }
                        .firstOrNull { it.optString("type") == "text" }
                        ?.optInt("max_characters", 0)?.takeIf { it > 0 }
                }
                VoiceModel(
                    id = id,
                    name = o.optString("name").ifBlank { id },
                    voices = enumValues("voice"),
                    formats = formats,
                    speedRange = speed,
                    maxChars = maxChars,
                )
            }.sortedBy { it.name.lowercase() }
        }

        /**
         * Per-character prices from GET /models?output_modalities=speech, as dollars per
         * 1,000 characters. Only models priced purely per input character are included;
         * ones that also charge for audio output can't be summed up that simply.
         */
        fun parseVoicePrices(json: String): Map<String, Double> {
            val data = JSONObject(json).optJSONArray("data") ?: return emptyMap()
            return (0 until data.length()).mapNotNull { i ->
                val o = data.optJSONObject(i) ?: return@mapNotNull null
                val pricing = o.optJSONObject("pricing") ?: return@mapNotNull null
                val prompt = pricing.optString("prompt").toDoubleOrNull() ?: return@mapNotNull null
                val completion = pricing.optString("completion").toDoubleOrNull() ?: 0.0
                if (completion != 0.0) return@mapNotNull null
                o.optString("id").takeIf { it.isNotBlank() }?.let { it to prompt * 1000 }
            }.toMap()
        }

        /**
         * The best audio format to ask for. MP3 is preferred (small, self-describing, and
         * streams for every provider); WAV next (self-describing); raw PCM last, since its
         * sample rate isn't stated in the response and has to be assumed (see
         * [pcmSampleRate]).
         */
        fun pickFormat(formats: List<String>): String = when {
            formats.isEmpty() || "mp3" in formats -> "mp3"
            "wav" in formats -> "wav"
            else -> "pcm"
        }

        /**
         * Sample rate of a model's raw PCM output (16-bit mono). OpenRouter's docs give 24 kHz
         * for most providers and 44.1 kHz for HeyGen; the response doesn't say.
         */
        fun pcmSampleRate(model: String): Int = if (model.startsWith("heygen/")) 44_100 else 24_000
    }
}
