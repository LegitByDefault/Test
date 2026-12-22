package com.example.coverageplanner

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger

enum class Base(val label: String, val maxZ: Int) {
    TERRAIN("Terrain", 12), SATELLITE("Satellite", 16), TOPO("Topo", 16)
}

object Net {
    @Volatile
    var online = true

    fun start(ctx: Context) {
        val cm = ctx.getSystemService(ConnectivityManager::class.java)
        fun check() {
            val n = cm.activeNetwork
            val c = if (n == null) null else cm.getNetworkCapabilities(n)
            online = c != null && c.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
        check()
        try {
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    online = true
                }

                override fun onLost(network: Network) {
                    check()
                }
            })
        } catch (t: Throwable) {
        }
    }
}

fun dirSize(f: File): Long = if (f.isFile) f.length() else (f.listFiles()?.sumOf { dirSize(it) } ?: 0L)

/** Satellite and topo tiles from the free USGS National Map (US coverage), cached on disk. */
class Tiles(ctx: Context) {
    val root = File(ctx.filesDir, "tiles").also { it.mkdirs() }
    private val pool = Executors.newFixedThreadPool(4)

    private fun url(b: Base, z: Int, x: Int, y: Int): String {
        val svc = if (b == Base.SATELLITE) "USGSImageryOnly" else "USGSTopo"
        return "https://basemap.nationalmap.gov/arcgis/rest/services/$svc/MapServer/tile/$z/$y/$x"
    }

    private fun file(b: Base, z: Int, x: Int, y: Int) = File(root, "${b.name}/${z}_${x}_$y.img")

    /** Make sure the tile is on disk. */
    fun ensure(b: Base, z: Int, x: Int, y: Int): Boolean {
        val f = file(b, z, x, y)
        if (f.exists()) return true
        if (!Net.online) return false
        try {
            val c = URL(url(b, z, x, y)).openConnection() as HttpURLConnection
            c.connectTimeout = 8000
            c.readTimeout = 15000
            c.setRequestProperty("User-Agent", "CoveragePlanner/1.0")
            if (c.responseCode == 200) {
                val bytes = c.inputStream.use { it.readBytes() }
                f.parentFile?.mkdirs()
                val tmp = File(f.parentFile, f.name + "." + Thread.currentThread().id + "." + System.nanoTime() + ".tmp")
                tmp.writeBytes(bytes)
                if (!tmp.renameTo(f)) tmp.delete()
                c.disconnect()
                return f.exists()
            }
            c.disconnect()
        } catch (t: Throwable) {
        }
        return false
    }

    fun bitmap(b: Base, z: Int, x: Int, y: Int, net: Boolean): Bitmap? {
        val f = file(b, z, x, y)
        if (!f.exists() && !(net && ensure(b, z, x, y))) return null
        val o = BitmapFactory.Options()
        o.inPreferredConfig = Bitmap.Config.RGB_565
        val bmp = try {
            BitmapFactory.decodeFile(f.path, o)
        } catch (t: Throwable) {
            null
        }
        if (bmp == null) try { f.delete() } catch (t: Throwable) { }
        return bmp
    }

    /** Download a set of tiles. Returns how many failed. */
    fun prefetch(b: Base, tiles: Collection<Triple<Int, Int, Int>>, cancel: () -> Boolean, progress: (Int, Int) -> Unit): Int {
        val total = tiles.size
        val done = AtomicInteger(0)
        val failed = AtomicInteger(0)
        val latch = CountDownLatch(total)
        for ((z, x, y) in tiles) {
            pool.execute {
                try {
                    if (!cancel() && !ensure(b, z, x, y)) failed.incrementAndGet()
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
}
