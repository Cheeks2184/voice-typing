package com.voicetyping.readaloud

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import com.voicetyping.R
import com.voicetyping.ui.Fonts
import com.voicetyping.ime.WaveformView
import kotlin.math.abs
import kotlin.math.sin

/**
 * Everything Read aloud draws on screen, in accessibility overlay windows (no "draw over
 * other apps" permission needed). Styled to match the mic button's bar and card.
 *
 *  - PICKER: a light dim over the whole screen with a hint pill at the top ("Tap a message
 *    to hear it" + ✕). The next tap anywhere else picks the message under it.
 *  - HIGHLIGHT: a brief outline around the message being read, so it's clear what was picked.
 *    It can't be touched and fades on its own (the page may scroll underneath).
 *  - BAR: the player pill near the bottom: Stop, a moving level bar (or a spinner while the
 *    voice is being prepared), and Pause/Play.
 *  - CARD: a short message with two choices when something goes wrong.
 *
 * No window here is ever focusable, so the app underneath keeps its focus and keyboard.
 * Purely presentational: ReadAloudController decides what to show.
 */
@SuppressLint("ClickableViewAccessibility")
class ReadAloudOverlay(private val context: Context, private val callbacks: Callbacks) {

    interface Callbacks {
        fun onPick(x: Int, y: Int)
        fun onPickCancelled()
        fun onStop()
        fun onPauseResume()
        /** The picker or the bar/card appeared or went away (the mic button steps aside meanwhile). */
        fun onShownChanged() {}
    }

    /** Something Read aloud draws is in the way of the screen: the picker, the bar or a card. */
    val isShowing: Boolean get() = pickerAttached || panelAttached

    data class CardAction(val label: String, val run: () -> Unit)

    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun px(dp: Int) = (dp * density).toInt()
    private val main = Handler(Looper.getMainLooper())

    // ---- picker ------------------------------------------------------------------

    private val pickerRoot = FrameLayout(context).apply {
        setBackgroundColor(0x2E000000) // ~18% black: "the screen is waiting for a tap"
    }
    private val hintPill = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(R.color.panel_surface, px(24))
        elevation = px(8).toFloat()
        setPadding(px(16), px(2), px(2), px(2))
        addView(TextView(context).apply {
            typeface = Fonts.semibold(context)
            text = context.getString(R.string.read_pick_hint)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(context.getColor(R.color.panel_text))
        })
        // 48dp to touch, drawn as a 36dp circle (the inset keeps the pill slim).
        addView(roundButton(R.drawable.ic_close, R.drawable.bg_circle_surface_raised, R.color.panel_text, R.string.cancel).apply {
            background = android.graphics.drawable.InsetDrawable(context.getDrawable(R.drawable.bg_circle_surface_raised), px(6))
            setPadding(px(15), px(15), px(15), px(15))
            setOnClickListener { callbacks.onPickCancelled() }
        }, LinearLayout.LayoutParams(px(48), px(48)).apply { marginStart = px(6) })
        // Taps on the pill itself never count as picking a message.
        isClickable = true
    }

    // ---- highlight -----------------------------------------------------------------

    private val highlightView = View(context).apply {
        background = GradientDrawable().apply {
            cornerRadius = px(14).toFloat()
            setStroke(px(3), context.getColor(R.color.listen))
            setColor(0x00000000)
        }
    }

    // ---- bar -------------------------------------------------------------------------

    private val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(R.color.panel_surface, px(30))
        elevation = px(8).toFloat()
        setPadding(px(7), 0, px(7), 0)
    }
    private val barStop = roundButton(R.drawable.ic_stop, R.drawable.bg_circle_surface_raised, R.color.panel_text, R.string.read_stop)
    private val barToggle = roundButton(R.drawable.ic_pause, R.drawable.bg_circle_listen, R.color.on_listen, R.string.read_pause)
    private val barWave = WaveformView(context).apply { barColor = context.getColor(R.color.listen) }
    private val barSpinner = ProgressBar(context).apply {
        isIndeterminate = true
        indeterminateTintList = context.getColorStateList(R.color.listen)
    }
    private val barLabel = TextView(context).apply {
        typeface = Fonts.regular(context)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
        setTextColor(context.getColor(R.color.panel_text))
        maxLines = 1
        ellipsize = android.text.TextUtils.TruncateAt.END
    }

    // ---- card ------------------------------------------------------------------------

    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(R.color.panel_surface, px(20))
        elevation = px(8).toFloat()
        setPadding(px(16), px(14), px(14), px(12))
    }
    private val cardTitle = TextView(context).apply {
        typeface = Fonts.extrabold(context)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
        setTextColor(context.getColor(R.color.panel_text))
    }
    private val cardBody = TextView(context).apply {
        typeface = Fonts.regular(context)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
        setTextColor(context.getColor(R.color.panel_text_secondary))
        setPadding(0, px(4), 0, px(12))
    }
    private val cardSecondary = pill(R.drawable.bg_pill_surface_raised, R.color.panel_text)
    private val cardPrimary = pill(R.drawable.bg_pill_listen, R.color.on_listen)

    /** One window for the bar or the card (never both), one for the picker, one for the highlight. */
    private val panelRoot = FrameLayout(context)
    private val panelParams = overlayParams(touchable = true).apply { title = "Voice typing read aloud" }
    private val pickerParams = overlayParams(touchable = true).apply {
        width = ViewGroup.LayoutParams.MATCH_PARENT
        height = ViewGroup.LayoutParams.MATCH_PARENT
        title = "Voice typing message picker"
    }
    private val highlightParams = overlayParams(touchable = false).apply { title = "Voice typing highlight" }
    private val highlightRoot = FrameLayout(context).apply { addView(highlightView) }

    private var panelAttached = false
    private var pickerAttached = false
    private var highlightAttached = false

    /** Gently moving levels while the voice plays (decorative; the real audio isn't measured). */
    private var waveTick = 0
    private val waveRunnable = object : Runnable {
        override fun run() {
            waveTick++
            val t = waveTick / 6.0
            val level = (0.35 + 0.3 * sin(t) * sin(t * 0.37 + 1.3) + 0.25 * abs(sin(t * 1.9))).toFloat()
            barWave.push(level.coerceIn(0.08f, 1f))
            main.postDelayed(this, 50)
        }
    }

    init {
        pickerRoot.addView(hintPill, FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL,
        ))
        installPickGesture()

        val middle = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(px(10), 0, px(10), 0)
            addView(barSpinner, LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(10) })
            addView(barWave, LinearLayout.LayoutParams(px(64), px(30)).apply { marginEnd = px(10) })
            addView(barLabel, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        }
        bar.addView(barStop, LinearLayout.LayoutParams(px(48), px(48)))
        bar.addView(middle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        bar.addView(barToggle, LinearLayout.LayoutParams(px(48), px(48)))
        barStop.setOnClickListener { callbacks.onStop() }
        barToggle.setOnClickListener { callbacks.onPauseResume() }

        card.addView(cardTitle)
        card.addView(cardBody)
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(cardSecondary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(48)).apply { marginEnd = px(8) })
            addView(cardPrimary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(48)))
        })
    }

    // ------------------------------------------------------------------ public API

    /** Shows the dim + hint, with the pill kept clear of the status bar. */
    fun showPicker(topInsetPx: Int) {
        (hintPill.layoutParams as FrameLayout.LayoutParams).topMargin = topInsetPx + px(12)
        if (!pickerAttached) {
            wm.addView(pickerRoot, pickerParams)
            pickerAttached = true
            callbacks.onShownChanged()
        } else {
            hintPill.requestLayout()
        }
    }

    fun hidePicker() {
        if (pickerAttached) {
            try { wm.removeView(pickerRoot) } catch (_: IllegalArgumentException) {}
            pickerAttached = false
            callbacks.onShownChanged()
        }
    }

    /** Outlines the message at these screen coordinates for a moment. */
    fun flashHighlight(left: Int, top: Int, right: Int, bottom: Int) {
        val pad = px(4)
        highlightParams.x = left - pad
        highlightParams.y = top - pad
        highlightParams.width = (right - left) + 2 * pad
        highlightParams.height = (bottom - top) + 2 * pad
        highlightView.animate().cancel()
        highlightView.alpha = 1f
        if (highlightAttached) wm.updateViewLayout(highlightRoot, highlightParams) else {
            wm.addView(highlightRoot, highlightParams)
            highlightAttached = true
        }
        highlightView.animate().alpha(0f).setStartDelay(HIGHLIGHT_MS).setDuration(400).withEndAction { hideHighlight() }.start()
    }

    fun hideHighlight() {
        highlightView.animate().cancel()
        if (highlightAttached) {
            try { wm.removeView(highlightRoot) } catch (_: IllegalArgumentException) {}
            highlightAttached = false
        }
    }

    fun showPreparing(anchorTopPx: Int, screenWidth: Int) = showBar(anchorTopPx, screenWidth, preparing = true, paused = false)
    fun showPlaying(anchorTopPx: Int, screenWidth: Int) = showBar(anchorTopPx, screenWidth, preparing = false, paused = false)
    fun showPaused(anchorTopPx: Int, screenWidth: Int) = showBar(anchorTopPx, screenWidth, preparing = false, paused = true)

    fun showCard(anchorTopPx: Int, screenWidth: Int, title: String, body: String, secondary: CardAction, primary: CardAction) {
        stopWave()
        cardTitle.text = title
        cardBody.text = body
        cardBody.visibility = if (body.isEmpty()) View.GONE else View.VISIBLE
        cardSecondary.text = secondary.label
        cardSecondary.setOnClickListener { secondary.run() }
        cardPrimary.text = primary.label
        cardPrimary.setOnClickListener { primary.run() }
        setPanel(card)
        card.measure(
            View.MeasureSpec.makeMeasureSpec(panelWidth(screenWidth), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        placePanel(anchorTopPx, screenWidth, card.measuredHeight)
    }

    /** Re-places whichever of the bar or card is showing for a new keyboard edge or screen width. */
    fun reposition(anchorTopPx: Int, screenWidth: Int) {
        if (!panelAttached) return
        if (panelRoot.getChildAt(0) === card) {
            card.measure(
                View.MeasureSpec.makeMeasureSpec(panelWidth(screenWidth), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            placePanel(anchorTopPx, screenWidth, card.measuredHeight)
        } else {
            placePanel(anchorTopPx, screenWidth, px(BAR_DP))
        }
    }

    /** Removes the bar or card. */
    fun hidePanel() {
        stopWave()
        if (panelAttached) {
            try { wm.removeView(panelRoot) } catch (_: IllegalArgumentException) {}
            panelAttached = false
            callbacks.onShownChanged()
        }
    }

    fun hideAll() {
        hidePicker()
        hideHighlight()
        hidePanel()
    }

    // ------------------------------------------------------------------ internals

    private fun showBar(anchorTopPx: Int, screenWidth: Int, preparing: Boolean, paused: Boolean) {
        barSpinner.visibility = if (preparing) View.VISIBLE else View.GONE
        barWave.visibility = if (preparing) View.GONE else View.VISIBLE
        barLabel.setText(when {
            preparing -> R.string.read_preparing
            paused -> R.string.read_paused
            else -> R.string.read_playing
        })
        // Nothing to pause while the voice is still being prepared.
        barToggle.visibility = if (preparing) View.INVISIBLE else View.VISIBLE
        barToggle.setImageResource(if (paused) R.drawable.ic_play else R.drawable.ic_pause)
        barToggle.contentDescription = context.getString(if (paused) R.string.read_resume else R.string.read_pause)
        if (preparing || paused) stopWave() else startWave()
        setPanel(bar)
        placePanel(anchorTopPx, screenWidth, px(BAR_DP))
    }

    private fun startWave() {
        main.removeCallbacks(waveRunnable)
        main.post(waveRunnable)
    }

    private fun stopWave() = main.removeCallbacks(waveRunnable)

    private fun setPanel(view: View) {
        if (panelRoot.childCount != 1 || panelRoot.getChildAt(0) !== view) {
            panelRoot.removeAllViews()
            panelRoot.addView(view)
        }
    }

    /** Full width on a phone held upright; capped and centred on wide screens and in landscape. */
    private fun panelWidth(screenWidth: Int) = minOf(screenWidth - 2 * px(EDGE_DP), px(MAX_WIDTH_DP))

    private fun placePanel(anchorTopPx: Int, screenWidth: Int, heightPx: Int) {
        val width = panelWidth(screenWidth)
        val x = (screenWidth - width) / 2
        val y = (anchorTopPx - px(GAP_DP) - heightPx).coerceAtLeast(px(48))
        val moved = panelParams.width != width || panelParams.height != heightPx || panelParams.x != x || panelParams.y != y
        panelParams.width = width
        panelParams.height = heightPx
        panelParams.x = x
        panelParams.y = y
        if (panelAttached) {
            if (moved) wm.updateViewLayout(panelRoot, panelParams)
        } else {
            wm.addView(panelRoot, panelParams)
            panelAttached = true
            callbacks.onShownChanged()
        }
    }

    /**
     * A tap (not a drag) anywhere on the dim picks the message under the finger. A drag means
     * the person wants to scroll first: the picker steps away so the page is free to move,
     * and they press the button again once the message is in view.
     */
    private fun installPickGesture() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        pickerRoot.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; true }
                MotionEvent.ACTION_MOVE -> {
                    if (abs(e.rawX - downX) > slop || abs(e.rawY - downY) > slop) callbacks.onPickCancelled()
                    true
                }
                MotionEvent.ACTION_UP -> {
                    if (abs(e.rawX - downX) <= slop && abs(e.rawY - downY) <= slop) {
                        callbacks.onPick(e.rawX.toInt(), e.rawY.toInt())
                    }
                    true
                }
                else -> true
            }
        }
    }

    private fun overlayParams(touchable: Boolean) = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
            (if (touchable) 0 else WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE),
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
    }

    private fun roundButton(icon: Int, bg: Int, tint: Int, desc: Int) = ImageButton(context).apply {
        setImageResource(icon)
        background = context.getDrawable(bg)
        imageTintList = context.getColorStateList(tint)
        contentDescription = context.getString(desc)
        scaleType = android.widget.ImageView.ScaleType.CENTER_INSIDE
        setPadding(px(11), px(11), px(11), px(11))
    }

    private fun pill(bg: Int, textColor: Int) = Button(context, null, android.R.attr.borderlessButtonStyle).apply {
        typeface = Fonts.semibold(context)
        background = context.getDrawable(bg)
        setTextColor(context.getColor(textColor))
        isAllCaps = false
        stateListAnimator = null
        minWidth = px(88)
        minimumWidth = px(88)
        setPadding(px(16), 0, px(16), 0)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(context.getColor(color))
        cornerRadius = radius.toFloat()
    }

    private companion object {
        const val BAR_DP = 60
        const val EDGE_DP = 10
        /** Matches the mic button's bar and card on wide screens. */
        const val MAX_WIDTH_DP = 480
        const val GAP_DP = 8
        const val HIGHLIGHT_MS = 1_400L
    }
}
