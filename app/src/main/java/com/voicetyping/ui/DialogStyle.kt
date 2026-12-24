package com.voicetyping.ui

import android.annotation.SuppressLint
import android.app.AlertDialog
import android.util.TypedValue
import android.widget.TextView
import com.voicetyping.R

/**
 * Finishes the app's pop-ups after they open. The dialog theme (Theme.VoiceTyping.Dialog)
 * gives the rounded card and colours, but Android's alert layout sets its own text
 * appearances on the title, message and buttons, which win over the theme's font, so they
 * are set here: extrabold title, readable message, semibold buttons.
 *
 * With [primary], the main button becomes a filled pill (teal, or amber when [listen], for
 * Read aloud) and "Cancel"/"Not now" turns grey, so the next step is obvious at a glance.
 */
object DialogStyle {

    fun show(builder: AlertDialog.Builder, primary: Boolean = false, listen: Boolean = false): AlertDialog =
        builder.show().also { style(it, primary, listen) }

    @SuppressLint("DiscouragedApi") // the alert title has no public ID
    fun style(dialog: AlertDialog, primary: Boolean = false, listen: Boolean = false) {
        val ctx = dialog.context
        val dp = ctx.resources.displayMetrics.density
        val titleId = ctx.resources.getIdentifier("alertTitle", "id", "android")
        if (titleId != 0) dialog.findViewById<TextView>(titleId)?.apply {
            typeface = Fonts.extrabold(ctx)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 20f)
            setTextColor(ctx.getColor(R.color.settings_text))
        }
        dialog.findViewById<TextView>(android.R.id.message)?.apply {
            typeface = Fonts.regular(ctx)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            setTextColor(ctx.getColor(R.color.settings_text_secondary))
            setLineSpacing(0f, 1.25f)
        }
        listOf(AlertDialog.BUTTON_POSITIVE, AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL).forEach { which ->
            dialog.getButton(which)?.apply {
                typeface = Fonts.semibold(ctx)
                isAllCaps = false
                setTextColor(ctx.getColor(if (listen) R.color.listen else R.color.speak))
            }
        }
        if (!primary) return
        dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.apply {
            setBackgroundResource(if (listen) R.drawable.bg_pill_listen else R.drawable.bg_pill_accent)
            setTextColor(ctx.getColor(if (listen) R.color.on_listen else R.color.on_speak))
            setPadding((20 * dp).toInt(), 0, (20 * dp).toInt(), 0)
            stateListAnimator = null
        }
        dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(ctx.getColor(R.color.settings_text_secondary))
    }
}
