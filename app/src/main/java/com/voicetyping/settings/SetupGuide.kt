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
    enum class Step { MIC, KEY, KEYBOARD, RIVALS, ACCESSIBILITY, UNLOCK }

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

    fun accessibilityOn(): Boolean = isAccessibilityOn(activity)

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
        if (prefs.keyboardMode && !keyboardEnabled()) add(Step.KEYBOARD)
        if (prefs.keyboardMode && rivalVoiceApps().isNotEmpty()) add(Step.RIVALS)
        if (prefs.bubbleEnabled && !accessibilityOn()) add(Step.ACCESSIBILITY)
    }

    fun rowLabel(step: Step): String = when (step) {
        Step.MIC -> activity.getString(R.string.setup_mic_row)
        Step.KEY -> activity.getString(R.string.setup_key_row)
        Step.KEYBOARD -> activity.getString(R.string.setup_enable_row)
        Step.RIVALS -> activity.getString(R.string.setup_rivals_row, rivalVoiceApps().joinToString(", "))
        Step.ACCESSIBILITY, Step.UNLOCK -> activity.getString(R.string.setup_a11y_row)
    }

    // ------------------------------------------------------------------ pop-ups

    /**
     * Shows the pop-up for [step]. [onAction] runs when the person taps the main button;
     * the caller uses it to remember which step is in progress (so the guide can carry on
     * by itself when they come back from Settings).
     */
    fun show(step: Step, onAction: (Step) -> Unit, onKey: () -> Unit) {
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
                onFootnote = { show(Step.UNLOCK, onAction, onKey) },
            ) { onAction(step); openAccessibility() }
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
                onFootnote = { onAction(Step.ACCESSIBILITY); openAccessibility() },
            ) { onAction(step); openAppInfo() }
        }
    }

    private fun dialog(
        icon: Int,
        title: Int,
        body: String,
        steps: List<String>,
        action: Int,
        footnote: Int? = null,
        onFootnote: (() -> Unit)? = null,
        onConfirm: () -> Unit,
    ) {
        val dp = activity.resources.displayMetrics.density
        fun px(v: Int) = (v * dp).toInt()
        val textColor = activity.getColor(R.color.settings_text)
        val secondary = activity.getColor(R.color.settings_text_secondary)

        val content = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(22), px(24), px(4))
        }
        content.addView(ImageView(activity).apply {
            setImageResource(icon)
            imageTintList = activity.getColorStateList(R.color.accent)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(activity.getColor(R.color.settings_divider))
            }
            setPadding(px(10), px(10), px(10), px(10))
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(px(44), px(44)).apply { bottomMargin = px(14) })
        content.addView(TextView(activity).apply {
            setText(title)
            setTextColor(textColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 19f)
            typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
        })
        content.addView(TextView(activity).apply {
            text = body
            setTextColor(secondary)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setLineSpacing(0f, 1.15f)
            setPadding(0, px(8), 0, px(6))
        })
        steps.forEachIndexed { i, s ->
            content.addView(LinearLayout(activity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.TOP
                setPadding(0, px(6), 0, 0)
                addView(TextView(activity).apply {
                    text = (i + 1).toString()
                    gravity = Gravity.CENTER
                    setTextColor(activity.getColor(R.color.accent))
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(activity.getColor(R.color.settings_divider))
                    }
                }, LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(12) })
                addView(TextView(activity).apply {
                    text = s
                    setTextColor(textColor)
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            })
        }
        var dialogRef: AlertDialog? = null
        if (footnote != null) {
            content.addView(TextView(activity).apply {
                setText(footnote)
                setTextColor(activity.getColor(R.color.accent))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, px(16), 0, px(4))
                isClickable = true
                setOnClickListener { dialogRef?.dismiss(); onFootnote?.invoke() }
            })
        }
        dialogRef = AlertDialog.Builder(activity)
            .setView(android.widget.ScrollView(activity).apply { addView(content) })
            .setPositiveButton(action) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.not_now, null)
            .show()
    }

    // ------------------------------------------------------------------ deep links

    fun openKeyboardList() {
        activity.startActivity(Intent(Settings.ACTION_INPUT_METHOD_SETTINGS))
    }

    /**
     * Opens Accessibility settings. The extra asks Settings to scroll to and highlight
     * Voice typing; Samsung's Settings ignores it, which is why the pop-up lists the taps.
     */
    fun openAccessibility() {
        val flat = ComponentName(activity, VoiceBubbleService::class.java).flattenToString()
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

        fun isAccessibilityOn(context: Context): Boolean {
            val ours = ComponentName(context, VoiceBubbleService::class.java)
            return context.getSystemService(AccessibilityManager::class.java)
                .getEnabledAccessibilityServiceList(AccessibilityServiceInfo.FEEDBACK_ALL_MASK)
                .any { it.resolveInfo.serviceInfo.let { s -> ComponentName(s.packageName, s.name) } == ours }
        }
    }
}
