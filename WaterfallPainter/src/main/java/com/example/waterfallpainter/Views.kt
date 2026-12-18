package com.example.waterfallpainter

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.MotionEvent
import android.view.View
import java.util.ArrayDeque

/** Shows the source image (rendered text) or lets you draw one with a finger. */
class DrawView(ctx: Context) : View(ctx) {
    var bmp: Bitmap = Bitmap.createBitmap(240, Synth.SPEC_H, Bitmap.Config.ARGB_8888)
        private set
    var editable = false
    private val pen = Paint(Paint.ANTI_ALIAS_FLAG)
    private val frame = Paint()
    private val dst = RectF()
    private var lx = 0f
    private var ly = 0f

    init {
        pen.color = Color.WHITE
        pen.style = Paint.Style.STROKE
        pen.strokeCap = Paint.Cap.ROUND
        pen.strokeJoin = Paint.Join.ROUND
        frame.color = Color.rgb(60, 60, 70)
        frame.style = Paint.Style.STROKE
        bmp.eraseColor(Color.BLACK)
    }

    fun show(b: Bitmap, edit: Boolean) {
        bmp = b
        editable = edit
        invalidate()
    }

    fun blank(w: Int, h: Int) {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        b.eraseColor(Color.BLACK)
        pen.strokeWidth = maxOf(w, h) / 36f
        show(b, true)
    }

    fun clear() {
        blank(bmp.width, bmp.height)
    }

    private fun fit() {
        val s = minOf(width.toFloat() / bmp.width, height.toFloat() / bmp.height)
        val w = bmp.width * s
        val h = bmp.height * s
        dst.set((width - w) / 2f, (height - h) / 2f, (width + w) / 2f, (height + h) / 2f)
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(8, 8, 10))
        fit()
        c.drawBitmap(bmp, null, dst, null)
        c.drawRect(dst, frame)
    }

    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!editable) return false
        fit()
        val x = (e.x - dst.left) / dst.width() * bmp.width
        val y = (e.y - dst.top) / dst.height() * bmp.height
        val cv = Canvas(bmp)
        when (e.action) {
            MotionEvent.ACTION_DOWN -> {
                parent.requestDisallowInterceptTouchEvent(true)
                cv.drawPoint(x, y, pen)
            }
            MotionEvent.ACTION_MOVE -> cv.drawLine(lx, ly, x, y, pen)
        }
        lx = x
        ly = y
        invalidate()
        return true
    }
}

/** Live microphone waterfall, to check what the painted audio actually looks like. */
class SpecView(ctx: Context) : View(ctx) {
    companion object {
        const val BINS = 96
    }

    var waterfall = false
    private val histMax = 160
    private val hist = ArrayDeque<FloatArray>()
    private var bmp: Bitmap? = null
    private val dst = RectF()
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        txt.color = Color.LTGRAY
        txt.textSize = 11f * resources.displayMetrics.scaledDensity
    }

    fun push(bins: FloatArray) {
        hist.addFirst(bins)
        while (hist.size > histMax) hist.removeLast()
        val w = if (waterfall) BINS else histMax
        val h = if (waterfall) histMax else BINS
        val px = IntArray(w * h) { Color.rgb(8, 8, 10) }
        var i = 0
        for (f in hist) {
            for (k in 0 until BINS) {
                val c = Heat.color(f[k])
                if (waterfall) px[i * w + k] = c else px[(BINS - 1 - k) * w + (histMax - 1 - i)] = c
            }
            i++
        }
        var b = bmp
        if (b == null || b.width != w || b.height != h) {
            b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
            bmp = b
        }
        b.setPixels(px, 0, w, 0, 0, w, h)
        invalidate()
    }

    fun clear() {
        hist.clear()
        bmp = null
        invalidate()
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(8, 8, 10))
        val b = bmp
        if (b == null) {
            c.drawText("Tap Listen, then Play. Hold the speaker near the mic.", 12f, height / 2f, txt)
            return
        }
        dst.set(0f, 0f, width.toFloat(), height.toFloat())
        c.drawBitmap(b, null, dst, null)
    }
}
