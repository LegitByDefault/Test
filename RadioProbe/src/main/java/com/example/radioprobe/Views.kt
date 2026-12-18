package com.example.radioprobe

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Shader
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.View
import java.util.ArrayDeque

/** Scrolling waterfall: newest row on top, one column per frequency bin / device. */
class WaterfallView(
    ctx: Context,
    private val title: String,
    private val cols: Int,
    private val lo: Float,
    private val hi: Float
) : View(ctx) {
    private val rowsMax = 100
    private val bg = Color.rgb(16, 16, 20)
    private val bmp = Bitmap.createBitmap(cols, rowsMax, Bitmap.Config.ARGB_8888)
    private val hist = ArrayDeque<IntArray>()
    private val bmpPaint = Paint()
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val src = Rect(0, 0, cols, rowsMax)
    private val dst = RectF()

    var ticks: List<Pair<Float, String>> = emptyList()
        set(v) { field = v; invalidate() }
    var status: String = ""
        set(v) { field = v; invalidate() }

    init {
        bmp.eraseColor(bg)
        txt.color = Color.WHITE
        txt.textSize = 10f * resources.displayMetrics.scaledDensity
    }

    private fun color(v: Float): Int {
        if (v.isNaN()) return bg
        val t = ((v - lo) / (hi - lo)).coerceIn(0f, 1f)
        fun c(x: Float) = (x.coerceIn(0f, 1f) * 255).toInt()
        return when {
            t < 0.25f -> Color.rgb(0, 0, c(0.2f + t / 0.25f * 0.8f))
            t < 0.5f -> Color.rgb(0, c((t - 0.25f) / 0.25f), 255)
            t < 0.75f -> Color.rgb(c((t - 0.5f) / 0.25f), 255, c(1f - (t - 0.5f) / 0.25f))
            else -> Color.rgb(255, c(1f - (t - 0.75f) / 0.25f), 0)
        }
    }

    fun push(levels: FloatArray) {
        val row = IntArray(cols) { i -> color(if (i < levels.size) levels[i] else Float.NaN) }
        hist.addFirst(row)
        while (hist.size > rowsMax) hist.removeLast()
        var y = 0
        for (r in hist) {
            bmp.setPixels(r, 0, cols, 0, y, cols, 1)
            y++
        }
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        val th = txt.textSize * 1.6f
        c.drawColor(Color.BLACK)
        dst.set(0f, th, width.toFloat(), height - th)
        c.drawBitmap(bmp, src, dst, bmpPaint)
        txt.textAlign = Paint.Align.LEFT
        c.drawText(title, 4f, th * 0.75f, txt)
        txt.textAlign = Paint.Align.RIGHT
        c.drawText(status, width - 4f, th * 0.75f, txt)
        txt.textAlign = Paint.Align.CENTER
        for ((f, s) in ticks) c.drawText(s, (f * width).coerceIn(txt.textSize * 2, width - txt.textSize * 2), height - th * 0.25f, txt)
    }
}

/** Two-line scope of uplink data rate (proxy for transmit activity). */
class TxScope(ctx: Context) : View(ctx) {
    private val n = 120
    private val cell = FloatArray(n)
    private val wifi = FloatArray(n)
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    var status: String = ""
        set(v) { field = v; invalidate() }

    init {
        line.style = Paint.Style.STROKE
        line.strokeWidth = 3f
        txt.textSize = 10f * resources.displayMetrics.scaledDensity
    }

    fun push(cellKBs: Float, wifiKBs: Float) {
        System.arraycopy(cell, 1, cell, 0, n - 1)
        System.arraycopy(wifi, 1, wifi, 0, n - 1)
        cell[n - 1] = cellKBs
        wifi[n - 1] = wifiKBs
        invalidate()
    }

    private fun draw(c: Canvas, d: FloatArray, color: Int, top: Float, bottom: Float, max: Float) {
        path.reset()
        for (i in 0 until n) {
            val x = i * width.toFloat() / (n - 1)
            val y = bottom - (d[i] / max).coerceIn(0f, 1f) * (bottom - top)
            if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        line.color = color
        c.drawPath(path, line)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.BLACK)
        val th = txt.textSize * 1.6f
        val max = (maxOf(cell.max(), wifi.max(), 1f)) * 1.1f
        draw(c, cell, Color.rgb(80, 255, 80), th, height - 4f, max)
        draw(c, wifi, Color.rgb(80, 200, 255), th, height - 4f, max)
        txt.textAlign = Paint.Align.LEFT
        txt.color = Color.rgb(80, 255, 80)
        c.drawText("CELL TX ${"%.1f".format(cell[n - 1])} KB/s", 4f, th * 0.75f, txt)
        txt.color = Color.rgb(80, 200, 255)
        c.drawText("WI-FI TX ${"%.1f".format(wifi[n - 1])} KB/s", width * 0.38f, th * 0.75f, txt)
        txt.color = Color.WHITE
        txt.textAlign = Paint.Align.RIGHT
        c.drawText(status, width - 4f, height - 8f, txt)
    }
}

/** Fixed legend: heat-map colors and TX line colors. */
class LegendView(ctx: Context) : View(ctx) {
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val bar = Paint()
    private val rect = RectF()

    init {
        txt.textSize = 10f * resources.displayMetrics.scaledDensity
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(24, 24, 28))
        val th = txt.textSize
        val pad = 8f
        val barTop = th * 1.4f
        val barH = th * 0.9f
        bar.shader = LinearGradient(
            pad, 0f, width - pad, 0f,
            intArrayOf(Color.rgb(0, 0, 51), Color.rgb(0, 0, 255), Color.rgb(0, 255, 255), Color.rgb(255, 255, 0), Color.rgb(255, 0, 0)),
            floatArrayOf(0f, 0.25f, 0.5f, 0.75f, 1f), Shader.TileMode.CLAMP
        )
        txt.color = Color.WHITE
        txt.textAlign = Paint.Align.LEFT
        c.drawText("RX waterfalls: newest on top. Black = nothing heard", pad, th, txt)
        rect.set(pad, barTop, width - pad, barTop + barH)
        c.drawRect(rect, bar)
        val y = barTop + barH + th * 1.1f
        c.drawText("weak", pad, y, txt)
        txt.textAlign = Paint.Align.RIGHT
        c.drawText("strong", width - pad, y, txt)
        txt.textAlign = Paint.Align.LEFT
        val y2 = y + th * 1.4f
        txt.color = Color.rgb(80, 255, 80)
        c.drawText("\u2501 green = cellular TX", pad, y2, txt)
        txt.color = Color.rgb(80, 200, 255)
        c.drawText("\u2501 blue = Wi-Fi TX", width * 0.55f, y2, txt)
    }
}
