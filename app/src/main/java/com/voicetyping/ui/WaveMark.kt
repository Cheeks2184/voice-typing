package com.voicetyping.ui

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.voicetyping.R

/**
 * The app's mark at the top of settings: eight waveform bars, five teal then three amber,
 * which is speaking (dictation) handing over to listening (Read aloud), the app's two jobs.
 *
 * [playIntro] grows the bars up from the baseline once, staggered left to right: the one
 * piece of motion on the screen, skipped when the person has turned animations off.
 * Purely decorative, so it's hidden from TalkBack.
 */
class WaveMark(context: Context) : View(context) {

    private val density = resources.displayMetrics.density
    private val speak = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.speak) }
    private val listen = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = context.getColor(R.color.listen) }
    private val rect = RectF()
    /** 0..1 growth of the intro; 1 = drawn at full height. */
    private var progress = 1f

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = (BARS.size * (BAR_DP + GAP_DP) - GAP_DP) * density
        setMeasuredDimension(w.toInt() + paddingLeft + paddingRight, (HEIGHT_DP * density).toInt() + paddingTop + paddingBottom)
    }

    override fun onDraw(canvas: Canvas) {
        val bar = BAR_DP * density
        val gap = GAP_DP * density
        val full = HEIGHT_DP * density
        val mid = paddingTop + full / 2f
        BARS.forEachIndexed { i, h ->
            // Each bar starts a little after the one before it.
            val local = ((progress * (1f + STAGGER * BARS.size)) - i * STAGGER).coerceIn(0f, 1f)
            val height = (full * h * local).coerceAtLeast(bar)
            val x = paddingLeft + i * (bar + gap)
            rect.set(x, mid - height / 2f, x + bar, mid + height / 2f)
            canvas.drawRoundRect(rect, bar / 2f, bar / 2f, if (i < SPEAK_BARS) speak else listen)
        }
    }

    fun playIntro() {
        if (!ValueAnimator.areAnimatorsEnabled()) return
        ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 700
            startDelay = 120
            interpolator = DecelerateInterpolator(1.6f)
            addUpdateListener { progress = it.animatedValue as Float; invalidate() }
            progress = 0f
            start()
        }
    }

    private companion object {
        /** Bar heights as a share of the mark's height. */
        val BARS = floatArrayOf(0.36f, 0.64f, 1f, 0.57f, 0.79f, 0.29f, 0.71f, 0.43f)
        const val SPEAK_BARS = 5
        const val BAR_DP = 4f
        const val GAP_DP = 3f
        const val HEIGHT_DP = 28f
        const val STAGGER = 0.08f
    }
}
