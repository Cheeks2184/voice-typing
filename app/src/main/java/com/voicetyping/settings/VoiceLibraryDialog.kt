package com.voicetyping.settings

import android.app.Activity
import android.app.AlertDialog
import com.voicetyping.ui.DialogStyle
import com.voicetyping.ui.Fonts
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.EditorInfo
import android.widget.BaseAdapter
import android.widget.EditText
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.ProgressBar
import android.widget.TextView
import com.voicetyping.R
import com.voicetyping.readaloud.VoiceLibrary
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * "Choose a voice" for voice models that take any voice from a library (Fish Audio),
 * instead of a fixed list.
 *
 * A search box over Fish Audio's own voices (the most used when empty), filter chips for
 * language and Female / Male (remembered in [Prefs]), one row per voice with its name and
 * a short description, a ▶ button that plays the library's own preview clip (free,
 * nothing is sent to OpenRouter), and "Show more" for the next page. Tapping a row picks
 * that voice; [onChosen] then saves it and plays a sample in the chosen model, the same as
 * the fixed-list picker. There's deliberately no "any voice" choice: leaving the voice
 * empty makes the model pick a different random voice every time.
 *
 * Searches run on the dialog's own threads (never queued behind an update download, and a
 * slow old search can't hold up a new one); results from an older search are ignored.
 * Previews stop when the dialog closes or the screen is left ([stopPreview], called from
 * SettingsActivity.onPause).
 */
class VoiceLibraryDialog(
    private val activity: Activity,
    private val currentVoiceId: String?,
    private val onChosen: (VoiceLibrary.Voice) -> Unit,
) {
    private sealed class Row {
        data class Voice(val voice: VoiceLibrary.Voice) : Row()
        object More : Row()
        data class Status(val text: String, val loading: Boolean, val retry: Boolean) : Row()
    }

    private val library = VoiceLibrary()
    private val io = Executors.newCachedThreadPool { Thread(it, "voice-library") }
    private val main = Handler(Looper.getMainLooper())
    private val dp = activity.resources.displayMetrics.density
    private fun px(v: Int) = (v * dp).toInt()
    private val prefs = Prefs(activity)
    private var language: String? = prefs.voiceLibraryLanguage
    private var gender: VoiceLibrary.Gender? = prefs.voiceLibraryGender
    private lateinit var filters: FlowLayout
    private lateinit var languageChip: TextView
    private val genderChips = linkedMapOf<VoiceLibrary.Gender, TextView>()

    private val rows = mutableListOf<Row>()
    private var query = ""
    private var page = 1
    /** Bumped by every new search, so late answers to an old one are dropped. */
    @Volatile private var generation = 0
    /** Fish Audio's listing only reaches this far (it reports the bound with each page). */
    private var reachable = Int.MAX_VALUE
    private var dialog: AlertDialog? = null
    private lateinit var caption: TextView
    private lateinit var list: ListView

    private var preview: MediaPlayer? = null
    private var previewingId: String? = null
    /** The preview clip is still downloading: its button shows a spinner. */
    private var previewLoading = false
    private val previewTimeout = Runnable { stopPreview() }

    private val adapter = object : BaseAdapter() {
        override fun getCount() = rows.size
        override fun getItem(position: Int) = rows[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getViewTypeCount() = 1
        override fun isEnabled(position: Int) = rows[position] !is Row.Status || (rows[position] as Row.Status).retry
        override fun getView(position: Int, convertView: View?, parent: ViewGroup?): View = rowView(rows[position])
    }

    private val debounce = Runnable { load(reset = true) }

    fun show() {
        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, px(4), 0, 0)
        }
        val search = EditText(activity).apply {
            hint = activity.getString(R.string.voice_lib_search_hint)
            setSingleLine()
            // No full-screen typing box in landscape: the results must stay visible.
            imeOptions = EditorInfo.IME_ACTION_SEARCH or EditorInfo.IME_FLAG_NO_EXTRACT_UI
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(activity.getColor(R.color.settings_text))
            setHintTextColor(activity.getColor(R.color.settings_text_secondary))
            background = GradientDrawable().apply {
                cornerRadius = px(22).toFloat()
                setColor(activity.getColor(R.color.settings_raised))
            }
            setPadding(px(18), 0, px(18), 0)
            minHeight = px(48)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: Editable?) {
                    query = s?.toString().orEmpty()
                    // Search once typing pauses, not on every letter.
                    main.removeCallbacks(debounce)
                    main.postDelayed(debounce, SEARCH_DELAY_MS)
                }
            })
            setOnEditorActionListener { _, action, _ ->
                if (action == EditorInfo.IME_ACTION_SEARCH) {
                    main.removeCallbacks(debounce)
                    load(reset = true)
                    true
                } else {
                    false
                }
            }
        }
        content.addView(search, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply {
            marginStart = px(20); marginEnd = px(20)
        })
        // The chips' 48dp touch height includes 6dp of space above and below the pill.
        filters = FlowLayout(activity).apply { setPadding(px(20), px(4), px(20), 0) }
        content.addView(filters)
        buildFilters()
        caption = TextView(activity).apply {
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            setTextColor(activity.getColor(R.color.settings_text_secondary))
            setPadding(px(20), px(6), px(20), px(4))
        }
        content.addView(caption)
        list = ListView(activity).apply {
            this.adapter = this@VoiceLibraryDialog.adapter
            divider = null
            setOnItemClickListener { _, _, position, _ ->
                when (val row = rows[position]) {
                    is Row.Voice -> choose(row.voice)
                    Row.More -> load(reset = false)
                    is Row.Status -> if (row.retry) load(reset = rows.none { it is Row.Voice })
                }
            }
        }
        // A fixed size, so the dialog doesn't jump around as results arrive: what's left of
        // the screen after the title, search box, filter chips, caption and buttons (about
        // 300dp together), at most 360dp, so it also fits a landscape phone.
        val screenHeight = activity.resources.displayMetrics.heightPixels
        val listHeight = (screenHeight - px(300)).coerceIn(px(110), px(360))
        content.addView(list, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, listHeight))

        dialog = AlertDialog.Builder(activity)
            .setTitle(R.string.voice_lib_title)
            .setView(content)
            .setNegativeButton(android.R.string.cancel, null)
            .setOnDismissListener { close() }
            .show()
        // The voice picker belongs to Read aloud: amber buttons, the app's pop-up type.
        dialog?.let { DialogStyle.style(it, listen = true) }
        // Don't open the keyboard by itself (it would cover the list), and shrink the dialog
        // rather than hide the list when it is opened.
        dialog?.window?.setSoftInputMode(
            android.view.WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN or
                android.view.WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
        )
        load(reset = true)
    }

    /** Closes it (the settings screen is going away). */
    fun dismiss() {
        dialog?.dismiss()
    }

    // ------------------------------------------------------------------ loading

    private fun load(reset: Boolean) {
        if (dialog?.isShowing != true || activity.isDestroyed) return
        val gen = if (reset) ++generation else generation
        if (reset) {
            // The clip playing may belong to a voice the new results don't include, which
            // would leave it playing with no stop button on screen.
            stopPreview()
            page = 1
            reachable = Int.MAX_VALUE
        } else {
            page++
        }
        val q = query.trim()
        val requestedPage = page
        caption.setText(if (q.isEmpty()) R.string.voice_lib_popular else R.string.voice_lib_results)
        // Keep what's shown while the next page loads; replace it for a new search.
        if (reset) rows.clear() else rows.remove(Row.More)
        rows.removeAll { it is Row.Status }
        rows += Row.Status(activity.getString(R.string.voice_lib_loading), loading = true, retry = false)
        adapter.notifyDataSetChanged()
        if (reset) list.setSelection(0)
        val lang = language
        val sex = gender
        val task = Runnable {
            if (gen != generation) return@Runnable // a newer search started before this one ran
            val result = library.search(q, requestedPage, lang, sex)
            main.post {
                if (gen != generation || dialog?.isShowing != true) return@post
                rows.removeAll { it is Row.Status }
                when {
                    result == null -> {
                        if (!reset) page-- // so "Try again" asks for the same page
                        rows += Row.Status(activity.getString(R.string.voice_lib_failed), loading = false, retry = true)
                    }
                    else -> {
                        result.reachable?.let { reachable = it }
                        val known = rows.filterIsInstance<Row.Voice>().map { it.voice.id }.toSet()
                        val fresh = result.voices.filter { it.id !in known }
                        rows += fresh.map { Row.Voice(it) }
                        // Fish Audio keeps saying "more" past what it will actually return.
                        val more = result.hasMore && fresh.isNotEmpty() && requestedPage * VoiceLibrary.PAGE_SIZE < reachable
                        when {
                            rows.none { it is Row.Voice } ->
                                rows += Row.Status(activity.getString(R.string.voice_lib_empty), loading = false, retry = false)
                            more -> rows += Row.More
                        }
                    }
                }
                adapter.notifyDataSetChanged()
            }
        }
        try {
            io.execute(task)
        } catch (_: RejectedExecutionException) {
            // Closing: nothing to show it in.
        }
    }

    // ------------------------------------------------------------------ filters

    /**
     * Language chip (opens a list), then Female and Male filter chips: tap one to show only
     * those voices, tap it again for both. (No separate "All" chip, so the row fits on one
     * line on narrow phones.) The chips are made once and updated in place, so a screen
     * reader keeps its place on the chip that was tapped.
     */
    private fun buildFilters() {
        languageChip = filterChip().apply { setOnClickListener { pickLanguage() } }
        filters.addView(languageChip)
        for (g in VoiceLibrary.Gender.entries) {
            val chip = filterChip().apply {
                setOnClickListener {
                    gender = if (gender == g) null else g
                    prefs.voiceLibraryGender = gender
                    updateFilters()
                    load(reset = true)
                }
            }
            genderChips[g] = chip
            filters.addView(chip)
        }
        updateFilters()
    }

    private fun updateFilters() {
        val langName = language?.let(::languageName) ?: activity.getString(R.string.voice_lib_language_all)
        languageChip.text = activity.getString(R.string.voice_lib_language_chip, langName)
        languageChip.contentDescription = activity.getString(R.string.voice_lib_language_desc, langName)
        for ((g, chip) in genderChips) {
            val on = gender == g
            val name = activity.getString(if (g == VoiceLibrary.Gender.FEMALE) R.string.voice_lib_female else R.string.voice_lib_male)
            chip.text = if (on) activity.getString(R.string.voice_lib_filter_checked, name) else name
            chip.contentDescription = activity.getString(R.string.voice_lib_only, name)
            chip.stateDescription = activity.getString(if (on) R.string.state_on else R.string.state_off)
            chip.isSelected = on
            chip.setTextColor(activity.getColor(if (on) R.color.on_listen else R.color.settings_text))
            chip.typeface = if (on) Fonts.semibold(activity) else Fonts.regular(activity)
            chip.background = chipBackground(on)
        }
    }

    /** "All languages", the phone's language, then the rest by name. */
    private fun pickLanguage() {
        val phone = VoiceLibrary.phoneLanguage()
        val codes = listOf<String?>(null) + VoiceLibrary.LANGUAGES.sortedWith(
            compareBy<String>({ it != phone }, { languageName(it).lowercase(Locale.getDefault()) })
        )
        val names = codes.map { it?.let(::languageName) ?: activity.getString(R.string.voice_lib_language_all) }
        AlertDialog.Builder(activity)
            .setTitle(R.string.voice_lib_language_title)
            .setSingleChoiceItems(names.toTypedArray(), codes.indexOf(language).coerceAtLeast(0)) { d, which ->
                d.dismiss()
                if (codes[which] == language) return@setSingleChoiceItems
                language = codes[which]
                prefs.voiceLibraryLanguage = language
                updateFilters()
                load(reset = true)
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    /** A one-line pill: 36dp to see, 48dp to touch (the background is inset top and bottom). */
    private fun filterChip() = TextView(activity).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
        setTextColor(activity.getColor(R.color.settings_text))
        background = chipBackground(false)
        setPadding(px(14), 0, px(14), 0)
        minHeight = px(48)
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
        gravity = Gravity.CENTER
    }

    private fun chipBackground(selected: Boolean) = InsetDrawable(
        activity.getDrawable(if (selected) R.drawable.bg_pill_listen else R.drawable.bg_filter_chip),
        0, px(6), 0, px(6),
    )

    private fun languageName(code: String): String =
        Locale.forLanguageTag(code).getDisplayLanguage(Locale.getDefault())
            .ifEmpty { code }
            .replaceFirstChar { it.titlecase(Locale.getDefault()) }

    private fun choose(voice: VoiceLibrary.Voice) {
        dialog?.dismiss()
        onChosen(voice)
    }

    private fun close() {
        generation++
        main.removeCallbacks(debounce)
        stopPreview()
        io.shutdownNow()
    }

    // ------------------------------------------------------------------ previews

    private fun togglePreview(voice: VoiceLibrary.Voice) {
        val wasThis = previewingId == voice.id
        stopPreview()
        if (wasThis) return
        val url = voice.previewUrl ?: return
        previewingId = voice.id
        previewLoading = true
        adapter.notifyDataSetChanged()
        // A clip that won't arrive shouldn't leave a spinner forever.
        main.postDelayed(previewTimeout, PREVIEW_TIMEOUT_MS)
        preview = MediaPlayer().apply {
            setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                    .build()
            )
            setOnPreparedListener {
                main.removeCallbacks(previewTimeout)
                previewLoading = false
                adapter.notifyDataSetChanged()
                it.start()
            }
            setOnCompletionListener { stopPreview() }
            setOnErrorListener { _, what, extra ->
                Log.w(TAG, "Preview failed $what/$extra")
                stopPreview()
                true
            }
            try {
                setDataSource(url)
                prepareAsync() // streams; the clip starts as soon as enough has arrived
            } catch (e: Exception) {
                Log.w(TAG, "Preview failed", e)
                main.post { stopPreview() }
            }
        }
    }

    /** Stops a preview clip, if one is playing or loading. */
    fun stopPreview() {
        main.removeCallbacks(previewTimeout)
        preview?.release()
        preview = null
        previewLoading = false
        if (previewingId != null) {
            previewingId = null
            adapter.notifyDataSetChanged()
        }
    }

    // ------------------------------------------------------------------ rows

    private fun rowView(row: Row): View = when (row) {
        is Row.Voice -> voiceRow(
            name = row.voice.name,
            // Repeating the chosen language or gender on every row is noise.
            detail = VoiceLibrary.describe(
                row.voice,
                showLanguages = language == null,
                skipTags = setOfNotNull(gender?.tag),
                languageName = ::languageName,
            ),
            selected = row.voice.id == currentVoiceId,
            voice = row.voice,
        )
        Row.More -> TextView(activity).apply {
            setText(R.string.voice_lib_more)
            setTextColor(activity.getColor(R.color.listen))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Fonts.semibold(activity)
            gravity = Gravity.CENTER_VERTICAL
            minHeight = px(52)
            setPadding(px(20), 0, px(20), 0)
        }
        is Row.Status -> LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(56)
            setPadding(px(20), px(8), px(20), px(8))
            if (row.loading) {
                addView(ProgressBar(activity).apply {
                    isIndeterminate = true
                    indeterminateTintList = activity.getColorStateList(R.color.listen)
                }, LinearLayout.LayoutParams(px(20), px(20)).apply { marginEnd = px(12) })
            }
            addView(TextView(activity).apply {
                text = row.text
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTextColor(activity.getColor(if (row.retry) R.color.listen else R.color.settings_text_secondary))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
    }

    /**
     * Preview button (or a blank of the same size), name over description, and a check
     * when chosen. Screen readers get the row as one item ("Sarah, Female · Young…,
     * chosen") plus the separately labelled preview button.
     */
    private fun voiceRow(name: String, detail: String, selected: Boolean, voice: VoiceLibrary.Voice): View =
        LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = px(60)
            // 16dp + the button's 4dp inset lines the circle up with the search box's edge.
            setPadding(px(16), px(4), px(20), px(4))
            if (selected) {
                val accent = activity.getColor(R.color.listen)
                setBackgroundColor((accent and 0x00FFFFFF) or 0x24000000)
            }
            contentDescription = if (detail.isEmpty()) name else "$name, $detail"
            if (selected) stateDescription = activity.getString(R.string.voice_lib_selected)
            addView(previewButton(name, voice), LinearLayout.LayoutParams(px(48), px(48)).apply { marginEnd = px(8) })
            addView(LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                addView(TextView(activity).apply {
                    text = name
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setTextColor(activity.getColor(R.color.settings_text))
                    maxLines = 1
                    ellipsize = android.text.TextUtils.TruncateAt.END
                })
                if (detail.isNotEmpty()) {
                    addView(TextView(activity).apply {
                        text = detail
                        setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
                        setTextColor(activity.getColor(R.color.settings_text_secondary))
                        maxLines = 1
                        ellipsize = android.text.TextUtils.TruncateAt.END
                        setPadding(0, px(2), 0, 0)
                    })
                }
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(activity).apply {
                text = if (selected) "✓" else ""
                setTextColor(activity.getColor(R.color.listen))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 18f)
                gravity = Gravity.CENTER
                minWidth = px(24)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(8) })
        }

    /** ▶ / ■ in a 40dp circle (48dp to touch), with a spinner while the clip downloads. */
    private fun previewButton(name: String, voice: VoiceLibrary.Voice): View {
        val active = voice.id == previewingId
        val loading = active && previewLoading
        val frame = android.widget.FrameLayout(activity)
        frame.visibility = if (voice.previewUrl != null) View.VISIBLE else View.INVISIBLE
        frame.addView(ImageButton(activity).apply {
            setImageResource(if (active) R.drawable.ic_stop else R.drawable.ic_play)
            imageTintList = activity.getColorStateList(if (active) R.color.on_listen else R.color.listen)
            background = InsetDrawable(GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activity.getColor(if (active) R.color.listen else R.color.settings_raised))
            }, px(4))
            scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
            setPadding(px(15), px(15), px(15), px(15))
            imageAlpha = if (loading) 0 else 255
            contentDescription = when {
                loading -> activity.getString(R.string.voice_lib_loading_preview)
                active -> activity.getString(R.string.voice_lib_stop_preview)
                else -> activity.getString(R.string.voice_lib_preview, name)
            }
            // Not focusable, so the ListView row itself stays tappable around it.
            isFocusable = false
            setOnClickListener { togglePreview(voice) }
        }, android.widget.FrameLayout.LayoutParams(px(48), px(48)))
        if (loading) {
            frame.addView(ProgressBar(activity).apply {
                isIndeterminate = true
                indeterminateTintList = activity.getColorStateList(R.color.on_listen)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }, android.widget.FrameLayout.LayoutParams(px(22), px(22), Gravity.CENTER))
        }
        return frame
    }

    private companion object {
        const val TAG = "VoiceTypingVoices"
        const val SEARCH_DELAY_MS = 450L
        const val PREVIEW_TIMEOUT_MS = 12_000L
    }
}
