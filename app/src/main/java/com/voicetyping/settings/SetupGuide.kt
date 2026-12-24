package com.voicetyping.settings

import android.Manifest
import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.AlertDialog
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Process
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.accessibility.AccessibilityManager
import android.view.inputmethod.InputMethodManager
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.voicetyping.R
import com.voicetyping.bubble.VoiceBubbleService
import com.voicetyping.readaloud.ReadAloudService
import com.voicetyping.ui.DialogStyle
import com.voicetyping.ui.Fonts

/**
 * The guided setup: one plain-language pop-up per thing Android needs the person to
 * switch on, each with a button that goes straight to the right Settings page.
 *
 * [Step]s are checked live against the system (never cached), so the checklist and the
 * pop-ups always reflect reality, including changes made outside the app.
 */
class SetupGuide(private val activity: Activity, private val prefs: Prefs, private val secrets: SecretStore) {

    /**
     * UNLOCK is never "pending" by itself: it's the follow-up shown when someone comes back
     * from Accessibility settings without the switch on, because Android blocked it with
     * "Restricted setting" (see [mayBeRestricted]).
     */
    enum class Step { MIC, KEY, KEYBOARD, RIVALS, ACCESSIBILITY, UNLOCK, READ_SHORTCUT }

    // ------------------------------------------------------------------ live checks

    fun micAllowed() = activity.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    fun keyboardEnabled() = activity.getSystemService(InputMethodManager::class.java)
        .enabledInputMethodList.any { it.packageName == activity.packageName }

    /** Other enabled voice keyboards; HeliBoard's mic opens the first one Android lists. */
    fun rivalVoiceApps(): List<String> = activity.getSystemService(InputMethodManager::class.java)
        .enabledInputMethodList
        .filter { imi ->
            imi.packageName != activity.packageName &&
                (0 until imi.subtypeCount).any { imi.getSubtypeAt(it).mode == "voice" }
        }
        .map { it.loadLabel(activity.packageManager).toString() }

    /** The mic button's accessibility service is on. */
    fun accessibilityOn(): Boolean = isServiceOn(activity, VoiceBubbleService::class.java)

    /** Read aloud's accessibility service is on (Android ties this to its shortcut being on). */
    fun readAloudOn(): Boolean = isServiceOn(activity, ReadAloudService::class.java)

    /**
     * An accessibility shortcut is set to the mic button's service. Pressing it switches the
     * mic button off and on, which is never what someone setting up Read aloud wants
     * (1.2.0 set things up this way).
     */
    fun shortcutOnMicButton(): Boolean = shortcutAssigned(activity, VoiceBubbleService::class.java) == true

    /**
     * Whether Android may be blocking our accessibility switch with "Restricted setting".
     *
     * Android 13+ restricts accessibility for apps installed from a file (messaging apps,
     * Files, browsers) until the person taps ⋮ → Allow restricted settings on App info.
     * Store installs are exempt. The block is recorded in the ACCESS_RESTRICTED_SETTINGS
     * app-op (MODE_ALLOWED once unlocked); the op's name isn't in the public SDK, so it's
     * read by string and any failure is treated as "maybe", which only costs one extra
     * question-style pop-up.
     */
    fun mayBeRestricted(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        val source = try {
            activity.packageManager.getInstallSourceInfo(activity.packageName).packageSource
        } catch (_: Exception) {
            PackageInstaller.PACKAGE_SOURCE_UNSPECIFIED
        }
        if (source == PackageInstaller.PACKAGE_SOURCE_STORE) return false
        return try {
            activity.getSystemService(AppOpsManager::class.java)
                .unsafeCheckOpNoThrow(OP_RESTRICTED_SETTINGS, Process.myUid(), activity.packageName) != AppOpsManager.MODE_ALLOWED
        } catch (_: Exception) {
            true
        }
    }

    /** What still needs doing, in the order the guide walks through it. */
    fun pending(): List<Step> = buildList {
        if (!micAllowed()) add(Step.MIC)
        if (!secrets.hasApiKey()) add(Step.KEY)
        // HeliBoard steps only where that mode is offered (Prefs.KEYBOARD_MODE_OFFERED).
        if (prefs.keyboardModeActive && !keyboardEnabled()) add(Step.KEYBOARD)
        if (prefs.keyboardModeActive && rivalVoiceApps().isNotEmpty()) add(Step.RIVALS)
        if (prefs.bubbleEnabled && !accessibilityOn()) add(Step.ACCESSIBILITY)
        // Read aloud's own service, switched on by its shortcut. A shortcut still set to the
        // mic button has to move over too.
        if (prefs.readAloudEnabled && (!readAloudOn() || shortcutOnMicButton())) add(Step.READ_SHORTCUT)
    }

    fun rowLabel(step: Step): String = when (step) {
        Step.MIC -> activity.getString(R.string.setup_mic_row)
        Step.KEY -> activity.getString(R.string.setup_key_row)
        Step.KEYBOARD -> activity.getString(R.string.setup_enable_row)
        Step.RIVALS -> activity.getString(R.string.setup_rivals_row, rivalVoiceApps().joinToString(", "))
        Step.ACCESSIBILITY, Step.UNLOCK -> activity.getString(R.string.setup_a11y_row)
        Step.READ_SHORTCUT -> activity.getString(
            if (readAloudOn() && shortcutOnMicButton()) R.string.setup_read_move_row else R.string.setup_read_row
        )
    }

    // ------------------------------------------------------------------ pop-ups

    /**
     * Shows the pop-up for [step]. [onAction] runs when the person taps the main button;
     * the caller uses it to remember which step is in progress (so the guide can carry on
     * by itself when they come back from Settings). [unlockFor] is the step UNLOCK helps
     * with: either accessibility switch can be blocked by "Restricted setting".
     */
    fun show(step: Step, onAction: (Step) -> Unit, onKey: () -> Unit, unlockFor: Step = Step.ACCESSIBILITY) {
        when (step) {
            Step.MIC -> dialog(
                icon = R.drawable.ic_mic,
                title = R.string.guide_mic_title,
                body = activity.getString(R.string.guide_mic_body),
                steps = emptyList(),
                action = R.string.continue_label,
            ) { onAction(step) }
            Step.KEY -> dialog(
                icon = R.drawable.ic_key,
                title = R.string.guide_key_title,
                body = activity.getString(R.string.guide_key_body),
                steps = listOf(
                    activity.getString(R.string.guide_key_step1),
                    activity.getString(R.string.guide_key_step2),
                ),
                action = R.string.add_key,
            ) { onKey() }
            Step.KEYBOARD -> dialog(
                icon = R.drawable.ic_keyboard,
                title = R.string.guide_keyboard_title,
                body = activity.getString(R.string.guide_keyboard_body),
                steps = listOf(
                    activity.getString(R.string.guide_keyboard_step1),
                    activity.getString(R.string.guide_keyboard_step2),
                    activity.getString(R.string.guide_back_step),
                ),
                action = R.string.open_settings,
            ) { onAction(step); openKeyboardList() }
            Step.RIVALS -> {
                val names = rivalVoiceApps().joinToString(", ")
                dialog(
                    icon = R.drawable.ic_keyboard,
                    title = R.string.guide_rivals_title,
                    body = activity.getString(R.string.guide_rivals_body, names),
                    steps = listOf(
                        activity.getString(R.string.guide_rivals_step1, names),
                        activity.getString(R.string.guide_back_step),
                    ),
                    action = R.string.open_settings,
                ) { onAction(step); openKeyboardList() }
            }
            Step.ACCESSIBILITY -> dialog(
                icon = R.drawable.ic_accessibility,
                title = R.string.guide_a11y_title,
                body = activity.getString(R.string.guide_a11y_body),
                steps = listOf(
                    activity.getString(R.string.guide_a11y_step1),
                    activity.getString(R.string.guide_a11y_step2),
                    activity.getString(R.string.guide_back_step),
                ),
                action = R.string.open_settings,
                footnote = R.string.guide_a11y_restricted,
                onFootnote = { show(Step.UNLOCK, onAction, onKey, Step.ACCESSIBILITY) },
            ) { onAction(step); openAccessibility(VoiceBubbleService::class.java) }
            // Android only adds "Allow restricted settings" to the ⋮ menu after the switch
            // has been blocked once, so the footnote offers a way back to try that first.
            Step.UNLOCK -> dialog(
                icon = R.drawable.ic_accessibility,
                title = R.string.guide_unlock_title,
                body = activity.getString(R.string.guide_unlock_body),
                steps = listOf(
                    activity.getString(R.string.guide_unlock_step1),
                    activity.getString(R.string.guide_unlock_step2),
                    activity.getString(R.string.guide_back_step),
                ),
                action = R.string.open_app_info,
                footnote = R.string.guide_unlock_missing,
                onFootnote = { onAction(unlockFor); openAccessibility(serviceFor(unlockFor)) },
            ) { onAction(step); openAppInfo() }
            Step.READ_SHORTCUT -> {
                // Up to two jobs on the same Settings page: take the shortcut off the mic
                // button (if 1.2.0 left it there), and turn on Read aloud's own shortcut.
                val move = shortcutOnMicButton()
                val needsOn = !readAloudOn()
                dialog(
                    icon = R.drawable.ic_speaker,
                    title = if (move) R.string.guide_read_move_title else R.string.guide_read_title,
                    body = activity.getString(if (move) R.string.guide_read_move_body else R.string.guide_read_body),
                    steps = listOfNotNull(
                        activity.getString(R.string.guide_read_step_off).takeIf { move },
                        activity.getString(R.string.guide_read_step1).takeIf { needsOn },
                        activity.getString(R.string.guide_read_step2).takeIf { needsOn },
                        activity.getString(R.string.guide_back_step),
                    ),
                    action = R.string.open_settings,
                    footnote = if (needsOn) R.string.guide_a11y_restricted else null,
                    onFootnote = { show(Step.UNLOCK, onAction, onKey, Step.READ_SHORTCUT) },
                    listen = true,
                ) { onAction(step); openAccessibility(if (move) VoiceBubbleService::class.java else ReadAloudService::class.java) }
            }
        }
    }

    /**
     * Asks for "Install unknown apps" before the first in-app update. [onOpen] runs as the
     * Settings page opens, so the caller can carry on with the update when the person returns.
     */
    fun showInstallPermission(onOpen: () -> Unit) = dialog(
        icon = R.drawable.ic_download,
        title = R.string.guide_install_title,
        body = activity.getString(R.string.guide_install_body),
        steps = listOf(
            activity.getString(R.string.guide_install_step1),
            activity.getString(R.string.guide_install_step2),
        ),
        action = R.string.open_settings,
    ) {
        onOpen()
        activity.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + activity.packageName))
        )
    }

    /**
     * One setup pop-up, in the app's style: an icon tile (amber for Read aloud, teal
     * otherwise), a bold title, a short explanation, numbered steps (outlined rings: these
     * really are a sequence), an optional tappable footnote, and Not now / the main action
     * as a filled pill. The rounded card itself comes from the dialog theme.
     */
    private fun dialog(
        icon: Int,
        title: Int,
        body: String,
        steps: List<String>,
        action: Int,
        footnote: Int? = null,
        onFootnote: (() -> Unit)? = null,
        listen: Boolean = false,
        onConfirm: () -> Unit,
    ) {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val textColor = activity.getColor(R.color.settings_text)
        val secondary = activity.getColor(R.color.settings_text_secondary)
        val accent = activity.getColor(if (listen) R.color.listen else R.color.speak)

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(24), px(24), px(4))
        }
        content.addView(ImageView(activity).apply {
            setImageResource(icon)
            imageTintList = android.content.res.ColorStateList.valueOf(accent)
            background = GradientDrawable().apply {
                cornerRadius = 13 * dp
                setColor(activity.getColor(if (listen) R.color.listen_soft else R.color.speak_soft))
            }
            setPadding(px(10), px(10), px(10), px(10))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(44), px(44)).apply { bottomMargin = px(16) })
        content.addView(TextView(activity).apply {
            setText(title)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 21f)
            typeface = Fonts.extrabold(activity)
            setLineSpacing(0f, 1.1f)
            isAccessibilityHeading = true
        })
        content.addView(TextView(activity).apply {
            text = body
            setTextColor(secondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setLineSpacing(0f, 1.25f)
            setPadding(0, px(8), 0, px(6))
        })
        steps.forEachIndexed { i, s ->
            content.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                setPadding(0, px(10), 0, 0)
                addView(TextView(activity).apply {
                    text = java.text.NumberFormat.getIntegerInstance().format(i + 1)
                    gravity = Gravity.CENTER
                    setTextColor(accent)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    typeface = Fonts.extrabold(activity)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setStroke(px(2), accent)
                    }
                }, LinearLayout.LayoutParams(px(24), px(24)).apply { marginEnd = px(12) })
                addView(TextView(activity).apply {
                    text = s
                    setTextColor(textColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
                    setLineSpacing(0f, 1.15f)
                    setPadding(0, px(2), 0, 0)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        var dialogRef: AlertDialog? = null
        if (footnote != null) {
            content.addView(TextView(activity).apply {
                setText(footnote)
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                typeface = Fonts.semibold(activity)
                setPadding(0, px(14), 0, px(4))
                isClickable = true
                isFocusable = true
                minHeight = px(48)
                gravity = Gravity.CENTER_VERTICAL
                setOnClickListener { dialogRef?.dismiss(); onFootnote?.invoke() }
            })
        }
        dialogRef = DialogStyle.show(
            AlertDialog.Builder(activity)
                .setView(android.widget.ScrollView(activity).apply { addView(content) })
                .setPositiveButton(action) { _, _ -> onConfirm() }
                .setNegativeButton(R.string.not_now, null),
            primary = true,
            listen = listen,
        )
    }

    // ------------------------------------------------------------------ deep links

    fun openKeyboardList() {
        activity.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
    }

    /** The accessibility service a setup step is about. */
    private fun serviceFor(step: Step): Class<*> =
        if (step == Step.READ_SHORTCUT) ReadAloudService::class.java else VoiceBubbleService::class.java

    /**
     * Opens Accessibility settings. The extra asks Settings to scroll to and highlight
     * [service]'s entry; Samsung's Settings ignores it, which is why the pop-up lists the
     * taps. (Opening a service's own page directly needs a system-only permission.)
     */
    fun openAccessibility(service: Class<*>) {
        val flat = ComponentName(activity, service).flattenToString()
        val intent = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            .putExtra(":settings:fragment_args_key", flat)
            .putExtra(":settings:show_fragment_args", Bundle().apply { putString(":settings:fragment_args_key", flat) })
        activity.startActivity(intent)
    }

    /** App info page, where Android 13+ hides "Allow restricted settings" in the ⋮ menu. */
    fun openAppInfo() {
        activity.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", activity.packageName, null))
        )
    }

    companion object {
        /** AppOpsManager.OPSTR_ACCESS_RESTRICTED_SETTINGS (hidden in the SDK, present since Android 13). */
        private const val OP_RESTRICTED_SETTINGS = "android:access_restricted_settings"

        /**
         * Whether [service] is assigned to an accessibility shortcut (the on-screen button,
         * the gesture, the volume-key shortcut or the quick settings shortcut), read from
         * Android's own settings. Null when Android won't let this app read them.
         */
        fun shortcutAssigned(context: Context, service: Class<*>): Boolean? {
            val ours = ComponentName(context, service)
            val names = setOf(ours.flattenToString(), ours.flattenToShortString())
            var readable = false
            for (key in SHORTCUT_KEYS) {
                val value = try {
                    Settings.Secure.getString(context.contentResolver, key)
                } catch (_: Exception) {
                    continue
                }
                readable = true
                if (value != null && value.split(':').any { it in names }) return true
            }
            return if (readable) false else null
        }

        /** Settings.Secure keys listing shortcut targets (hidden in the SDK, stable since Android 12). */
        private val SHORTCUT_KEYS = listOf(
            "accessibility_button_targets",
            "accessibility_gesture_targets",
            "accessibility_shortcut_target_service",
            "accessibility_qs_targets",
        )

        /** Whether one of Voice typing's accessibility services is switched on. */
        fun isServiceOn(context: Context, service: Class<*>): Boolean {
            val ours = ComponentName(context, service)
            return context.getSystemService(AccessibilityManager::class.java)
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo.serviceInfo.let { s -> ComponentName(s.packageName, s.name) } == ours }
        }
    }
}
