package com.voicetyping.settings

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import com.voicetyping.R
import com.voicetyping.net.OpenRouterClient
import java.util.concurrent.Executors

/**
 * The app's only screen (opened from the app drawer, or from the panel when something
 * needs fixing). Layout follows the approved mockup: a setup checklist that disappears
 * once everything is ready, then key/model/language, vocabulary chips, and toggles.
 *
 * Built in code rather than XML because almost every row is the same "title + value"
 * or "title + switch" shape; the helpers at the bottom keep that consistent.
 */
class SettingsActivity : Activity() {

    private lateinit var prefs: Prefs
    private lateinit var secrets: SecretStore
    private val client = OpenRouterClient()
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    private lateinit var content: LinearLayout
    private lateinit var setupCard: LinearLayout
    private lateinit var keyValue: TextView
    private lateinit var modelValue: TextView
    private lateinit var languageValue: TextView
    private lateinit var chips: FlowLayout
    private lateinit var autoDelayRow: View
    private lateinit var autoDelayValue: TextView

    private lateinit var guide: SetupGuide
    /** The setup step the person was sent to Settings for; checked when they come back. */
    private var awaiting: SetupGuide.Step? = null
    private lateinit var hiddenRow: View
    private lateinit var hiddenValue: TextView

    /** Result of the last key check, so the row doesn't flicker on every resume. */
    private var keyStatus: OpenRouterClient.KeyCheck? = null

    private val dp get() = resources.displayMetrics.density

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        prefs = Prefs(this)
        secrets = SecretStore(this)
        guide = SetupGuide(this, prefs, secrets)
        awaiting = savedInstanceState?.getString(STATE_AWAITING)?.let { SetupGuide.Step.valueOf(it) }
        buildUi()
        if (intent.getBooleanExtra(EXTRA_REQUEST_MIC, false)) requestMic()
        secrets.getApiKey()?.let { checkKey(it) }
    }

    override fun onResume() {
        super.onResume()
        refreshSetup()
        if (!prefs.onboarded) {
            // First launch: start the guided setup right away.
            prefs.onboarded = true
            guide.pending().firstOrNull()?.let { openGuide(it) }
        } else {
            continueGuide()
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        awaiting?.let { outState.putString(STATE_AWAITING, it.name) }
    }

    /**
     * "Setup continues automatically": if the person just finished the step they were
     * sent off to do, open the next pop-up straight away. If they came back without
     * finishing it, stay quiet; the checklist row is still there.
     */
    private fun continueGuide() {
        val was = awaiting ?: return
        val pending = guide.pending()
        // Back from Accessibility settings and the switch still isn't on: the usual reason
        // for a file-installed app is Android's "Restricted setting" block, so offer the
        // unlock steps right away instead of leaving the person stuck.
        if (was == SetupGuide.Step.ACCESSIBILITY && was in pending) {
            awaiting = null
            if (guide.mayBeRestricted()) openGuide(SetupGuide.Step.UNLOCK)
            return
        }
        if (was in pending) return
        awaiting = null
        // Back from App info: carry on to Accessibility settings if it still needs doing.
        pending.firstOrNull()?.let { openGuide(it) }
    }

    private fun openGuide(step: SetupGuide.Step) {
        guide.show(
            step,
            onAction = { s ->
                awaiting = s
                if (s == SetupGuide.Step.MIC) requestMic()
            },
            onKey = { awaiting = SetupGuide.Step.KEY; editKey() },
        )
    }

    override fun onDestroy() {
        io.shutdownNow()
        super.onDestroy()
    }

    // ------------------------------------------------------------------ layout

    private fun buildUi() {
        val scroll = ScrollView(this).apply {
            setBackgroundColor(getColor(R.color.settings_bg))
            isFillViewport = true
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(16), px(16), px(24))
        }
        scroll.addView(content)
        setContentView(scroll)

        // Edge-to-edge (Android 15+): keep content clear of the status and navigation bars.
        scroll.setOnApplyWindowInsetsListener { v, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            insets
        }

        content.addView(TextView(this).apply {
            text = getString(R.string.app_name)
            setTextColor(getColor(R.color.settings_text))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(px(4), px(8), px(4), px(16))
        })

        setupCard = card().also { content.addView(it) }

        content.addView(sectionLabel(getString(R.string.section_modes)))
        card().also { group ->
            // The mic button only exists on Android 13+; on Android 12 the row is left out
            // entirely rather than offering a switch that can never work.
            if (Prefs.BUBBLE_SUPPORTED) {
                switchRow(group, getString(R.string.pref_bubble), getString(R.string.pref_bubble_hint), prefs.bubbleEnabled) { on ->
                    prefs.bubbleEnabled = on
                    refreshSetup()
                    if (on && !guide.accessibilityOn()) openGuide(SetupGuide.Step.ACCESSIBILITY)
                }
            }
            hiddenValue = valueRow(group, getString(R.string.pref_hidden_apps)) { manageHiddenApps() }
            hiddenRow = hiddenValue.parent as View
            switchRow(group, getString(R.string.pref_keyboard_mode), getString(R.string.pref_keyboard_mode_hint), prefs.keyboardMode) { on ->
                prefs.keyboardMode = on
                refreshSetup()
                if (on && !guide.keyboardEnabled()) openGuide(SetupGuide.Step.KEYBOARD)
            }
            content.addView(group)
        }

        card().also { group ->
            keyValue = valueRow(group, getString(R.string.pref_key)) { editKey() }
            modelValue = valueRow(group, getString(R.string.pref_model)) { pickModel() }
            languageValue = valueRow(group, getString(R.string.pref_language)) { pickLanguage() }
            content.addView(group)
        }

        card().also { group ->
            val header = rowContainer(clickable = false)
            header.addView(title(getString(R.string.pref_vocabulary)), weighted())
            header.addView(secondary(getString(R.string.pref_vocabulary_hint)))
            group.addView(header)
            chips = FlowLayout(this).apply { setPadding(px(16), 0, px(16), px(14)) }
            group.addView(chips)
            content.addView(group)
        }

        card().also { group ->
            switchRow(group, getString(R.string.pref_return), null, prefs.returnToKeyboard) { prefs.returnToKeyboard = it }
            switchRow(group, getString(R.string.pref_space), null, prefs.trailingSpace) { prefs.trailingSpace = it }
            switchRow(group, getString(R.string.pref_vibrate), null, prefs.vibrateOnStart) { prefs.vibrateOnStart = it }
            switchRow(group, getString(R.string.pref_auto_finish), getString(R.string.pref_auto_finish_hint), prefs.autoFinish) {
                prefs.autoFinish = it
                autoDelayRow.visibility = if (it) View.VISIBLE else View.GONE
            }
            autoDelayValue = valueRow(group, getString(R.string.pref_auto_delay)) { pickDelay() }
            autoDelayRow = autoDelayValue.parent as View
            autoDelayRow.visibility = if (prefs.autoFinish) View.VISIBLE else View.GONE
            content.addView(group)
        }

        content.addView(secondary(getString(R.string.privacy_note)).apply {
            setPadding(px(6), px(4), px(6), 0)
            textSize = 12f
        })

        refreshValues()
    }

    private fun refreshValues() {
        keyValue.text = when {
            !secrets.hasApiKey() -> getString(R.string.key_missing)
            keyStatus == null -> getString(R.string.key_checking)
            keyStatus == OpenRouterClient.KeyCheck.VALID -> getString(R.string.key_ok)
            keyStatus == OpenRouterClient.KeyCheck.REJECTED -> getString(R.string.key_rejected)
            else -> getString(R.string.key_unchecked)
        }
        keyValue.setTextColor(getColor(when (keyStatus) {
            OpenRouterClient.KeyCheck.VALID -> R.color.positive
            OpenRouterClient.KeyCheck.REJECTED -> R.color.warning
            else -> R.color.settings_text_secondary
        }.takeIf { secrets.hasApiKey() } ?: R.color.warning))
        modelValue.text = prefs.model
        languageValue.text = Prefs.languageLabel(prefs.language)
        autoDelayValue.text = delayLabel(prefs.autoFinishDelayMs)
        rebuildChips()
        refreshHiddenApps()
    }

    /** The checklist at the top: one row per pending step, each opening its pop-up. Hidden when done. */
    private fun refreshSetup() {
        setupCard.removeAllViews()
        val pending = guide.pending()
        if (pending.isNotEmpty()) {
            setupCard.addView(secondary(getString(R.string.setup_header)).apply {
                setPadding(px(16), px(14), px(16), px(4))
            })
        }
        pending.forEach { step ->
            val action = getString(when (step) {
                SetupGuide.Step.MIC, SetupGuide.Step.ACCESSIBILITY, SetupGuide.Step.UNLOCK -> R.string.allow
                SetupGuide.Step.KEY -> R.string.add
                SetupGuide.Step.KEYBOARD -> R.string.turn_on
                SetupGuide.Step.RIVALS -> R.string.fix
            })
            actionRow(setupCard, guide.rowLabel(step), action) { openGuide(step) }
        }
        setupCard.visibility = if (pending.isEmpty()) View.GONE else View.VISIBLE
        refreshValues()
    }

    private fun refreshHiddenApps() {
        val hidden = prefs.bubbleHiddenApps
        hiddenRow.visibility = if (prefs.bubbleEnabled && hidden.isNotEmpty()) View.VISIBLE else View.GONE
        hiddenValue.text = hidden.map { appLabel(it) }.sorted().joinToString(", ")
    }

    private fun manageHiddenApps() {
        val hidden = prefs.bubbleHiddenApps.toList().sortedBy { appLabel(it).lowercase() }
        if (hidden.isEmpty()) return
        val keepHidden = BooleanArray(hidden.size) { true }
        AlertDialog.Builder(this)
            .setTitle(R.string.hidden_apps_title)
            .setMultiChoiceItems(hidden.map { appLabel(it) }.toTypedArray(), BooleanArray(hidden.size)) { _, which, checked ->
                keepHidden[which] = !checked
            }
            .setPositiveButton(R.string.save) { _, _ ->
                prefs.bubbleHiddenApps = hidden.filterIndexed { i, _ -> keepHidden[i] }.toSet()
                refreshHiddenApps()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun appLabel(pkg: String): String = try {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (_: PackageManager.NameNotFoundException) {
        pkg
    }

    private fun rebuildChips() {
        chips.removeAllViews()
        prefs.vocabulary.forEach { word ->
            chips.addView(chip(word, add = false) { confirmRemoveWord(word) })
        }
        chips.addView(chip(getString(R.string.vocab_add), add = true) { addWords() })
    }

    // ------------------------------------------------------------------ actions

    private fun editKey() {
        val input = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            hint = "sk-or-…"
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.key_dialog_title)
            .setMessage(R.string.key_dialog_body)
            .setView(padded(input))
            .setPositiveButton(R.string.save) { _, _ ->
                val value = input.text.toString().trim()
                if (value.isNotEmpty()) {
                    secrets.setApiKey(value)
                    keyStatus = null
                    refreshSetup()
                    checkKey(value)
                    continueGuide()
                }
            }
            .apply {
                if (secrets.hasApiKey()) {
                    setNeutralButton(R.string.remove) { _, _ ->
                        secrets.clearApiKey(); keyStatus = null; refreshSetup()
                    }
                } else {
                    setNeutralButton(R.string.get_key) { _, _ ->
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://openrouter.ai/keys")))
                    }
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun checkKey(key: String) {
        io.execute {
            val result = client.checkKey(key)
            main.post {
                if (isDestroyed) return@post
                keyStatus = result
                refreshValues()
            }
        }
    }

    private fun pickModel() {
        modelValue.text = getString(R.string.loading)
        io.execute {
            val models = try { client.listSpeechModels() } catch (e: Exception) { null }
            main.post {
                if (isDestroyed) return@post
                modelValue.text = prefs.model
                showModelDialog(models)
            }
        }
    }

    private fun showModelDialog(models: List<OpenRouterClient.SpeechModel>?) {
        val list = models.orEmpty()
        val labels = list.map { m ->
            val line = "${m.name}\n${m.id}"
            SpannableString(line).apply {
                val start = m.name.length + 1
                setSpan(RelativeSizeSpan(0.8f), start, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(getColor(R.color.settings_text_secondary)), start, line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        } + SpannableString(getString(R.string.model_type_own))
        val current = list.indexOfFirst { it.id == prefs.model }
        AlertDialog.Builder(this)
            .setTitle(if (models == null) getString(R.string.model_list_failed) else getString(R.string.pref_model))
            .setSingleChoiceItems(labels.toTypedArray<CharSequence>(), current) { dialog, which ->
                dialog.dismiss()
                if (which < list.size) {
                    prefs.model = list[which].id
                    refreshValues()
                } else {
                    typeModel()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun typeModel() {
        val input = EditText(this).apply {
            setText(prefs.model)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSingleLine = true
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.model_type_own)
            .setView(padded(input))
            .setPositiveButton(R.string.save) { _, _ ->
                input.text.toString().trim().takeIf { it.isNotEmpty() }?.let { prefs.model = it; refreshValues() }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickLanguage() {
        val current = Prefs.LANGUAGES.indexOfFirst { it.first == prefs.language }.coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_language)
            .setSingleChoiceItems(Prefs.LANGUAGES.map { it.second }.toTypedArray(), current) { dialog, which ->
                prefs.language = Prefs.LANGUAGES[which].first
                refreshValues()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun pickDelay() {
        val choices = Prefs.AUTO_FINISH_CHOICES_MS
        val current = choices.indexOf(prefs.autoFinishDelayMs).coerceAtLeast(0)
        AlertDialog.Builder(this)
            .setTitle(R.string.pref_auto_delay)
            .setSingleChoiceItems(choices.map { delayLabel(it) }.toTypedArray(), current) { dialog, which ->
                prefs.autoFinishDelayMs = choices[which]
                refreshValues()
                dialog.dismiss()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun addWords() {
        val input = EditText(this).apply {
            hint = getString(R.string.vocab_add_hint)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.vocab_add_title)
            .setMessage(R.string.vocab_add_body)
            .setView(padded(input))
            .setPositiveButton(R.string.add) { _, _ ->
                val existing = prefs.vocabulary
                val added = input.text.split(',', '\n')
                    .map { it.trim().take(MAX_TERM_LENGTH) }
                    .filter { it.isNotEmpty() && existing.none { e -> e.equals(it, ignoreCase = true) } }
                    .distinctBy { it.lowercase() }
                if (added.isNotEmpty()) {
                    prefs.vocabulary = existing + added
                    rebuildChips()
                }
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun confirmRemoveWord(word: String) {
        AlertDialog.Builder(this)
            .setMessage(getString(R.string.vocab_remove, word))
            .setPositiveButton(R.string.remove) { _, _ ->
                prefs.vocabulary = prefs.vocabulary.filterNot { it == word }
                rebuildChips()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun requestMic() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) return
        if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO) &&
            getSharedPreferences("state", MODE_PRIVATE).getBoolean("mic_asked", false)
        ) {
            // Android won't show the prompt again after repeated "Don't allow":
            // send the person to the app's permission page instead.
            Toast.makeText(this, R.string.mic_open_settings_toast, Toast.LENGTH_LONG).show()
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
            return
        }
        getSharedPreferences("state", MODE_PRIVATE).edit().putBoolean("mic_asked", true).apply()
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MIC)
    }

    @Deprecated("Platform Activity callback")
    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == REQUEST_MIC) {
            refreshSetup()
            continueGuide()
        }
    }

    // ------------------------------------------------------------------ view helpers

    private fun px(v: Int) = (v * dp).toInt()

    private fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundResource(R.drawable.bg_card)
        clipToOutline = true
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { bottomMargin = px(12) }
    }

    private fun rowContainer(clickable: Boolean) = LinearLayout(this).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        minimumHeight = px(52)
        setPadding(px(16), px(10), px(16), px(10))
        if (clickable) {
            setBackgroundResource(R.drawable.bg_row)
            isClickable = true
            isFocusable = true
        }
    }

    private fun sectionLabel(text: String) = secondary(text).apply {
        textSize = 13f
        setPadding(px(6), px(4), px(6), px(8))
    }

    private fun weighted() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun title(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(getColor(R.color.settings_text))
        textSize = 15f
    }

    private fun secondary(text: String) = TextView(this).apply {
        this.text = text
        setTextColor(getColor(R.color.settings_text_secondary))
        textSize = 13f
    }

    /** "Title ........ value ›" row; returns the value view so callers can update it. */
    private fun valueRow(group: LinearLayout, label: String, onClick: () -> Unit): TextView {
        val row = rowContainer(clickable = true)
        row.addView(title(label), weighted())
        val value = secondary("").apply {
            gravity = Gravity.END
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.MIDDLE
            maxWidth = (resources.displayMetrics.widthPixels * 0.5f).toInt()
            setPadding(px(12), 0, 0, 0)
        }
        row.addView(value)
        row.addView(secondary(" ›"))
        row.setOnClickListener { onClick() }
        group.addView(row)
        return value
    }

    private fun switchRow(group: LinearLayout, label: String, hint: String?, checked: Boolean, onChange: (Boolean) -> Unit) {
        val row = rowContainer(clickable = true)
        val texts = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            addView(title(label))
            if (hint != null) addView(secondary(hint).apply { textSize = 12f; setPadding(0, px(2), 0, 0) })
        }
        row.addView(texts, weighted())
        val toggle = Switch(this).apply {
            isChecked = checked
            setPadding(px(12), 0, 0, 0)
            setOnCheckedChangeListener { _, isOn -> onChange(isOn) }
            contentDescription = label
        }
        row.addView(toggle)
        row.setOnClickListener { toggle.toggle() }
        group.addView(row)
    }

    private fun actionRow(group: LinearLayout, label: String, action: String, onClick: () -> Unit) {
        val row = rowContainer(clickable = true)
        row.addView(title(label).apply { textSize = 14f }, weighted())
        row.addView(TextView(this).apply {
            text = action
            setTextColor(getColor(R.color.accent))
            textSize = 14f
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            setPadding(px(12), 0, 0, 0)
        })
        row.setOnClickListener { onClick() }
        group.addView(row)
    }

    private fun chip(text: String, add: Boolean, onClick: () -> Unit) = TextView(this).apply {
        this.text = text
        textSize = 13f
        setTextColor(getColor(if (add) R.color.settings_text_secondary else R.color.settings_text))
        setBackgroundResource(if (add) R.drawable.bg_chip_add else R.drawable.bg_chip)
        setPadding(px(12), px(7), px(12), px(7))
        minHeight = px(36)
        gravity = Gravity.CENTER
        contentDescription = if (add) text else getString(R.string.vocab_remove, text)
        setOnClickListener { onClick() }
    }

    private fun padded(view: View) = FrameLayout(this).apply {
        setPadding(px(24), px(8), px(24), 0)
        addView(view)
    }

    private fun delayLabel(ms: Long): String =
        getString(R.string.delay_seconds, if (ms % 1000 == 0L) (ms / 1000).toString() else "%.1f".format(ms / 1000.0))

    companion object {
        const val EXTRA_REQUEST_MIC = "request_mic"
        private const val REQUEST_MIC = 1
        private const val STATE_AWAITING = "awaiting_step"
        /** OpenRouter rejects vocabulary terms longer than 100 characters. */
        private const val MAX_TERM_LENGTH = 100
    }
}
