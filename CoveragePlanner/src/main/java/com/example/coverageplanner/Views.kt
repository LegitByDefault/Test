package com.example.coverageplanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Typeface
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

class Ov(val bmp: Bitmap, val x: Double, val y: Double, val z: Int) {
    var key = ""
    var alt: Bitmap? = null
}
class LinkLine(val la1: Double, val lo1: Double, val la2: Double, val lo2: Double, val margin: Double, val beyondMe: Boolean = false)

class MapView(ctx: Context, private val dem: Dem, private val tiles: Tiles) : View(ctx) {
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
    var onPick: ((String?, Mark?) -> Unit)? = null
    var base = Base.TERRAIN
        set(v) {
            field = v
            invalidate()
        }
    var marks: List<Mark> = emptyList()
    var reps: List<Rep> = emptyList()
    var route: List<DoubleArray> = emptyList()
    var routeData: RouteData? = null
    var fadeDb = 10.0
    var onPickRep: ((Rep) -> Unit)? = null
    var members: List<Member> = emptyList()
    // degrees the top of the map points; 0 is north up
    var heading = 0f
        set(v) {
            field = v
            invalidate()
        }
    val extra = sortedMapOf<Char, DoubleArray>()
    var me: DoubleArray? = null
        set(v) {
            field = v
            invalidate()
        }
    var onPickMember: ((Member) -> Unit)? = null
    var types: Map<Int, MType> = emptyMap()

    var overlays: List<Ov> = emptyList()
        set(v) {
            field = v
            postInvalidate()
        }
    var highlight = ""
    var names: Map<Char, String> = emptyMap()
        set(v) {
            field = v
            invalidate()
        }

    // Names sit above each radio and stay upright when the map turns.
    private fun drawNames(c: Canvas) {
        val d = resources.displayMetrics.density
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.textSize = 14 * d
        p.textAlign = Paint.Align.CENTER
        p.typeface = android.graphics.Typeface.DEFAULT_BOLD
        for ((ch, name) in names) {
            val at = when (ch) { 'A' -> a; 'B' -> b; else -> extra[ch] } ?: continue
            val x = sx(at[1])
            val y = sy(at[0])
            c.save()
            c.rotate(heading, x, y)
            p.style = Paint.Style.STROKE
            p.strokeWidth = 4 * d
            p.color = Color.BLACK
            c.drawText(name, x, y - 30 * d, p)
            p.style = Paint.Style.FILL
            p.color = Color.WHITE
            c.drawText(name, x, y - 30 * d, p)
            c.restore()
        }
    }
    var links: List<LinkLine> = emptyList()
        set(v) {
            field = v
            postInvalidate()
        }
    var blocker: DoubleArray? = null
        set(v) {
            field = v
            postInvalidate()
        }
    var onPickBlocker: (() -> Unit)? = null
    private val cache = LruCache<Long, Bitmap>(90)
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
    private val label = Paint(Paint.ANTI_ALIAS_FLAG)
    private val labelBg = Paint(Paint.ANTI_ALIAS_FLAG)
    private val dpath = Path()
    private val emoji = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rp = Paint(Paint.ANTI_ALIAS_FLAG)

    init {
        ovPaint.alpha = 150
        ovPaint.isFilterBitmap = true
        paint.isFilterBitmap = true
        emoji.textAlign = Paint.Align.CENTER
        emoji.textSize = 15f * resources.displayMetrics.scaledDensity
        line.color = Color.WHITE
        line.strokeWidth = 4f
        line.style = Paint.Style.STROKE
        txt.color = Color.WHITE
        txt.textSize = 14f * resources.displayMetrics.scaledDensity
        txt.textAlign = Paint.Align.CENTER
        grid.color = Color.rgb(30, 30, 36)
        grid.style = Paint.Style.STROKE
        label.color = Color.WHITE
        label.textSize = 11f * resources.displayMetrics.scaledDensity
        label.textAlign = Paint.Align.CENTER
        label.typeface = Typeface.DEFAULT_BOLD
        labelBg.color = Color.argb(150, 0, 0, 0)
    }

    fun centerOn(lat: Double, lon: Double, z: Double? = null) {
        cLat = lat
        cLon = lon
        if (z != null) zoom = z.coerceIn(5.0, 16.0)
        invalidate()
    }

    fun zoomBy(dz: Double) {
        zoom = (zoom + dz).coerceIn(5.0, 16.0)
        invalidate()
    }

    /** latMin, latMax, lonMin, lonMax of what is on screen. */
    fun bounds(): DoubleArray {
        val wx = worldX(cLon, zoom)
        val wy = worldY(cLat, zoom)
        return doubleArrayOf(
            latOf(wy + height / 2.0, zoom), latOf(wy - height / 2.0, zoom),
            lonOf(wx - width / 2.0, zoom), lonOf(wx + width / 2.0, zoom)
        )
    }

    // ---------- terrain tiles ----------
    private fun tint(e: Float): IntArray {
        if (e <= 0f) return intArrayOf(45, 85, 125)
        var i = 0
        while (i < tintE.size - 2 && e > tintE[i + 1]) i++
        val t = ((e - tintE[i]) / (tintE[i + 1] - tintE[i])).coerceIn(0f, 1f)
        return IntArray(3) { (tintC[i][it] + (tintC[i + 1][it] - tintC[i][it]) * t).toInt() }
    }

    private fun render(z: Int, x: Int, y: Int, e: FloatArray): Bitmap {
        val n = 1 shl z
        val lat = latOf((y + 0.5) * 256.0, z.toDouble())
        val mpp = 156543.03392 * cos(Math.toRadians(lat)) / n
        // padded 258x258 heights (borrowing the neighbours' edge rows) so shading is seamless across tiles
        val pad = FloatArray(258 * 258)
        for (j in 0 until 256) System.arraycopy(e, j * 256, pad, (j + 1) * 258 + 1, 256)
        val nb = arrayOfNulls<FloatArray>(9)
        for (ty in -1..1) {
            for (tx in -1..1) {
                if (tx == 0 && ty == 0) continue
                val yy = y + ty
                if (yy < 0 || yy >= n) continue
                nb[(ty + 1) * 3 + (tx + 1)] = dem.tile(z, ((x + tx) % n + n) % n, yy, true)
            }
        }
        for (j in -1..256) {
            for (i in -1..256) {
                if (i in 0..255 && j in 0..255) continue
                val tx = if (i < 0) -1 else if (i > 255) 1 else 0
                val ty = if (j < 0) -1 else if (j > 255) 1 else 0
                val t = nb[(ty + 1) * 3 + (tx + 1)]
                pad[(j + 1) * 258 + (i + 1)] = if (t != null) t[(j - ty * 256) * 256 + (i - tx * 256)] else e[j.coerceIn(0, 255) * 256 + i.coerceIn(0, 255)]
            }
        }
        val out = IntArray(65536)
        val sinAlt = sqrt(0.5)
        val cosAlt = sqrt(0.5)
        val sinAz = -sqrt(0.5)   // light from the north-west
        val cosAz = sqrt(0.5)
        fun at(i: Int, j: Int) = pad[(j + 1) * 258 + (i + 1)]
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

    private fun tileBitmap(b: Base, z: Int, x: Int, y: Int): Bitmap? {
        val k = (b.ordinal.toLong() shl 58) or (z.toLong() shl 50) or (x.toLong() shl 25) or y.toLong()
        cache.get(k)?.let { return it }
        val now = System.currentTimeMillis()
        synchronized(pending) {
            val f = failedAt[k]
            if (f != null && now - f < 15000) return null
            if (!pending.add(k)) return null
        }
        pool.execute {
            var bmp: Bitmap? = null
            try {
                bmp = if (b == Base.TERRAIN) {
                    val e = dem.tile(z, x, y, true)
                    if (e != null) render(z, x, y, e) else null
                } else {
                    tiles.bitmap(b, z, x, y, true)
                }
            } catch (t: Throwable) {
                bmp = null
            }
            if (bmp != null) cache.put(k, bmp) else synchronized(pending) { failedAt[k] = System.currentTimeMillis() }
            synchronized(pending) { pending.remove(k) }
            postInvalidate()
        }
        return null
    }

    // ---------- drawing ----------
    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(16, 16, 20))
        c.save()
        c.rotate(-heading, width / 2f, height / 2f)
        val tz = zoom.roundToInt().coerceIn(5, base.maxZ)
        val sc = 2.0.pow(zoom - tz).toFloat()
        val cx = worldX(cLon, tz.toDouble())
        val cy = worldY(cLat, tz.toDouble())
        // turned maps need tiles out to the corners
        val hw = (if (heading == 0f) width / 2.0 else Math.hypot(width / 2.0, height / 2.0)) / sc
        val hh = (if (heading == 0f) height / 2.0 else Math.hypot(width / 2.0, height / 2.0)) / sc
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
                val bmp = tileBitmap(base, tz, txw, ty)
                if (bmp != null) c.drawBitmap(bmp, null, dst, paint) else c.drawRect(dst, grid)
            }
        }
        // the picked radio is drawn last, in its own shades
        for (o in overlays.sortedBy { it.key == highlight }) {
            val s2 = 2.0.pow(zoom - o.z)
            val l = ((o.x - worldX(cLon, o.z.toDouble())) * s2 + width / 2.0).toFloat()
            val t = ((o.y - worldY(cLat, o.z.toDouble())) * s2 + height / 2.0).toFloat()
            dst.set(l, t, l + (o.bmp.width * s2).toFloat(), t + (o.bmp.height * s2).toFloat())
            c.drawBitmap(if (o.key == highlight) o.alt ?: o.bmp else o.bmp, null, dst, ovPaint)
        }
        val pa = a
        val pb = b
        if (pa != null && pb != null) {
            val ax = sx(pa[1]); val ay = sy(pa[0]); val bx = sx(pb[1]); val by = sy(pb[0])
            
        }
        drawRoute(c)
        for (ln in links) {
            rp.style = Paint.Style.STROKE
            rp.strokeCap = Paint.Cap.ROUND
            rp.strokeWidth = 7f
            // blue: these two can talk, but at least one of them is out of my own range
            rp.color = if (ln.beyondMe && ln.margin >= 0) Color.rgb(41, 121, 255) else marginColor(ln.margin, fadeDb)
            val x1 = sx(ln.lo1); val y1 = sy(ln.la1); val x2 = sx(ln.lo2); val y2 = sy(ln.la2)
            c.drawLine(x1, y1, x2, y2, rp)
            val txt = "%+.0f dB".format(ln.margin)
            val w = label.measureText(txt)
            val mx = (x1 + x2) / 2
            val my = (y1 + y2) / 2
            c.drawRoundRect(mx - w / 2 - 6, my - label.textSize, mx + w / 2 + 6, my + 6f, 8f, 8f, labelBg)
            c.drawText(txt, mx, my, label)
        }
        for (r in reps) {
            val x = sx(r.lon)
            val y = sy(r.lat)
            if (x < -40 || y < -40 || x > width + 40 || y > height + 40) continue
            dpath.reset()
            dpath.moveTo(x, y - 17f)
            dpath.lineTo(x + 14f, y)
            dpath.lineTo(x, y + 17f)
            dpath.lineTo(x - 14f, y)
            dpath.close()
            dot.color = Color.WHITE
            dot.style = Paint.Style.STROKE
            dot.strokeWidth = 5f
            c.drawPath(dpath, dot)
            dot.style = Paint.Style.FILL
            dot.color = Color.rgb(156, 39, 176)
            c.drawPath(dpath, dot)
            val nm = r.call.ifEmpty { r.name }
            if (zoom >= 9 && nm.isNotEmpty()) {
                val w = label.measureText(nm)
                c.drawRoundRect(x - w / 2 - 6, y + 20, x + w / 2 + 6, y + 20 + label.textSize + 6, 8f, 8f, labelBg)
                c.drawText(nm, x, y + 20 + label.textSize, label)
            }
        }
        for (m in marks) {
            val x = sx(m.lon)
            val y = sy(m.lat)
            if (x < -40 || y < -40 || x > width + 40 || y > height + 40) continue
            val ty = types[m.typeId]
            val g = glyph(ty?.symbol ?: "dot")
            val rad = if (g.isEmpty()) 12f else 19f
            dot.color = Color.WHITE
            c.drawCircle(x, y, rad + 3f, dot)
            dot.color = ty?.color ?: Color.GRAY
            c.drawCircle(x, y, rad, dot)
            if (g.isNotEmpty()) c.drawText(g, x, y + emoji.textSize * 0.36f, emoji)
            val nm = if (m.isRadio) m.name + " \uD83D\uDCFB" else m.name
            if (zoom >= 9 && nm.isNotEmpty()) {
                val w = label.measureText(nm)
                val ly = y + rad + 6f
                c.drawRoundRect(x - w / 2 - 6, ly, x + w / 2 + 6, ly + label.textSize + 6, 8f, 8f, labelBg)
                c.drawText(nm, x, ly + label.textSize, label)
            }
        }
        for (m in members) {
            val x = sx(m.lon)
            val y = sy(m.lat)
            if (x < -60 || y < -60 || x > width + 60 || y > height + 60) continue
            val age = System.currentTimeMillis() - m.tMs
            val stale = age > 5 * 60000L
            dot.color = Color.WHITE
            c.drawCircle(x, y, 21f, dot)
            dot.color = if (stale) Color.GRAY else Color.HSVToColor(floatArrayOf((Math.abs(m.id.hashCode()) % 360).toFloat(), 0.75f, 0.85f))
            c.drawCircle(x, y, 18f, dot)
            txt.textAlign = Paint.Align.CENTER
            c.drawText(m.name.take(1).uppercase(), x, y + txt.textSize * 0.35f, txt)
            val nm = m.name + (if (m.rf) " \uD83D\uDCFB" else "") + " \u2022 " + ageText(age)
            val w = label.measureText(nm)
            c.drawRoundRect(x - w / 2 - 6, y + 25, x + w / 2 + 6, y + 25 + label.textSize + 6, 8f, 8f, labelBg)
            c.drawText(nm, x, y + 25 + label.textSize, label)
        }
        for ((ch, pt) in extra) {
            val d = resources.displayMetrics.density
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.color = Color.rgb(123, 31, 162)
            c.drawCircle(sx(pt[1]), sy(pt[0]), 11 * d, paint)
            paint.color = Color.WHITE
            paint.textSize = 13 * d
            paint.textAlign = Paint.Align.CENTER
            c.drawText(ch.toString(), sx(pt[1]), sy(pt[0]) + 5 * d, paint)
        }
        me?.let { drawMe(c, sx(it[1]), sy(it[0])) }
        blocker?.let {
            val bx = sx(it[1])
            val by = sy(it[0])
            val ph = (System.currentTimeMillis() % 1400) / 1400f
            dot.style = Paint.Style.STROKE
            dot.strokeWidth = 5f
            dot.color = Color.argb((255 * (1f - ph)).toInt(), 255, 40, 40)
            c.drawCircle(bx, by, 16f + 34f * ph, dot)
            dot.style = Paint.Style.FILL
            dot.color = Color.WHITE
            c.drawCircle(bx, by, 17f, dot)
            dot.color = Color.rgb(230, 30, 30)
            c.drawCircle(bx, by, 13f, dot)
            c.drawText("!", bx, by + txt.textSize * 0.35f, txt)
            postInvalidateOnAnimation()
        }
        marker(c, pa, "A", Color.rgb(40, 180, 70))
        marker(c, pb, "B", Color.rgb(210, 50, 50))
        drawNames(c)
        c.restore()
    }

    private fun drawRoute(c: Canvas) {
        rp.style = Paint.Style.STROKE
        rp.strokeCap = Paint.Cap.ROUND
        rp.strokeWidth = 9f
        val rd = routeData
        val m = rd?.margin
        if (rd != null && m != null && rd.lat.size > 1) {
            for (i in 0 until rd.lat.size - 1) {
                rp.color = marginColor(min(m[i], m[i + 1]), fadeDb)
                c.drawLine(sx(rd.lon[i]), sy(rd.lat[i]), sx(rd.lon[i + 1]), sy(rd.lat[i + 1]), rp)
            }
        } else if (route.size > 1) {
            rp.color = Color.rgb(0, 229, 255)
            for (i in 0 until route.size - 1) c.drawLine(sx(route[i][1]), sy(route[i][0]), sx(route[i + 1][1]), sy(route[i + 1][0]), rp)
        }
        rp.style = Paint.Style.FILL
        for ((i, p) in route.withIndex()) {
            rp.color = Color.WHITE
            c.drawCircle(sx(p[1]), sy(p[0]), 9f, rp)
            rp.color = if (i == 0) Color.rgb(40, 180, 70) else if (i == route.size - 1) Color.rgb(230, 60, 60) else Color.rgb(0, 150, 190)
            c.drawCircle(sx(p[1]), sy(p[0]), 6f, rp)
        }
    }

    // Crosshair on the phone's own position: red with a white edge.
    private fun drawMe(c: Canvas, x: Float, y: Float) {
        val d = resources.displayMetrics.density
        val r = 9 * d
        val end = 24 * d
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.style = Paint.Style.STROKE
        for ((color, w) in listOf(Color.WHITE to 5 * d, Color.RED to 2.5f * d)) {
            p.color = color
            p.strokeWidth = w
            c.drawCircle(x, y, r, p)
            c.drawLine(x - end, y, x - r, y, p)
            c.drawLine(x + r, y, x + end, y, p)
            c.drawLine(x, y - end, x, y - r, p)
            c.drawLine(x, y + r, x, y + end, p)
        }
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
            zoom = (zoom + log2(d.scaleFactor.toDouble())).coerceIn(5.0, 16.0)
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
            val reach = 40f
            for (m in members) {
                if (Math.hypot((sx(m.lon) - e.x).toDouble(), (sy(m.lat) - e.y).toDouble()) < reach) {
                    onPickMember?.invoke(m)
                    return true
                }
            }
            blocker?.let {
                if (Math.hypot((sx(it[1]) - e.x).toDouble(), (sy(it[0]) - e.y).toDouble()) < 52) {
                    onPickBlocker?.invoke()
                    return true
                }
            }
            a?.let { if (Math.hypot((sx(it[1]) - e.x).toDouble(), (sy(it[0]) - e.y).toDouble()) < reach) { onPick?.invoke("A", null); return true } }
            for ((ch, pt) in extra) if (Math.hypot((sx(pt[1]) - e.x).toDouble(), (sy(pt[0]) - e.y).toDouble()) < reach) { onPick?.invoke(ch.toString(), null); return true }
            b?.let { if (Math.hypot((sx(it[1]) - e.x).toDouble(), (sy(it[0]) - e.y).toDouble()) < reach) { onPick?.invoke("B", null); return true } }
            for (r in reps) {
                if (Math.hypot((sx(r.lon) - e.x).toDouble(), (sy(r.lat) - e.y).toDouble()) < reach) {
                    onPickRep?.invoke(r)
                    return true
                }
            }
            for (m in marks.asReversed()) {
                if (Math.hypot((sx(m.lon) - e.x).toDouble(), (sy(m.lat) - e.y).toDouble()) < reach) {
                    onPick?.invoke(null, m)
                    return true
                }
            }
            val wx = worldX(cLon, zoom) + (e.x - width / 2.0)
            val wy = worldY(cLat, zoom) + (e.y - height / 2.0)
            onTap?.invoke(latOf(wy, zoom), lonOf(wx, zoom))
            return true
        }
    })

    override fun onTouchEvent(e: MotionEvent): Boolean {
        parent.requestDisallowInterceptTouchEvent(true)
        // turn the touch the same way the map is turned
        val t = MotionEvent.obtain(e)
        t.transform(android.graphics.Matrix().also { it.setRotate(heading, width / 2f, height / 2f) })
        scaler.onTouchEvent(t)
        if (!scaler.isInProgress) detector.onTouchEvent(t)
        t.recycle()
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
        c.drawText((if (imperialUnits) "B  %.1f mi".format(r.distM / 1609.344) else "B  %.1f km".format(r.distM / 1000)), width - 8f, height - 6f, txt)
        txt.textAlign = Paint.Align.LEFT
        c.drawText((if (imperialUnits) "%.0f ft".format(hi * 3.28084) else "%.0f m".format(hi)), padL + 4, padT + txt.textSize, txt)
    }
}

/** Heading tape that sits above the map (not on it). */
class CompassView(ctx: Context) : View(ctx) {
    var heading = 0f
    var hasSensor = true
    var weak = false
    var trueNorth = true
    var bearA: Float? = null
    var bearB: Float? = null

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)
    private val path = Path()
    private val names = arrayOf("N", "NE", "E", "SE", "S", "SW", "W", "NW")

    private fun card(h: Float) = names[((h + 22.5f) / 45f).toInt() % 8]

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(14, 14, 18))
        val sp = resources.displayMetrics.scaledDensity
        p.textAlign = Paint.Align.CENTER
        p.color = Color.WHITE
        p.textSize = 16f * sp
        p.typeface = Typeface.DEFAULT_BOLD
        if (!hasSensor) {
            c.drawText("No compass sensor on this phone", width / 2f, height / 2f + 6f * sp, p)
            return
        }
        val h = ((heading % 360) + 360) % 360
        c.drawText("%03d\u00b0 %s".format(h.toInt(), card(h)), width / 2f, 17f * sp, p)
        p.textSize = 10f * sp
        p.typeface = Typeface.DEFAULT
        p.textAlign = Paint.Align.LEFT
        p.color = if (weak) Color.rgb(255, 170, 60) else Color.LTGRAY
        c.drawText((if (trueNorth) "TRUE" else "MAG") + if (weak) "  wave in a figure 8" else "", 8f, 13f * sp, p)

        val ppd = width / 120f
        val top = 24f * sp
        val bottom = height - 4f
        p.strokeWidth = 2f
        p.textAlign = Paint.Align.CENTER
        var d = (Math.floor((h - 60.0) / 5) * 5).toInt()
        while (d <= h + 60) {
            val x = width / 2f + (d - h) * ppd
            val dd = ((d % 360) + 360) % 360
            val major = dd % 15 == 0
            p.color = if (dd == 0) Color.RED else Color.LTGRAY
            c.drawLine(x, if (major) bottom - 16f * sp / 1.6f else bottom - 8f, x, bottom, p)
            if (dd % 45 == 0) {
                p.textSize = 12f * sp
                c.drawText(card(dd.toFloat()), x, bottom - 22f * sp / 1.6f, p)
            } else if (major) {
                p.textSize = 9f * sp
                c.drawText("$dd", x, bottom - 22f * sp / 1.6f, p)
            }
            d += 5
        }
        p.color = Color.YELLOW
        path.reset()
        path.moveTo(width / 2f - 9f, top - 2f)
        path.lineTo(width / 2f + 9f, top - 2f)
        path.lineTo(width / 2f, top + 9f)
        path.close()
        c.drawPath(path, p)
        marker(c, bearA, h, ppd, Color.rgb(40, 200, 80), "A", top)
        marker(c, bearB, h, ppd, Color.rgb(230, 60, 60), "B", top)
    }

    private fun marker(c: Canvas, b: Float?, h: Float, ppd: Float, color: Int, label: String, top: Float) {
        if (b == null) return
        val rel = ((b - h + 540f) % 360f) - 180f
        val x = (width / 2f + rel.coerceIn(-58f, 58f) * ppd)
        p.color = color
        c.drawCircle(x, top + 16f, 11f, p)
        p.color = Color.BLACK
        p.textSize = 12f * resources.displayMetrics.scaledDensity
        c.drawText(label, x, top + 16f + p.textSize * 0.35f, p)
    }
}

fun marginColor(m: Double, fade: Double): Int = when {
    m >= fade -> Color.rgb(50, 210, 80)
    m >= 0 -> Color.rgb(245, 215, 40)
    else -> Color.rgb(225, 60, 60)
}

/** Elevation profile of a route, colored by radio contact with the base (A). */
class RouteView(ctx: Context) : View(ctx) {
    var data: RouteData? = null
        set(v) {
            field = v
            invalidate()
        }
    var fade = 10.0
    var info = ""
        set(v) {
            field = v
            invalidate()
        }

    private val p = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(c: Canvas) {
        c.drawColor(Color.rgb(12, 12, 16))
        p.textSize = 10f * resources.displayMetrics.scaledDensity
        val r = data
        if (r == null) {
            p.color = Color.LTGRAY
            p.textAlign = Paint.Align.CENTER
            c.drawText("Tap SET RTE, then your path, then Tools > Route comms check", width / 2f, height / 2f, p)
            return
        }
        val n = r.e.size
        val lo = r.e.min() - 5
        val hi = r.e.max() + 10
        val padB = p.textSize * 1.6f
        val padT = p.textSize * 1.5f
        fun px(d: Double) = (d / r.total * width).toFloat()
        fun py(v: Double) = (padT + (1 - (v - lo) / (hi - lo)) * (height - padB - padT)).toFloat()
        val m = r.margin
        for (i in 0 until n - 1) {
            p.color = if (m != null) marginColor(min(m[i], m[i + 1]), fade) else Color.rgb(120, 95, 70)
            p.style = Paint.Style.FILL
            c.drawRect(px(r.d[i]), py(r.e[i]), px(r.d[i + 1]) + 1f, height - padB, p)
        }
        p.color = Color.WHITE
        p.style = Paint.Style.STROKE
        p.strokeWidth = 3f
        for (i in 0 until n - 1) c.drawLine(px(r.d[i]), py(r.e[i]), px(r.d[i + 1]), py(r.e[i + 1]), p)
        p.style = Paint.Style.FILL
        p.color = Color.LTGRAY
        p.textAlign = Paint.Align.LEFT
        c.drawText(info, 6f, padT - 4f, p)
        c.drawText("start", 6f, height - 6f, p)
        p.textAlign = Paint.Align.RIGHT
        c.drawText((if (imperialUnits) "%.1f mi".format(r.total / 1609.344) else "%.1f km".format(r.total / 1000)), width - 6f, height - 6f, p)
    }
}

fun ageText(ms: Long): String {
    val sec = ms / 1000
    return when {
        sec < 45 -> "now"
        sec < 3600 -> "${(sec + 30) / 60} min ago"
        else -> "${sec / 3600} h ago"
    }
}

// Set from Settings so the graphs use the same units as everything else.
internal var imperialUnits = false

// The N key's face: a small compass dial that doesn't move.
internal class CompassDial(private val d: Float) : android.graphics.drawable.Drawable() {
    override fun draw(c: Canvas) {
        val x = bounds.exactCenterX()
        val y = bounds.exactCenterY()
        val r = minOf(bounds.width(), bounds.height()) / 2f - d
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.argb(220, 20, 20, 28)
        c.drawCircle(x, y, r, p)
        p.style = Paint.Style.STROKE
        p.strokeWidth = 1.5f * d
        p.color = Color.LTGRAY
        c.drawCircle(x, y, r, p)
        for (i in 0 until 16) {
            c.save()
            c.rotate(i * 22.5f, x, y)
            c.drawLine(x, y - r, x, y - r + (if (i % 4 == 0) 6 else 3) * d, p)
            c.restore()
        }
        p.style = Paint.Style.FILL
        for ((color, dir) in listOf(Color.RED to -1f, Color.GRAY to 1f)) {
            p.color = color
            val needle = android.graphics.Path()
            needle.moveTo(x, y + dir * (r - 5 * d))
            needle.lineTo(x - 4 * d, y + dir * 9 * d)
            needle.lineTo(x + 4 * d, y + dir * 9 * d)
            needle.close()
            c.drawPath(needle, p)
        }
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(f: android.graphics.ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity() = android.graphics.PixelFormat.TRANSLUCENT
}
