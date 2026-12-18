package com.example.coverageplanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.util.LruCache
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import java.util.concurrent.Executors
import kotlin.math.PI
import kotlin.math.atan
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sinh
import kotlin.math.sqrt
import kotlin.math.tan

fun worldX(lon: Double, z: Double) = (lon + 180) / 360 * 256 * 2.0.pow(z)

fun worldY(lat: Double, z: Double): Double {
    val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
    return (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * 256 * 2.0.pow(z)
}

fun lonOf(wx: Double, z: Double) = wx / (256 * 2.0.pow(z)) * 360 - 180

fun latOf(wy: Double, z: Double): Double {
    val n = PI - 2 * PI * wy / (256 * 2.0.pow(z))
    return Math.toDegrees(atan(sinh(n)))
}

class MapView(ctx: Context, private val dem: Dem) : View(ctx) {
    companion object {
        const val OZ = 11
        private val tintE = floatArrayOf(0f, 300f, 800f, 1500f, 2500f, 4000f)
        private val tintC = arrayOf(
            intArrayOf(70, 125, 75), intArrayOf(95, 145, 80), intArrayOf(170, 170, 100),
            intArrayOf(150, 115, 85), intArrayOf(210, 205, 200), intArrayOf(255, 255, 255)
        )
    }

    var cLat = 61.6
    var cLon = -149.4
    var zoom = 9.0
    var a: DoubleArray? = null
    var b: DoubleArray? = null
    var onTap: ((Double, Double) -> Unit)? = null

    private var overlay: Bitmap? = null
    private var ovX = 0.0
    private var ovY = 0.0
    private val tiles = LruCache<Long, Bitmap>(90)
    private val pending = HashSet<Long>()
    private val failedAt = HashMap<Long, Long>()
    private val pool = Executors.newFixedThreadPool(3)
    private val dst = RectF()
    private val paint = Paint()
    private val ovPaint = Paint()
    private val line = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dot = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grid = Paint()

    init {
        ovPaint.alpha = 150
        line.color = Color.WHITE
        line.strokeWidth = 4f
        line.style = Paint.Style.STROKE
        txt.color = Color.WHITE
        txt.textSize = 14f * resources.displayMetrics.scaledDensity
        txt.textAlign = Paint.Align.CENTER
        grid.color = Color.rgb(30, 30, 36)
        grid.style = Paint.Style.STROKE
    }

    fun setOverlay(bmp: Bitmap?, x: Double, y: Double) {
        overlay = bmp
        ovX = x
        ovY = y
        postInvalidate()
    }

    // ---------- terrain tiles ----------
    private fun tint(e: Float): IntArray {
        if (e <= 0f) return intArrayOf(45, 85, 125)
        var i = 0
        while (i < tintE.size - 2 && e > tintE[i + 1]) i++
        val t = ((e - tintE[i]) / (tintE[i + 1] - tintE[i])).coerceIn(0f, 1f)
        return IntArray(3) { (tintC[i][it] + (tintC[i + 1][it] - tintC[i][it]) * t).toInt() }
    }

    private fun render(z: Int, y: Int, e: FloatArray): Bitmap {
        val n = 1 shl z
        val lat = latOf((y + 0.5) * 256.0, z.toDouble())
        val mpp = 156543.03392 * cos(Math.toRadians(lat)) / n
        val out = IntArray(65536)
        val sinAlt = sqrt(0.5)
        val cosAlt = sqrt(0.5)
        val sinAz = -sqrt(0.5)   // light from the north-west
        val cosAz = sqrt(0.5)
        fun at(i: Int, j: Int) = e[j.coerceIn(0, 255) * 256 + i.coerceIn(0, 255)]
        for (j in 0 until 256) {
            for (i in 0 until 256) {
                val dx = ((at(i + 1, j - 1) + 2 * at(i + 1, j) + at(i + 1, j + 1)) -
                    (at(i - 1, j - 1) + 2 * at(i - 1, j) + at(i - 1, j + 1))) / (8 * mpp)
                val dyRow = ((at(i - 1, j + 1) + 2 * at(i, j + 1) + at(i + 1, j + 1)) -
                    (at(i - 1, j - 1) + 2 * at(i, j - 1) + at(i + 1, j - 1))) / (8 * mpp)
                val dn = -dyRow
                val hs = (sinAlt - dx * sinAz * cosAlt - dn * cosAz * cosAlt) / sqrt(1 + dx * dx + dn * dn)
                val f = (hs / 0.707f).coerceIn(0.3, 1.5).toFloat()
                val c = tint(e[j * 256 + i])
                out[j * 256 + i] = Color.rgb(
                    (c[0] * f).toInt().coerceIn(0, 255),
                    (c[1] * f).toInt().coerceIn(0, 255),
                    (c[2] * f).toInt().coerceIn(0, 255)
                )
            }
        }
        val bmp = Bitmap.createBitmap(256, 256, Bitmap.Config.RGB_565)
        bmp.setPixels(out, 0, 256, 0, 0, 256, 256)
        return bmp
    }

    private fun shaded(z: Int, x: Int, y: Int): Bitmap? {
        val k = (z.toLong() shl 50) or (x.toLong() shl 25) or y.toLong()
        tiles.get(k)?.let { return it }
        val now = System.currentTimeMillis()
        synchronized(pending) {
            val f = failedAt[k]
            if (f != null && now - f < 15000) return null
            if (!pending.add(k)) return null
        }
        pool.execute {
            val e = dem.tile(z, x, y, true)
            if (e != null) tiles.put(k, render(z, y, e)) else synchronized(pending) { failedAt[k] = System.currentTimeMillis() }
            synchronized(pending) { pending.remove(k) }
            postInvalidate()
        }
        return null
    }

    // ---------- drawing ----------
    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(16, 16, 20))
        val tz = zoom.roundToInt().coerceIn(5, 12)
        val sc = 2.0.pow(zoom - tz).toFloat()
        val cx = worldX(cLon, tz.toDouble())
        val cy = worldY(cLat, tz.toDouble())
        val hw = width / 2.0 / sc
        val hh = height / 2.0 / sc
        val nT = 1 shl tz
        val x0 = floor((cx - hw) / 256).toInt()
        val x1 = floor((cx + hw) / 256).toInt()
        val y0 = floor((cy - hh) / 256).toInt()
        val y1 = floor((cy + hh) / 256).toInt()
        for (ty in y0..y1) {
            if (ty < 0 || ty >= nT) continue
            for (tx in x0..x1) {
                val txw = ((tx % nT) + nT) % nT
                val l = ((tx * 256 - cx) * sc + width / 2.0).toFloat()
                val t = ((ty * 256 - cy) * sc + height / 2.0).toFloat()
                dst.set(l, t, l + 256 * sc + 1, t + 256 * sc + 1)
                val bmp = shaded(tz, txw, ty)
                if (bmp != null) c.drawBitmap(bmp, null, dst, paint) else c.drawRect(dst, grid)
            }
        }
        overlay?.let {
            val s = 2.0.pow(zoom - OZ)
            val l = ((ovX - worldX(cLon, OZ.toDouble())) * s + width / 2.0).toFloat()
            val t = ((ovY - worldY(cLat, OZ.toDouble())) * s + height / 2.0).toFloat()
            dst.set(l, t, l + (it.width * s).toFloat(), t + (it.height * s).toFloat())
            c.drawBitmap(it, null, dst, ovPaint)
        }
        val pa = a
        val pb = b
        if (pa != null && pb != null) {
            val ax = sx(pa[1]); val ay = sy(pa[0]); val bx = sx(pb[1]); val by = sy(pb[0])
            c.drawLine(ax, ay, bx, by, line)
        }
        marker(c, pa, "A", Color.rgb(40, 180, 70))
        marker(c, pb, "B", Color.rgb(210, 50, 50))
    }

    private fun sx(lon: Double) = (worldX(lon, zoom) - worldX(cLon, zoom) + width / 2.0).toFloat()
    private fun sy(lat: Double) = (worldY(lat, zoom) - worldY(cLat, zoom) + height / 2.0).toFloat()

    private fun marker(c: Canvas, p: DoubleArray?, label: String, color: Int) {
        if (p == null) return
        val x = sx(p[1])
        val y = sy(p[0])
        dot.color = Color.WHITE
        c.drawCircle(x, y, 20f, dot)
        dot.color = color
        c.drawCircle(x, y, 17f, dot)
        c.drawText(label, x, y + txt.textSize * 0.35f, txt)
    }

    // ---------- gestures ----------
    private val scaler = ScaleGestureDetector(ctx, object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
        override fun onScale(d: ScaleGestureDetector): Boolean {
            zoom = (zoom + log2(d.scaleFactor.toDouble())).coerceIn(5.0, 13.0)
            invalidate()
            return true
        }
    })

    private val detector = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent) = true

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            val wx = worldX(cLon, zoom) + dx
            val wy = worldY(cLat, zoom) + dy
            cLon = lonOf(wx, zoom)
            cLat = latOf(wy, zoom).coerceIn(-80.0, 80.0)
            invalidate()
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            val wx = worldX(cLon, zoom) + (e.x - width / 2.0)
            val wy = worldY(cLat, zoom) + (e.y - height / 2.0)
            onTap?.invoke(latOf(wy, zoom), lonOf(wx, zoom))
            return true
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        scaler.onTouchEvent(e)
        if (!scaler.isInProgress) detector.onTouchEvent(e)
        return true
    }
}

/** Side view of the path: terrain, straight line between antennas, first Fresnel zone, blocking point. */
class ProfileView(ctx: Context) : View(ctx) {
    var res: PathResult? = null
        set(v) {
            field = v
            invalidate()
        }

    private val ground = Paint(Paint.ANTI_ALIAS_FLAG)
    private val fres = Paint(Paint.ANTI_ALIAS_FLAG)
    private val los = Paint(Paint.ANTI_ALIAS_FLAG)
    private val txt = Paint(Paint.ANTI_ALIAS_FLAG)
    private val red = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()

    init {
        ground.color = Color.rgb(120, 95, 70)
        fres.color = Color.argb(70, 80, 160, 255)
        los.color = Color.WHITE
        los.style = Paint.Style.STROKE
        los.strokeWidth = 3f
        red.color = Color.RED
        txt.color = Color.LTGRAY
        txt.textSize = 10f * resources.displayMetrics.scaledDensity
    }

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(12, 12, 16))
        val r = res
        if (r == null) {
            txt.textAlign = Paint.Align.CENTER
            c.drawText("Tap the map to place A and B, then Analyze path", width / 2f, height / 2f, txt)
            return
        }
        val n = r.d.size
        var lo = Double.MAX_VALUE
        var hi = -Double.MAX_VALUE
        for (i in 0 until n) {
            lo = min(lo, r.top[i])
            hi = max(hi, max(r.top[i], r.los[i] + r.r1[i]))
        }
        lo -= 5
        hi += 10
        val padL = 8f
        val padB = txt.textSize * 1.6f
        val padT = 6f
        val w = width - padL - 8f
        val h = height - padB - padT
        fun px(d: Double) = (padL + d / r.distM * w).toFloat()
        fun py(v: Double) = (padT + (1 - (v - lo) / (hi - lo)) * h).toFloat()

        path.reset()
        for (i in 0 until n) if (i == 0) path.moveTo(px(r.d[i]), py(r.los[i] + r.r1[i])) else path.lineTo(px(r.d[i]), py(r.los[i] + r.r1[i]))
        for (i in n - 1 downTo 0) path.lineTo(px(r.d[i]), py(r.los[i] - r.r1[i]))
        path.close()
        c.drawPath(path, fres)

        path.reset()
        path.moveTo(px(0.0), py(lo))
        for (i in 0 until n) path.lineTo(px(r.d[i]), py(r.top[i]))
        path.lineTo(px(r.distM), py(lo))
        path.close()
        c.drawPath(path, ground)

        c.drawLine(px(0.0), py(r.top[0]), px(0.0), py(r.los[0]), los)
        c.drawLine(px(r.distM), py(r.top[n - 1]), px(r.distM), py(r.los[n - 1]), los)
        c.drawLine(px(0.0), py(r.los[0]), px(r.distM), py(r.los[n - 1]), los)

        if (r.worstObstructionM > 0) {
            val i = r.d.indices.minByOrNull { kotlin.math.abs(r.d[it] - r.worstAtM) } ?: 0
            c.drawCircle(px(r.d[i]), py(r.top[i]), 9f, red)
        }
        txt.textAlign = Paint.Align.LEFT
        c.drawText("A", padL + 4, height - 6f, txt)
        txt.textAlign = Paint.Align.RIGHT
        c.drawText("B  %.1f km".format(r.distM / 1000), width - 8f, height - 6f, txt)
        txt.textAlign = Paint.Align.LEFT
        c.drawText("%.0f m".format(hi), padL + 4, padT + txt.textSize, txt)
    }
}
