package com.example.coverageplanner

import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.asin
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** A route resampled at even spacing, with terrain height and (optionally) radio margin at each point. */
class RouteData(val lat: DoubleArray, val lon: DoubleArray, val d: DoubleArray, val e: DoubleArray) {
    var margin: DoubleArray? = null
    val total: Double get() = d.last()
}

class SunTimes(val rise: Long?, val set: Long?, val dawn: Long?, val dusk: Long?, val note: String)

object Trip {
    fun pathLength(r: List<DoubleArray>): Double {
        var t = 0.0
        for (i in 1 until r.size) t += Geo.dist(r[i - 1][0], r[i - 1][1], r[i][0], r[i][1])
        return t
    }

    fun sample(route: List<DoubleArray>, maxPts: Int, elev: (Double, Double) -> Double): RouteData {
        val total = max(pathLength(route), 1.0)
        val n = (total / 50).toInt().coerceIn(2, maxPts)
        val cum = DoubleArray(route.size)
        for (i in 1 until route.size) cum[i] = cum[i - 1] + Geo.dist(route[i - 1][0], route[i - 1][1], route[i][0], route[i][1])
        val la = DoubleArray(n)
        val lo = DoubleArray(n)
        val d = DoubleArray(n)
        val e = DoubleArray(n)
        var seg = 1
        for (k in 0 until n) {
            val target = total * k / (n - 1)
            while (seg < route.size - 1 && cum[seg] < target) seg++
            val span = max(cum[seg] - cum[seg - 1], 1e-9)
            val f = ((target - cum[seg - 1]) / span).coerceIn(0.0, 1.0)
            la[k] = route[seg - 1][0] + (route[seg][0] - route[seg - 1][0]) * f
            lo[k] = route[seg - 1][1] + (route[seg][1] - route[seg - 1][1]) * f
            d[k] = target
            e[k] = max(0.0, elev(la[k], lo[k]))
        }
        // light smoothing so DEM noise doesn't inflate the climb
        val sm = DoubleArray(n) { i ->
            var s = 0.0
            var c = 0
            for (j in max(0, i - 2)..min(n - 1, i + 2)) {
                s += e[j]
                c++
            }
            s / c
        }
        return RouteData(la, lo, d, sm)
    }

    /** gain, loss, min, max in metres */
    fun stats(r: RouteData): DoubleArray {
        var gain = 0.0
        var loss = 0.0
        for (i in 1 until r.e.size) {
            val dz = r.e[i] - r.e[i - 1]
            if (dz > 0) gain += dz else loss -= dz
        }
        return doubleArrayOf(gain, loss, r.e.min(), r.e.max())
    }

    /** Walking time on a trail, Tobler's hiking function. */
    fun hours(r: RouteData): Double {
        var h = 0.0
        for (i in 1 until r.d.size) {
            val dd = r.d[i] - r.d[i - 1]
            if (dd <= 0) continue
            val s = ((r.e[i] - r.e[i - 1]) / dd).coerceIn(-1.0, 1.0)
            val v = 6.0 * exp(-3.5 * abs(s + 0.05))
            h += dd / 1000.0 / max(v, 0.3)
        }
        return h
    }

    private fun jdToMs(j: Double) = ((j - 2440587.5) * 86400000.0).toLong()

    /** Sunrise equation. noonMs = local noon of the wanted day in epoch millis. */
    fun sun(lat: Double, lon: Double, noonMs: Long): SunTimes {
        val jdNoon = noonMs / 86400000.0 + 2440587.5
        val n = floor(jdNoon + lon / 360.0 - 2451545.0 + 0.0008 + 0.5)
        val jStar = n - lon / 360.0
        val m = Math.toRadians((357.5291 + 0.98560028 * jStar) % 360)
        val c = 1.9148 * sin(m) + 0.02 * sin(2 * m) + 0.0003 * sin(3 * m)
        val lam = Math.toRadians((Math.toDegrees(m) + c + 180 + 102.9372) % 360)
        val transit = 2451545.0 + jStar + 0.0053 * sin(m) - 0.0069 * sin(2 * lam)
        val sinDec = sin(lam) * sin(Math.toRadians(23.4397))
        val dec = asin(sinDec)
        val phi = Math.toRadians(lat)
        fun hourAngle(altDeg: Double): Double? {
            val cw = (sin(Math.toRadians(altDeg)) - sin(phi) * sinDec) / (cos(phi) * cos(dec))
            return if (cw < -1 || cw > 1) null else Math.toDegrees(acos(cw))
        }
        val w0 = hourAngle(-0.833)
        val wc = hourAngle(-6.0)
        val note = when {
            w0 == null && sin(phi) * sinDec > 0 -> "Midnight sun: the sun doesn't set today."
            w0 == null -> "Polar night: the sun doesn't rise today."
            else -> ""
        }
        return SunTimes(
            w0?.let { jdToMs(transit - it / 360.0) }, w0?.let { jdToMs(transit + it / 360.0) },
            wc?.let { jdToMs(transit - it / 360.0) }, wc?.let { jdToMs(transit + it / 360.0) }, note
        )
    }
}
