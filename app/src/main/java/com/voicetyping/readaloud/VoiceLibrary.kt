package com.voicetyping.readaloud

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * Browses a voice provider's public voice library, for voice models whose voices aren't
 * a fixed list.
 *
 * OpenRouter publishes a fixed voice list for most speech models ("sarah", "george"...),
 * and the settings screen offers those. Fish Audio's models (Drama 3, S3 Pro, S2...)
 * instead take any voice from Fish Audio's public library, a 32-character voice ID
 * (OpenRouter lists their voice as free-form). Leaving it empty gives a different stock
 * voice every time. This class searches that library so a voice can be picked by name
 * and previewed, and the chosen ID is then sent as `voice` like any other.
 *
 * Fish Audio's listing (`GET https://api.fish.audio/model`) works without an account or
 * key. Only the search words, the phone's language and the page number are sent; the
 * OpenRouter key never goes there. Previews are Fish Audio's own sample clips, so
 * browsing costs nothing.
 *
 * Network calls block: use from a background thread.
 */
class VoiceLibrary {

    data class Voice(
        /** What's sent as `voice` (Fish Audio's voice ID). */
        val id: String,
        val name: String,
        /** Short descriptive tags in display order, e.g. "female", "young", "narration". */
        val tags: List<String>,
        val languages: List<String>,
        /** A short sample clip (mp3 URL), or null if the voice has none. */
        val previewUrl: String?,
    )

    data class Page(
        val voices: List<Voice>,
        val hasMore: Boolean,
        /** How many results the listing will actually return in total, if it says (it caps paging). */
        val reachable: Int? = null,
    )

    /**
     * One page of voices: the most used ones when [query] is blank, otherwise the best
     * matches for it (Fish Audio matches titles, descriptions and tags). [language] (an
     * ISO code like "en") narrows to voices that speak it. Null if the library couldn't
     * be reached.
     */
    fun search(query: String?, page: Int, language: String?): Page? = try {
        val params = buildList {
            add("page_size=$PAGE_SIZE")
            add("page_number=$page")
            if (query.isNullOrBlank()) add("sort_by=task_count") else add("title=" + enc(query.trim()))
            if (!language.isNullOrBlank()) add("language=" + enc(language))
        }.joinToString("&")
        val conn = URL("$FISH_MODELS_URL?$params").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 10_000
            conn.readTimeout = 15_000
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("User-Agent", "VoiceTyping-Android")
            if (conn.responseCode !in 200..299) {
                Log.w(TAG, "Voice library answered HTTP ${conn.responseCode}")
                null
            } else {
                parsePage(conn.inputStream.bufferedReader().use { it.readText() })
            }
        } finally {
            conn.disconnect()
        }
    } catch (e: Exception) {
        Log.w(TAG, "Voice library unreachable", e)
        null
    }

    companion object {
        private const val TAG = "VoiceTypingVoices"
        private const val FISH_MODELS_URL = "https://api.fish.audio/model"
        const val PAGE_SIZE = 30

        /**
         * A dependable starting voice for library models, so choosing one doesn't leave
         * the random stock voice. "Sarah" is the public voice Fish Audio's own API
         * reference uses in its examples.
         */
        val DEFAULT_VOICE = Voice(
            id = "933563129e564b19a115bedd57b7406a",
            name = "Sarah",
            tags = listOf("female", "young", "conversational"),
            languages = listOf("en"),
            previewUrl = null,
        )

        /** Whether [modelId]'s voices come from a browsable library rather than a fixed list. */
        fun supports(modelId: String): Boolean = modelId.startsWith("fish-audio/")

        /** Parses Fish Audio's model listing, keeping only finished text-to-speech voices. */
        fun parsePage(json: String): Page {
            val root = JSONObject(json)
            val items = root.optJSONArray("items") ?: JSONArray()
            val voices = (0 until items.length()).mapNotNull { i ->
                val o = items.optJSONObject(i) ?: return@mapNotNull null
                val id = o.optString("_id").takeIf { it.isNotBlank() } ?: return@mapNotNull null
                if (o.optString("type", "tts") != "tts") return@mapNotNull null
                if (o.optString("state", "trained") != "trained") return@mapNotNull null
                val name = o.optString("title").trim().takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val samples = o.optJSONArray("samples")
                val preview = (0 until (samples?.length() ?: 0))
                    .firstNotNullOfOrNull { samples!!.optJSONObject(it)?.optString("audio")?.takeIf { a -> a.startsWith("https://") } }
                Voice(id, name, strings(o.optJSONArray("tags")), strings(o.optJSONArray("languages")), preview)
            }
            val bound = root.optInt("accessible_upper_bound", -1).takeIf { it > 0 }
            return Page(voices, root.optBoolean("has_more", false), bound)
        }

        /**
         * A one-line description from a voice's tags and languages, e.g.
         * "Female · Young · Narration · English". At most four tags, so rows stay one line.
         */
        fun describe(voice: Voice, languageName: (String) -> String): String {
            val tags = voice.tags.take(4).map { t ->
                (TAG_WORDING[t.lowercase()] ?: t.replace('-', ' ')).replaceFirstChar { it.uppercase() }
            }
            val langs = voice.languages.take(2).map(languageName)
            return (tags + langs).distinct().joinToString(" · ")
        }

        /** Kinder or clearer wording for a few library tags. */
        private val TAG_WORDING = mapOf("old" to "mature", "elderly" to "mature")

        private fun strings(a: JSONArray?): List<String> =
            (0 until (a?.length() ?: 0)).mapNotNull { a!!.optString(it).trim().takeIf { s -> s.isNotEmpty() } }

        private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")
    }
}
