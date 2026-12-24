package com.voicetyping.settings

import android.content.Context
import com.voicetyping.bubble.BubbleOverlay
import com.voicetyping.net.OpenRouterClient
import com.voicetyping.readaloud.VoiceLibrary
import org.json.JSONArray

/**
 * Every user setting except the API key (which lives encrypted in [SecretStore]).
 * Backed by app-private SharedPreferences; read fresh each time the panel opens, so
 * changes in the settings screen apply on the very next dictation.
 */
class Prefs(context: Context) {

    private val prefs = context.getSharedPreferences("settings", Context.MODE_PRIVATE)

    /** Speech model ID. Setting it directly (a typed-in name) forgets the display name. */
    var model: String
        get() = prefs.getString(MODEL, null)?.takeIf { it.isNotBlank() } ?: OpenRouterClient.DEFAULT_MODEL
        set(value) = prefs.edit().putString(MODEL, value.trim()).remove(MODEL_NAME).apply()

    /**
     * What settings shows for the speech model: its name without the "Company: " prefix
     * ("Universal-3.6 Pro"), or the ID for one typed in by hand.
     */
    val modelName: String
        get() = prefs.getString(MODEL_NAME, null)
            ?: if (model == OpenRouterClient.DEFAULT_MODEL) DEFAULT_MODEL_NAME else model

    /** Saves a speech model picked from the list, with the name to show for it. */
    fun chooseModel(model: OpenRouterClient.SpeechModel) {
        prefs.edit().putString(MODEL, model.id).putString(MODEL_NAME, model.name.substringAfter(": ")).apply()
    }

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

    /** Write spelled-out numbers in English dictation as digits ("twenty two" → "22"). */
    var numbersAsDigits: Boolean
        get() = prefs.getBoolean(NUMBERS_AS_DIGITS, true)
        set(value) = prefs.edit().putBoolean(NUMBERS_AS_DIGITS, value).apply()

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

    /**
     * HeliBoard mode counts (setup steps, settings rows) only where it's offered: see
     * [KEYBOARD_MODE_OFFERED]. The keyboard panel itself keeps working for anyone who
     * already switched it on; it's only left out of settings and setup.
     */
    val keyboardModeActive: Boolean get() = KEYBOARD_MODE_OFFERED && keyboardMode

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

    // ---- read aloud --------------------------------------------------------------

    /** The person turned Read aloud on (it also needs accessibility access, Android 13+). */
    var readAloudEnabled: Boolean
        get() = BUBBLE_SUPPORTED && prefs.getBoolean(READ_ALOUD_ENABLED, false)
        set(value) = prefs.edit().putBoolean(READ_ALOUD_ENABLED, value).apply()

    var voiceModel: String
        get() = prefs.getString(VOICE_MODEL, null)?.takeIf { it.isNotBlank() } ?: DEFAULT_VOICE_MODEL
        set(value) = prefs.edit().putString(VOICE_MODEL, value.trim()).apply()

    /** The chosen voice model's display name, without the "Provider: " prefix. */
    val voiceModelName: String
        get() = prefs.getString(VOICE_MODEL_NAME, null)
            ?: if (voiceModel == DEFAULT_VOICE_MODEL) DEFAULT_VOICE_MODEL_NAME else voiceModel

    /**
     * Voice ID for [voiceModel], or null for the model's own default. Library models (Fish
     * Audio) never go without one, since theirs is a different random voice every time:
     * if none was picked (or "Any voice" was, before 1.2.3), they use the starting voice.
     */
    var voice: String?
        get() {
            val stored = if (prefs.contains(VOICE)) prefs.getString(VOICE, null) else DEFAULT_VOICE.takeIf { voiceModel == DEFAULT_VOICE_MODEL }
            return stored ?: VoiceLibrary.DEFAULT_VOICE.id.takeIf { VoiceLibrary.supports(voiceModel) }
        }
        set(value) = prefs.edit().putString(VOICE, value).remove(VOICE_NAME).apply()

    /**
     * The chosen voice's name when its ID isn't readable (library voices are 32-character
     * IDs); null for fixed-list voices, which are named from their ID (VoiceNames).
     */
    val voiceName: String?
        get() = prefs.getString(VOICE_NAME, null)
            ?: VoiceLibrary.DEFAULT_VOICE.name.takeIf { VoiceLibrary.supports(voiceModel) && voice == VoiceLibrary.DEFAULT_VOICE.id }

    /** Saves a voice picked from a voice library, with the name to show for it. */
    fun chooseLibraryVoice(id: String, name: String) {
        prefs.edit().putString(VOICE, id).putString(VOICE_NAME, name).apply()
    }

    var voiceSpeed: Double
        get() = prefs.getFloat(VOICE_SPEED, 1f).toDouble()
        set(value) = prefs.edit().putFloat(VOICE_SPEED, value.toFloat()).apply()

    /**
     * What the chosen voice model accepts, remembered when it's picked so reading doesn't
     * need to look the catalog up every time. Defaults match [DEFAULT_VOICE_MODEL].
     */
    var voiceFormats: List<String>
        get() = prefs.getString(VOICE_FORMATS, null)?.split(',')?.filter { it.isNotBlank() } ?: listOf("mp3", "pcm")
        set(value) = prefs.edit().putString(VOICE_FORMATS, value.joinToString(",")).apply()

    var voiceMaxChars: Int?
        get() = prefs.getInt(VOICE_MAX_CHARS, -1).takeIf { it > 0 }
        set(value) = prefs.edit().putInt(VOICE_MAX_CHARS, value ?: -1).apply()

    /** Allowed speed range for the chosen model; null when its speed can't be changed. */
    var voiceSpeedRange: ClosedFloatingPointRange<Double>?
        get() {
            val min = prefs.getFloat(VOICE_SPEED_MIN, -1f)
            val max = prefs.getFloat(VOICE_SPEED_MAX, -1f)
            return if (min > 0 && max > min) min.toDouble()..max.toDouble() else null
        }
        set(value) = prefs.edit()
            .putFloat(VOICE_SPEED_MIN, value?.start?.toFloat() ?: -1f)
            .putFloat(VOICE_SPEED_MAX, value?.endInclusive?.toFloat() ?: -1f)
            .apply()

    /**
     * The voice picker's language filter: an ISO code, or null for all languages. Starts on
     * the phone's language (when Fish Audio has voices in it) and then remembers the choice.
     */
    var voiceLibraryLanguage: String?
        get() = if (prefs.contains(VOICE_LIB_LANGUAGE)) {
            prefs.getString(VOICE_LIB_LANGUAGE, null)?.takeIf { it in VoiceLibrary.LANGUAGES }
        } else {
            VoiceLibrary.defaultLanguage(VoiceLibrary.phoneLanguage())
        }
        set(value) = prefs.edit().putString(VOICE_LIB_LANGUAGE, value.orEmpty()).apply()

    /** The voice picker's Female / Male filter, or null for both. */
    var voiceLibraryGender: VoiceLibrary.Gender?
        get() = prefs.getString(VOICE_LIB_GENDER, null)?.let { g -> VoiceLibrary.Gender.entries.firstOrNull { it.name == g } }
        set(value) = prefs.edit().putString(VOICE_LIB_GENDER, value?.name).apply()

    /** Saves a newly chosen voice model with everything reading needs to know about it. */
    fun chooseVoiceModel(model: OpenRouterClient.VoiceModel) {
        val edit = prefs.edit()
        if (VoiceLibrary.supports(model.id)) {
            // Library voices work across the provider's models: keep a library voice picked
            // for another of them, otherwise start on a real voice rather than a random one.
            if (!VoiceLibrary.supports(voiceModel)) {
                edit.putString(VOICE, VoiceLibrary.DEFAULT_VOICE.id).putString(VOICE_NAME, VoiceLibrary.DEFAULT_VOICE.name)
            }
        } else {
            val keepVoice = voice?.takeIf { it in model.voices }
            edit.putString(VOICE, keepVoice ?: model.voices.firstOrNull { it.equals(DEFAULT_VOICE, true) } ?: model.voices.firstOrNull())
                .remove(VOICE_NAME)
        }
        edit
            .putString(VOICE_MODEL, model.id)
            .putString(VOICE_MODEL_NAME, model.name.substringAfter(": "))
            .putString(VOICE_FORMATS, model.formats.joinToString(","))
            .putInt(VOICE_MAX_CHARS, model.maxChars ?: -1)
            .putFloat(VOICE_SPEED_MIN, model.speedRange?.start?.toFloat() ?: -1f)
            .putFloat(VOICE_SPEED_MAX, model.speedRange?.endInclusive?.toFloat() ?: -1f)
            .putFloat(VOICE_SPEED, model.speedRange?.let { voiceSpeed.coerceIn(it.start, it.endInclusive) }?.toFloat() ?: 1f)
            .apply()
    }

    /** The speed actually sent: the chosen one, kept inside what the model allows. */
    val effectiveVoiceSpeed: Double?
        get() = voiceSpeedRange?.let { voiceSpeed.coerceIn(it.start, it.endInclusive) }

    // ---- what Android has told the service (read by settings for the checklist) --------

    /** The Read aloud quick settings tile is in the person's panel (reported by the tile). */
    var tileAdded: Boolean
        get() = prefs.getBoolean(TILE_ADDED, false)
        set(value) = prefs.edit().putBoolean(TILE_ADDED, value).apply()

    // ---- updates ------------------------------------------------------------------

    /** When GitHub was last asked about a new version (ms since epoch). */
    var lastUpdateCheck: Long
        get() = prefs.getLong(LAST_UPDATE_CHECK, 0L)
        set(value) = prefs.edit().putLong(LAST_UPDATE_CHECK, value).apply()

    /** A version the person tapped "Not now" on; not offered again until a newer one appears. */
    var skippedUpdate: String?
        get() = prefs.getString(SKIPPED_UPDATE, null)
        set(value) = prefs.edit().putString(SKIPPED_UPDATE, value).apply()

    /** Lets a component react to changes made in the settings screen (e.g. the service). */
    fun listen(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.registerOnSharedPreferenceChangeListener(listener)

    fun unlisten(listener: android.content.SharedPreferences.OnSharedPreferenceChangeListener) =
        prefs.unregisterOnSharedPreferenceChangeListener(listener)

    /** The pause length that ends a recording, or null when automatic finishing is off. */
    val effectiveAutoFinishMs: Long? get() = if (autoFinish) autoFinishDelayMs else null

    companion object {
        /** The floating mic button needs Android 13+ (accessibility input channel). */
        val BUBBLE_SUPPORTED = android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU

        /**
         * HeliBoard features (the mic-key mode, its setup steps, "Return to keyboard") are
         * hidden for now (1.3.0) on phones that have the mic button. Android 12 can't show
         * the mic button, so there they stay: it's the only way to dictate. Flip to `true`
         * to bring them back everywhere.
         */
        val KEYBOARD_MODE_OFFERED = !BUBBLE_SUPPORTED

        private const val MODEL = "model"
        private const val MODEL_NAME = "model_name"
        private const val LANGUAGE = "language"
        private const val VOCABULARY = "vocabulary"
        private const val RETURN_TO_KEYBOARD = "return_to_keyboard"
        private const val TRAILING_SPACE = "trailing_space"
        private const val NUMBERS_AS_DIGITS = "numbers_as_digits"
        private const val VOICE_LIB_LANGUAGE = "voice_lib_language"
        private const val VOICE_LIB_GENDER = "voice_lib_gender"
        private const val VIBRATE = "vibrate_on_start"
        private const val AUTO_FINISH = "auto_finish"
        private const val AUTO_FINISH_DELAY = "auto_finish_delay_ms"
        private const val KEYBOARD_MODE = "keyboard_mode"
        private const val ONBOARDED = "onboarded"
        private const val BUBBLE_ENABLED = "bubble_enabled"
        private const val BUBBLE_HIDDEN = "bubble_hidden_apps"
        private const val BUBBLE_SIDE = "bubble_side"
        private const val BUBBLE_LIFT = "bubble_lift_px"
        const val READ_ALOUD_ENABLED = "read_aloud_enabled"
        private const val VOICE_MODEL = "voice_model"
        private const val VOICE = "voice"
        private const val VOICE_MODEL_NAME = "voice_model_name"
        private const val VOICE_NAME = "voice_name"
        private const val VOICE_SPEED = "voice_speed"
        private const val VOICE_FORMATS = "voice_formats"
        private const val VOICE_MAX_CHARS = "voice_max_chars"
        private const val VOICE_SPEED_MIN = "voice_speed_min"
        private const val VOICE_SPEED_MAX = "voice_speed_max"
        private const val TILE_ADDED = "tile_added"
        private const val LAST_UPDATE_CHECK = "last_update_check"
        private const val SKIPPED_UPDATE = "skipped_update"

        /** OpenRouter's name for [OpenRouterClient.DEFAULT_MODEL], without the company prefix. */
        const val DEFAULT_MODEL_NAME = "Universal-3.6 Pro"
        /** Natural, quick to start, and widely available; changeable in settings. */
        const val DEFAULT_VOICE_MODEL = "elevenlabs/eleven-v4-turbo"
        const val DEFAULT_VOICE_MODEL_NAME = "Eleven v4 Turbo"
        const val DEFAULT_VOICE = "sarah"
        /** Speeds offered (each model's own range further limits these). */
        val SPEED_CHOICES = listOf(0.8, 0.9, 1.0, 1.1, 1.2, 1.35, 1.5)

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
