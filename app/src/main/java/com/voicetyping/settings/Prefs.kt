package com.voicetyping.settings

import android.content.Context
import com.voicetyping.bubble.BubbleOverlay
import com.voicetyping.net.OpenRouterClient
import org.json.JSONArray

/**
 * Every user setting except the API key (which lives encrypted in [SecretStore]).
 * Backed by app-private SharedPreferences; read fresh each time the panel opens, so
 * changes in the settings screen apply on the very next dictation.
 */
class Prefs(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    var model: String
        get() = prefs.getString(MODEL, null)?.takeIf { it.isNotBlank() } ?: OpenRouterClient.DEFAULT_MODEL
        set(value) = prefs.edit().putString(MODEL, value.trim()).apply()

    /** ISO-639-1 code, or null for automatic detection. */
    var language: String?
        get() = prefs.getString(LANGUAGE, null)
        set(value) = prefs.edit().putString(LANGUAGE, value).apply()

    /** Names and jargon the speech model should expect. */
    var vocabulary: List<String>
        get() {
            val raw = prefs.getString(VOCABULARY, null) ?: return emptyList()
            return try {
                val arr = JSONArray(raw)
                List(arr.length()) { arr.getString(it) }
            } catch (_: Exception) {
                emptyList()
            }
        }
        set(value) = prefs.edit().putString(VOCABULARY, JSONArray(value).toString()).apply()

    var returnToKeyboard: Boolean
        get() = prefs.getBoolean(RETURN_TO_KEYBOARD, true)
        set(value) = prefs.edit().putBoolean(RETURN_TO_KEYBOARD, value).apply()

    var trailingSpace: Boolean
        get() = prefs.getBoolean(TRAILING_SPACE, true)
        set(value) = prefs.edit().putBoolean(TRAILING_SPACE, value).apply()

    var vibrateOnStart: Boolean
        get() = prefs.getBoolean(VIBRATE, false)
        set(value) = prefs.edit().putBoolean(VIBRATE, value).apply()

    var autoFinish: Boolean
        get() = prefs.getBoolean(AUTO_FINISH, false)
        set(value) = prefs.edit().putBoolean(AUTO_FINISH, value).apply()

    var autoFinishDelayMs: Long
        get() = prefs.getLong(AUTO_FINISH_DELAY, DEFAULT_AUTO_FINISH_DELAY_MS)
        set(value) = prefs.edit().putLong(AUTO_FINISH_DELAY, value).apply()

    /** The person wants HeliBoard's mic key to open Voice typing (drives the setup checklist). */
    var keyboardMode: Boolean
        get() = prefs.getBoolean(KEYBOARD_MODE, true)
        set(value) = prefs.edit().putBoolean(KEYBOARD_MODE, value).apply()

    /** The guided setup has been offered once (first launch). */
    var onboarded: Boolean
        get() = prefs.getBoolean(ONBOARDED, false)
        set(value) = prefs.edit().putBoolean(ONBOARDED, value).apply()

    // ---- floating mic button --------------------------------------------------

    /**
     * The person turned the mic button on (it also needs accessibility access to appear).
     * Always false below Android 13, where the button can't type (see res/values/bools.xml).
     */
    var bubbleEnabled: Boolean
        get() = BUBBLE_SUPPORTED && prefs.getBoolean(BUBBLE_ENABLED, false)
        set(value) = prefs.edit().putBoolean(BUBBLE_ENABLED, value).apply()

    /** Apps where the person long-pressed the button and chose "Hide". */
    var bubbleHiddenApps: Set<String>
        get() = prefs.getStringSet(BUBBLE_HIDDEN, emptySet())!!.toSet()
        set(value) = prefs.edit().putStringSet(BUBBLE_HIDDEN, value).apply()

    var bubbleSide: BubbleOverlay.Side
        get() = if (prefs.getString(BUBBLE_SIDE, null) == "left") BubbleOverlay.Side.LEFT else BubbleOverlay.Side.RIGHT
        set(value) = prefs.edit().putString(BUBBLE_SIDE, if (value == BubbleOverlay.Side.LEFT) "left" else "right").apply()

    /** Gap between the button and the top of the keyboard, in px; null = default. */
    var bubbleLiftPx: Int?
        get() = prefs.getInt(BUBBLE_LIFT, -1).takeIf { it >= 0 }
        set(value) = prefs.edit().putInt(BUBBLE_LIFT, value ?: -1).apply()

    /** The pause length that ends a recording, or null when automatic finishing is off. */
    val effectiveAutoFinishMs: Long? get() = if (autoFinish) autoFinishDelayMs else null

    companion object {
        /** The floating mic button needs Android 13+ (accessibility input channel). */
        val BUBBLE_SUPPORTED = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU

        private const val MODEL = "model"
        private const val LANGUAGE = "language"
        private const val VOCABULARY = "vocabulary"
        private const val RETURN_TO_KEYBOARD = "return_to_keyboard"
        private const val TRAILING_SPACE = "trailing_space"
        private const val VIBRATE = "vibrate_on_start"
        private const val AUTO_FINISH = "auto_finish"
        private const val AUTO_FINISH_DELAY = "auto_finish_delay_ms"
        private const val KEYBOARD_MODE = "keyboard_mode"
        private const val ONBOARDED = "onboarded"
        private const val BUBBLE_ENABLED = "bubble_enabled"
        private const val BUBBLE_HIDDEN = "bubble_hidden_apps"
        private const val BUBBLE_SIDE = "bubble_side"
        private const val BUBBLE_LIFT = "bubble_lift_px"

        const val DEFAULT_AUTO_FINISH_DELAY_MS = 2_000L
        val AUTO_FINISH_CHOICES_MS = listOf(1_500L, 2_000L, 3_000L)

        /** Languages offered in settings. The model auto-detects when none is chosen. */
        val LANGUAGES: List<Pair<String?, String>> = listOf(
            null to "Automatic",
            "en" to "English",
            "es" to "Spanish",
            "fr" to "French",
            "de" to "German",
            "it" to "Italian",
            "pt" to "Portuguese",
            "nl" to "Dutch",
            "ja" to "Japanese",
            "ko" to "Korean",
            "zh" to "Chinese",
            "hi" to "Hindi",
            "ru" to "Russian",
        )

        fun languageLabel(code: String?): String =
            LANGUAGES.firstOrNull { it.first == code }?.second ?: (code ?: "Automatic")
    }
}
