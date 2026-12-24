package com.voicetyping.ui

import android.content.Context
import android.graphics.Typeface
import com.voicetyping.R

/**
 * The app's typeface, Atkinson Hyperlegible Next (res/font), in the three weights the
 * design uses. The settings theme already sets it as the default font, but the overlays
 * drawn over other apps (mic button, recording bar, Read aloud) run in a service context
 * without that theme, and bold text needs the real 600/800 cut rather than fake bolding.
 *
 * Type scale (sp): 32 display (the app name), 20 headings and pop-up titles, 16–17 row
 * titles, 14–15 body and values, 13 hints.
 */
object Fonts {
    fun regular(context: Context): Typeface = context.resources.getFont(R.font.ahn_regular)

    /** Row titles that need emphasis, buttons, values the person acts on. */
    fun semibold(context: Context): Typeface = context.resources.getFont(R.font.ahn_semibold)

    /** The app name, section headings and pop-up titles. */
    fun extrabold(context: Context): Typeface = context.resources.getFont(R.font.ahn_extrabold)
}
