package com.example.coverageplanner

import android.content.Context
import android.graphics.BitmapFactory
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan
import kotlin.math.sinh
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.ln
import kotlin.math.tan

/** Elevation from free AWS "Terrarium" terrain tiles, cached on disk so repeat areas work offline. */
class Dem(ctx: Context) {
    private val MIN_Z = 8
    val dir = File(ctx.filesDir, "dem").also { it.mkdirs() }
    val temp = File(ctx.cacheDir, "dem")
    private val mem = object : LinkedHashMap<Long, FloatArray>(160, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Long, FloatArray>?) = size > 150
    }
    private val pool = Executors.newFixedThreadPool(4)

    private fun key(z: Int, x: Int, y: Int) = (z.toLong() shl 50) or (x.toLong() shl 25) or y.toLong()

    private fun decode(bytes: ByteArray): FloatArray? {
        val bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        if (bmp.width != 256 || bmp.height != 256) return null
        val px = IntArray(65536)
        bmp.getPixels(px, 0, 256, 0, 0, 256, 256)
        return FloatArray(65536) {
            val p = px[it]
            (((p shr 16) and 255) * 256 + ((p shr 8) and 255) + (p and 255) / 256f) - 32768f
        }
    }

    private fun saved(z: Int, x: Int, y: Int) = File(dir, "${z}_${x}_$y.png")
    private fun browsed(z: Int, x: Int, y: Int) = File(temp, "${z}_${x}_$y.png")
    private fun fileOf(z: Int, x: Int, y: Int) = saved(z, x, y).let { if (it.exists()) it else browsed(z, x, y) }

    // Parts of the source data are broken: nonsense heights, or whole patches offset by hundreds of metres.
    private fun invalid(v: Float) = v < -500f || v > 9000f

    // True when a tile has too many steps steeper than about 75 degrees to be real ground.
    private fun broken(z: Int, y: Int, d: FloatArray): Boolean {
        val n = (1 shl z).toDouble()
        val lat = atan(sinh(PI * (1 - 2 * (y + 0.5) / n)))
        val limit = maxOf(100.0, 3.7 * 40075016.0 * cos(lat) / (n * 256)).toFloat()
        var steps = 0
        for (j in 0 until 255) for (i in 0 until 255) {
            val v = d[j * 256 + i]
            if (invalid(v)) continue
            for (w in floatArrayOf(d[j * 256 + i + 1], d[(j + 1) * 256 + i])) {
                if (!invalid(w) && abs(v - w) > limit) steps++
            }
        }
        return steps > 100
    }

    // Swaps bad data for the next coarser level, which is usually sound. Returns false if that level isn't available.
    private fun repair(z: Int, x: Int, y: Int, d: FloatArray, net: Boolean): Boolean {
        if (z <= MIN_Z) return true
        val all = broken(z, y, d)
        if (!all && d.none { invalid(it) }) return true
        val p = tile(z - 1, x shr 1, y shr 1, net) ?: return false
        for (j in 0 until 256) {
            val v = ((y and 1) * 128 + (j + 0.5f) / 2 - 0.5f).coerceIn(0f, 255f)
            val v0 = v.toInt()
            val v1 = minOf(v0 + 1, 255)
            for (i in 0 until 256) {
                val k = j * 256 + i
                if (!all && !invalid(d[k])) continue
                val u = ((x and 1) * 128 + (i + 0.5f) / 2 - 0.5f).coerceIn(0f, 255f)
                val u0 = u.toInt()
                val u1 = minOf(u0 + 1, 255)
                val top = p[v0 * 256 + u0] + (p[v0 * 256 + u1] - p[v0 * 256 + u0]) * (u - u0)
                val bottom = p[v1 * 256 + u0] + (p[v1 * 256 + u1] - p[v1 * 256 + u0]) * (u - u0)
                d[k] = top + (bottom - top) * (v - v0)
            }
        }
        return true
    }

    /** Make sure the tile is on disk, plus the coarser one if this one needs repair. */
    fun ensure(z: Int, x: Int, y: Int, keep: Boolean = false): Boolean {
        val had = fileOf(z, x, y).exists()
        if (!fetch(z, x, y, keep)) return false
        if (z > MIN_Z && (keep || !had)) {
            val d = try { decode(fileOf(z, x, y).readBytes()) } catch (t: Throwable) { null }
            if (d != null && (broken(z, y, d) || d.any { invalid(it) })) return ensure(z - 1, x shr 1, y shr 1, keep)
        }
        return true
    }

    private fun fetch(z: Int, x: Int, y: Int, keep: Boolean): Boolean {
        if (saved(z, x, y).exists()) return true
        val t = browsed(z, x, y)
        if (t.exists()) return !keep || keepCopy(t, saved(z, x, y))
        val f = if (keep) saved(z, x, y) else t
        f.parentFile?.mkdirs()
        if (!Net.online) return false
        try {
            val c = URL("https://s3.amazonaws.com/elevation-tiles-prod/terrarium/$z/$x/$y.png").openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 15000
            c.setRequestProperty("User-Agent", "CoveragePlanner/1.0")
            if (c.responseCode == 200) {
                val bytes = c.inputStream.use { it.readBytes() }
                if (decode(bytes) != null) {
                    // write to a private temp file, then rename, so nobody ever reads a half-written tile
                    val tmp = File(f.parentFile, "${z}_${x}_$y.${Thread.currentThread().id}.${System.nanoTime()}.tmp")
                    tmp.writeBytes(bytes)
                    if (!tmp.renameTo(f)) tmp.delete()
                    c.disconnect()
                    return f.exists()
                }
            }
            c.disconnect()
        } catch (t: Throwable) {
        }
        return false
    }

    /** Tile elevations (256x256, metres). Returns null if not on disk and net is false or the download fails. */
    fun tile(z: Int, x: Int, y: Int, net: Boolean): FloatArray? {
        val k = key(z, x, y)
        synchronized(mem) { mem[k]?.let { return it } }
        val f = fileOf(z, x, y)
        if (!f.exists() && !(net && ensure(z, x, y))) return null
        val bytes = try {
            f.readBytes()
        } catch (t: Throwable) {
            return null
        }
        val data = decode(bytes)
        if (data == null) {
            try { f.delete() } catch (t: Throwable) { }
            return null
        }
        // if the coarser tile is missing, don't remember this one, so it gets another try later
        if (repair(z, x, y, data, net)) synchronized(mem) { mem[k] = data }
        return data
    }

    /** Download all tiles in the list; progress(done, total). Returns how many failed. */
    fun prefetch(tiles: Collection<Triple<Int, Int, Int>>, cancel: () -> Boolean = { false }, keep: Boolean = false, progress: (Int, Int) -> Unit): Int {
        val total = tiles.size
        val done = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val latch = CountDownLatch(total)
        for ((z, x, y) in tiles) {
            pool.execute {
                try {
                    if (!cancel() && !ensure(z, x, y, keep)) failed.incrementAndGet()
                } catch (t: Throwable) {
                    failed.incrementAndGet()
                } finally {
                    progress(done.incrementAndGet(), total)
                    latch.countDown()
                }
            }
        }
        latch.await()
        return failed.get()
    }

    fun tileOf(lat: Double, lon: Double, z: Int): Pair<Int, Int> {
        val n = 1 shl z
        val x = floor((lon + 180) / 360 * n).toInt().coerceIn(0, n - 1)
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        val y = floor((1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * n).toInt().coerceIn(0, n - 1)
        return Pair(x, y)
    }

    private fun px(z: Int, gx: Int, gy: Int): Double {
        val t = tile(z, gx shr 8, gy shr 8, false) ?: return Double.NaN
        return t[(gy and 255) * 256 + (gx and 255)].toDouble()
    }

    /** Bilinear elevation in metres from cached tiles, NaN if the tile is missing. */
    fun elev(lat: Double, lon: Double, z: Int): Double {
        val n = (1 shl z) * 256.0
        val xf = (lon + 180) / 360 * n - 0.5
        val r = Math.toRadians(lat.coerceIn(-85.0, 85.0))
        val yf = (1 - ln(tan(r) + 1 / cos(r)) / PI) / 2 * n - 0.5
        val x0 = floor(xf).toInt()
        val y0 = floor(yf).toInt()
        val fx = xf - x0
        val fy = yf - y0
        val v = doubleArrayOf(px(z, x0, y0), px(z, x0 + 1, y0), px(z, x0, y0 + 1), px(z, x0 + 1, y0 + 1))
        val w = doubleArrayOf((1 - fx) * (1 - fy), fx * (1 - fy), (1 - fx) * fy, fx * fy)
        var sum = 0.0
        var ws = 0.0
        for (i in 0..3) {
            if (!v[i].isNaN()) {
                sum += v[i] * w[i]
                ws += w[i]
            }
        }
        return if (ws < 1e-9) Double.NaN else sum / ws
    }
}
