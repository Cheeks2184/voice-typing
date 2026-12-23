package com.voicetyping.ime

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import android.view.View
import kotlin.math.max

/**
 * Live "you're being heard" waveform: a row of rounded bars showing the most recent
 * loudness readings, newest in the middle-right, mirrored vertically around the centre.
 *
 * Readings arrive every ~20 ms; bars are pushed at a fixed cadence (every few readings,
 * keeping the loudest) so the motion reads as calm rather than jittery.
 */
class WaveformView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    private val density = resources.displayMetrics.density
    private val barWidth = 4f * density
    private val barGap = 4f * density
    private val minBar = 4f * density

    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    private val history = FloatArray(MAX_BARS)
    private var count = 0
    private var pending = 0f
    private var pendingReadings = 0

    var barColor: Int
        get() = paint.color
        set(value) { paint.color = value; invalidate() }

    fun reset() {
        history.fill(0f)
        count = 0
        pending = 0f
        pendingReadings = 0
        invalidate()
    }

    fun push(level: Float) {
        pending = max(pending, level)
        if (++pendingReadings < READINGS_PER_BAR) return
        // Shift left and append. MAX_BARS is small, so a plain array copy is cheapest.
        System.arraycopy(history, 1, history, 0, MAX_BARS - 1)
        history[MAX_BARS - 1] = pending
        count = minOf(count + 1, MAX_BARS)
        pending = 0f
        pendingReadings = 0
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        val bars = minOf(MAX_BARS, ((width + barGap) / (barWidth + barGap)).toInt())
        if (bars <= 0) return
        val total = bars * barWidth + (bars - 1) * barGap
        var x = (width - total) / 2f
        val centreY = height / 2f
        val radius = barWidth / 2f
        for (i in MAX_BARS - bars until MAX_BARS) {
            // Ease the level so quiet speech is still visible and loud speech doesn't clip.
            val level = history[i]
            val eased = 1f - (1f - level) * (1f - level)
            val h = max(minBar, eased * height)
            canvas.drawRoundRect(x, centreY - h / 2f, x + barWidth, centreY + h / 2f, radius, radius, paint)
            x += barWidth + barGap
        }
    }

    private companion object {
        const val MAX_BARS = 32
        /** 3 readings × 20 ms = one new bar every 60 ms. */
        const val READINGS_PER_BAR = 3
    }
}
