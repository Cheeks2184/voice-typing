package com.voicetyping.bubble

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
import com.voicetyping.dictation.Prompts
import com.voicetyping.ime.WaveformView
import kotlin.math.abs

/**
 * Draws the floating mic button and its expanded forms in an accessibility overlay
 * window (TYPE_ACCESSIBILITY_OVERLAY: no "draw over other apps" permission needed).
 *
 * Three looks, one window:
 *  - BUTTON: a 48dp round mic, draggable, sitting just above the keyboard.
 *  - BAR:    a full-width pill above the keyboard (listening / writing it down).
 *  - CARD:   a short message with two choices (problems, held recordings, hide-in-app).
 *
 * The window is never focusable, so the keyboard and the text field keep focus the
 * whole time. Only the visible shape takes touches; everything around it passes through.
 *
 * Purely presentational: VoiceBubbleService decides what to show and where.
 */
@SuppressLint("ClickableViewAccessibility")
class BubbleOverlay(private val context: Context, private val callbacks: Callbacks) {

    interface Callbacks {
        fun onButtonTap()
        fun onButtonLongPress()
        /** Drag finished: [side] is LEFT/RIGHT, [liftPx] is the gap above the keyboard. */
        fun onButtonMoved(side: Side, liftPx: Int)
        fun onCancel()
        fun onDone()
    }

    enum class Side { LEFT, RIGHT }
    enum class Mode { HIDDEN, BUTTON, BAR, CARD }

    data class CardAction(val label: String, val icon: Int?, val run: () -> Unit)

    private val wm = context.getSystemService(WindowManager::class.java)
    private val density = context.resources.displayMetrics.density
    private fun px(dp: Int) = (dp * density).toInt()
    private val main = Handler(Looper.getMainLooper())

    var mode = Mode.HIDDEN
        private set

    // ---- views -------------------------------------------------------------------

    private val root = FrameLayout(context)

    private val button = ImageButton(context).apply {
        setImageResource(R.drawable.ic_mic)
        imageTintList = context.getColorStateList(R.color.on_accent)
        background = context.getDrawable(R.drawable.bg_circle_accent)
        elevation = px(6).toFloat()
        contentDescription = context.getString(R.string.bubble_desc)
        layoutParams = FrameLayout.LayoutParams(px(BUTTON_DP), px(BUTTON_DP))
    }

    private val bar = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = rounded(R.color.panel_surface, px(30))
        elevation = px(8).toFloat()
        setPadding(px(7), 0, px(7), 0)
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, px(BAR_DP))
    }
    private val barCancel = roundButton(R.drawable.ic_close, R.drawable.bg_circle_surface_raised, R.color.panel_text, R.string.cancel)
    private val barDone = roundButton(R.drawable.ic_check, R.drawable.bg_circle_accent, R.color.on_accent, R.string.done)
    private val barDot = View(context).apply { background = context.getDrawable(R.drawable.bg_rec_dot) }
    private val barWave = WaveformView(context).apply { barColor = context.getColor(R.color.accent) }
    private val barTimer = text(13f, R.color.panel_text_secondary).apply { fontFeatureSettings = "tnum" }
    private val barSpinner = ProgressBar(context).apply {
        isIndeterminate = true
        indeterminateTintList = context.getColorStateList(R.color.accent)
    }
    private val barWorking = text(14f, R.color.panel_text).apply { text = context.getString(R.string.working_title) }
    private val barMiddle = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(px(10), 0, px(10), 0)
    }

    private val card = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = rounded(R.color.panel_surface, px(20))
        elevation = px(8).toFloat()
        setPadding(px(16), px(14), px(14), px(12))
        layoutParams = FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }
    private val cardTitle = text(16f, R.color.panel_text).apply { typeface = Fonts.extrabold(context) }
    private val cardBody = text(14f, R.color.panel_text_secondary).apply { setPadding(0, px(4), 0, px(12)) }
    private val cardSecondary = pill(R.drawable.bg_pill_surface_raised, R.color.panel_text)
    private val cardPrimary = pill(R.drawable.bg_pill_accent, R.color.on_accent)

    init {
        barMiddle.addView(barDot, LinearLayout.LayoutParams(px(7), px(7)).apply { marginEnd = px(8) })
        barMiddle.addView(barWave, LinearLayout.LayoutParams(0, px(30), 1f))
        barMiddle.addView(barSpinner, LinearLayout.LayoutParams(px(22), px(22)).apply { marginEnd = px(10) })
        barMiddle.addView(barWorking, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        barMiddle.addView(barTimer, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = px(8) })
        bar.addView(barCancel, LinearLayout.LayoutParams(px(48), px(48)))
        bar.addView(barMiddle, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f))
        bar.addView(barDone, LinearLayout.LayoutParams(px(48), px(48)))
        barCancel.setOnClickListener { callbacks.onCancel() }
        barDone.setOnClickListener { callbacks.onDone() }

        card.addView(cardTitle)
        card.addView(cardBody)
        card.addView(LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.END
            addView(cardSecondary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(48)).apply { marginEnd = px(8) })
            addView(cardPrimary, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, px(48)))
        })

        installButtonGestures()
    }

    private val params = WindowManager.LayoutParams(
        ViewGroup.LayoutParams.WRAP_CONTENT,
        ViewGroup.LayoutParams.WRAP_CONTENT,
        WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
        WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
            WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
            WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
        PixelFormat.TRANSLUCENT,
    ).apply {
        gravity = Gravity.TOP or Gravity.START
        title = "Voice typing mic button"
    }
    private var attached = false

    // ---- public API ----------------------------------------------------------------

    /**
     * Shows the round button with its bottom edge [liftPx] above [anchorTopPx] (the
     * keyboard's top edge, in screen coordinates), against the chosen [side].
     */
    fun showButton(anchorTopPx: Int, side: Side, liftPx: Int, screenWidth: Int) {
        setContent(button, Mode.BUTTON)
        params.width = px(BUTTON_DP)
        params.height = px(BUTTON_DP)
        params.x = if (side == Side.LEFT) px(EDGE_DP) else screenWidth - px(BUTTON_DP) - px(EDGE_DP)
        params.y = (anchorTopPx - liftPx - px(BUTTON_DP)).coerceAtLeast(px(48))
        apply()
    }

    fun showListening(anchorTopPx: Int, screenWidth: Int) {
        if (mode != Mode.BAR || barWave.visibility != View.VISIBLE) barWave.reset()
        setContent(bar, Mode.BAR)
        barDot.visibility = View.VISIBLE
        barWave.visibility = View.VISIBLE
        barTimer.visibility = View.VISIBLE
        barTimer.text = Prompts.formatDuration(0)
        barSpinner.visibility = View.GONE
        barWorking.visibility = View.GONE
        barDone.visibility = View.VISIBLE
        placeWide(anchorTopPx, screenWidth, px(BAR_DP))
    }

    fun updateListening(level: Float, elapsedMs: Long) {
        if (mode != Mode.BAR) return
        barWave.push(level)
        val shown = Prompts.formatDuration(elapsedMs)
        if (barTimer.text != shown) barTimer.text = shown
    }

    fun showWorking(anchorTopPx: Int, screenWidth: Int) {
        setContent(bar, Mode.BAR)
        barDot.visibility = View.GONE
        barWave.visibility = View.GONE
        barTimer.visibility = View.GONE
        barSpinner.visibility = View.VISIBLE
        barWorking.visibility = View.VISIBLE
        barDone.visibility = View.INVISIBLE
        placeWide(anchorTopPx, screenWidth, px(BAR_DP))
    }

    fun showCard(anchorTopPx: Int, screenWidth: Int, title: String, body: String, secondary: CardAction, primary: CardAction) {
        cardTitle.text = title
        cardBody.text = body
        cardBody.visibility = if (body.isEmpty()) View.GONE else View.VISIBLE
        bindPill(cardSecondary, secondary)
        bindPill(cardPrimary, primary)
        setContent(card, Mode.CARD)
        // Measure to know the height before placing it above the keyboard.
        card.measure(
            View.MeasureSpec.makeMeasureSpec(wideWidth(screenWidth), View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        placeWide(anchorTopPx, screenWidth, card.measuredHeight)
    }

    fun hide() {
        if (attached) {
            try { wm.removeView(root) } catch (_: IllegalArgumentException) {}
            attached = false
            applied = null
        }
        mode = Mode.HIDDEN
    }

    // ---- internals -----------------------------------------------------------------

    /** Full width on a phone held upright; capped and centred on wide screens and in landscape. */
    private fun wideWidth(screenWidth: Int) = minOf(screenWidth - 2 * px(EDGE_DP), px(MAX_WIDTH_DP))

    private fun placeWide(anchorTopPx: Int, screenWidth: Int, heightPx: Int) {
        params.width = wideWidth(screenWidth)
        params.height = heightPx
        params.x = (screenWidth - params.width) / 2
        params.y = (anchorTopPx - px(GAP_DP) - heightPx).coerceAtLeast(px(48))
        apply()
    }

    private fun setContent(view: View, newMode: Mode) {
        if (root.childCount != 1 || root.getChildAt(0) !== view) {
            root.removeAllViews()
            root.addView(view)
        }
        mode = newMode
    }

    /** Last geometry handed to the window manager (x, y, width, height). */
    private var applied: List<Int>? = null

    /**
     * Pushes the window geometry, skipping no-op updates. Every real update makes Android
     * report a window change, which makes the service redraw; skipping identical ones keeps
     * that from ever turning into a loop.
     */
    private fun apply() {
        val geometry = listOf(params.x, params.y, params.width, params.height)
        if (attached) {
            if (geometry == applied) return
            wm.updateViewLayout(root, params)
        } else {
            wm.addView(root, params)
            attached = true
        }
        applied = geometry
    }

    /**
     * Tap → start dictating. Long-press → "hide in this app". Drag → move it; on release
     * it snaps to the nearest side and remembers how high above the keyboard it sits.
     */
    private fun installButtonGestures() {
        val slop = ViewConfiguration.get(context).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startX = 0
        var startY = 0
        var dragging = false
        var longPressed = false
        val longPress = Runnable {
            if (!dragging) {
                longPressed = true
                button.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
                callbacks.onButtonLongPress()
            }
        }

        button.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY
                    startX = params.x; startY = params.y
                    dragging = false; longPressed = false
                    main.postDelayed(longPress, ViewConfiguration.getLongPressTimeout().toLong())
                    button.isPressed = true
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && (abs(dx) > slop || abs(dy) > slop) && !longPressed) {
                        dragging = true
                        main.removeCallbacks(longPress)
                        button.isPressed = false
                    }
                    if (dragging) {
                        params.x = (startX + dx).toInt()
                        params.y = (startY + dy).toInt().coerceAtLeast(px(48))
                        if (attached) {
                            wm.updateViewLayout(root, params)
                            applied = listOf(params.x, params.y, params.width, params.height)
                        }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(longPress)
                    button.isPressed = false
                    if (dragging) {
                        val screenWidth = context.resources.displayMetrics.widthPixels
                        val side = if (params.x + px(BUTTON_DP) / 2 < screenWidth / 2) Side.LEFT else Side.RIGHT
                        callbacks.onButtonMoved(side, params.y + px(BUTTON_DP))
                    } else if (!longPressed && e.actionMasked == MotionEvent.ACTION_UP) {
                        button.performClick()
                        callbacks.onButtonTap()
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun bindPill(button: Button, action: CardAction) {
        button.text = action.label
        button.setCompoundDrawablesRelativeWithIntrinsicBounds(action.icon ?: 0, 0, 0, 0)
        button.setOnClickListener { action.run() }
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
        compoundDrawableTintList = context.getColorStateList(textColor)
        compoundDrawablePadding = px(6)
        isAllCaps = false
        stateListAnimator = null
        minWidth = px(88)
        minimumWidth = px(88)
        setPadding(px(16), 0, px(16), 0)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
    }

    private fun text(sp: Float, color: Int) = TextView(context).apply {
        typeface = Fonts.regular(context)
        setTextSize(TypedValue.COMPLEX_UNIT_SP, sp)
        setTextColor(context.getColor(color))
    }

    private fun rounded(color: Int, radius: Int) = GradientDrawable().apply {
        setColor(context.getColor(color))
        cornerRadius = radius.toFloat()
    }

    companion object {
        const val BUTTON_DP = 48
        const val BAR_DP = 60
        /** Margin from the screen edges. */
        const val EDGE_DP = 10
        /** Widest the bar and cards get (tablets, landscape). Read aloud's panel matches. */
        const val MAX_WIDTH_DP = 480
        /** Gap between the bar/card and the keyboard. */
        const val GAP_DP = 8
        /** Default gap between the round button and the keyboard. */
        const val DEFAULT_LIFT_DP = 10
    }
}
