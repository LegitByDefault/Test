package com.example.coverageplanner

import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object Geo {
    const val R = 6371000.0

    fun dist(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val p1 = Math.toRadians(la1)
        val p2 = Math.toRadians(la2)
        val dp = p2 - p1
        val dl = Math.toRadians(lo2 - lo1)
        val a = sin(dp / 2).pow(2) + cos(p1) * cos(p2) * sin(dl / 2).pow(2)
        return 2 * R * asin(min(1.0, sqrt(a)))
    }

    fun bearing(la1: Double, lo1: Double, la2: Double, lo2: Double): Double {
        val p1 = Math.toRadians(la1)
        val p2 = Math.toRadians(la2)
        val dl = Math.toRadians(lo2 - lo1)
        val y = sin(dl) * cos(p2)
        val x = cos(p1) * sin(p2) - sin(p1) * cos(p2) * cos(dl)
        return (Math.toDegrees(atan2(y, x)) + 360) % 360
    }

    fun dest(la: Double, lo: Double, brgDeg: Double, d: Double): DoubleArray {
        val p1 = Math.toRadians(la)
        val l1 = Math.toRadians(lo)
        val b = Math.toRadians(brgDeg)
        val dr = d / R
        val p2 = asin(sin(p1) * cos(dr) + cos(p1) * sin(dr) * cos(b))
        val l2 = l1 + atan2(sin(b) * sin(dr) * cos(p1), cos(dr) - sin(p1) * sin(p2))
        return doubleArrayOf(Math.toDegrees(p2), Math.toDegrees(l2))
    }
}

class Equip(val name: String, val powerW: Double, val heightM: Double, val gainDbi: Double)

class Link(
    val freqMhz: Double,
    val a: Equip,
    val b: Equip,
    val extraLossDb: Double = 6.0,   // trees, buildings, body
    val feederDb: Double = 1.0,
    val sensDbm: Double = -115.0,
    val fadeDb: Double = 10.0,       // margin wanted for "reliable"
    val k: Double = 4.0 / 3.0        // effective earth radius factor
)

class PathResult(
    val distM: Double,
    val d: DoubleArray,
    val top: DoubleArray,      // terrain + earth curvature, relative to the straight chord
    val los: DoubleArray,      // line between antennas (absolute)
    val r1: DoubleArray,       // first Fresnel zone radius
    val baseLoss: Double,
    val diffLoss: Double,
    val marginAB: Double,
    val marginBA: Double,
    val rxAB: Double,
    val rxBA: Double,
    val worstObstructionM: Double,
    val worstAtM: Double,
    val minFresnelClear: Double,
    val verdict: String
)

class Cov(val az: Double, val r: Double, val margin: Double)

object Prop {
    fun lambda(fMhz: Double) = 299.792458 / fMhz
    fun dbm(w: Double) = 10 * log10(w * 1000.0)

    fun fspl(dM: Double, fMhz: Double) = 32.44 + 20 * log10(max(dM, 1.0) / 1000.0) + 20 * log10(fMhz)

    /** Plane-earth loss: what low antennas really see beyond a short distance. */
    fun planeEarth(dM: Double, h1: Double, h2: Double) =
        40 * log10(max(dM, 1.0)) - 20 * log10(max(h1, 0.5)) - 20 * log10(max(h2, 0.5))

    fun baseLoss(dM: Double, fMhz: Double, h1: Double, h2: Double) =
        max(fspl(dM, fMhz), planeEarth(dM, h1, h2))

    /** Distances from a station over which to judge how high it really stands above its surroundings. */
    fun windows(total: Double): DoubleArray {
        val a0 = min(3000.0, 0.2 * total)
        val a1 = max(a0 + 1.0, min(15000.0, 0.8 * total))
        return doubleArrayOf(a0, a1)
    }

    /** Mean ground height between a and b metres along a uniformly sampled profile. */
    fun meanGround(g: DoubleArray, total: Double, a: Double, b: Double): Double {
        val n = g.size - 1
        var i0 = Math.round(a / total * n).toInt().coerceIn(0, n)
        var i1 = Math.round(b / total * n).toInt().coerceIn(0, n)
        if (i1 < i0) {
            val t = i0
            i0 = i1
            i1 = t
        }
        var s = 0.0
        for (i in i0..i1) s += g[i]
        return s / (i1 - i0 + 1)
    }

    /**
     * Height that counts for ground-reflection loss: how far the antenna stands above the surrounding ground,
     * not just above the dirt under it. A ridge-top station looking over a valley is not a low antenna.
     */
    fun effHeight(hAgl: Double, hAbs: Double, surroundingMean: Double) = max(hAgl, hAbs - surroundingMean)

    /** Knife-edge diffraction loss, ITU-R P.526. */
    fun j(v: Double): Double =
        if (v > -0.78) 6.9 + 20 * log10(sqrt((v - 0.1).pow(2) + 1) + v - 0.1) else 0.0

    /** Deygout diffraction over segment a..b: main edge plus one edge on each side. */
    fun deygout(d: DoubleArray, top: DoubleArray, a: Int, b: Int, ha: Double, hb: Double, lam: Double, depth: Int): Double {
        if (b - a < 2) return 0.0
        val dab = d[b] - d[a]
        var vMax = -1e9
        var m = -1
        for (i in a + 1 until b) {
            val da = d[i] - d[a]
            val db = d[b] - d[i]
            val line = ha + (hb - ha) * da / dab
            val v = (top[i] - line) * sqrt(2 * dab / (lam * da * db))
            if (v > vMax) {
                vMax = v
                m = i
            }
        }
        // Only terrain above the line of sight counts. Ground effect for clear paths is already in baseLoss,
        // so grazing (v = 0) costs nothing here instead of the usual 6 dB.
        if (vMax <= 0.0) return 0.0
        var loss = max(0.0, j(vMax) - j(0.0))
        if (depth < 1) {
            loss += deygout(d, top, a, m, ha, top[m], lam, depth + 1) + deygout(d, top, m, b, top[m], hb, lam, depth + 1)
        }
        return loss
    }

    fun analyze(link: Link, la1: Double, lo1: Double, la2: Double, lo2: Double, elev: (Double, Double) -> Double): PathResult {
        val dTot = max(Geo.dist(la1, lo1, la2, lo2), 10.0)
        val brg = Geo.bearing(la1, lo1, la2, lo2)
        val n = (dTot / 50).toInt().coerceIn(20, 500)
        val d = DoubleArray(n + 1)
        val g = DoubleArray(n + 1)
        for (i in 0..n) {
            d[i] = dTot * i / n
            val p = if (i == 0) doubleArrayOf(la1, lo1) else if (i == n) doubleArrayOf(la2, lo2) else Geo.dest(la1, lo1, brg, d[i])
            g[i] = max(0.0, elev(p[0], p[1]))
        }
        val kr = link.k * Geo.R
        val top = DoubleArray(n + 1) { g[it] + d[it] * (dTot - d[it]) / (2 * kr) }
        val ha = g[0] + link.a.heightM
        val hb = g[n] + link.b.heightM
        val lam = lambda(link.freqMhz)
        val diff = min(80.0, deygout(d, top, 0, n, ha, hb, lam, 0))
        val w = windows(dTot)
        val hEffA = effHeight(link.a.heightM, ha, meanGround(g, dTot, w[0], w[1]))
        val hEffB = effHeight(link.b.heightM, hb, meanGround(g, dTot, dTot - w[1], dTot - w[0]))
        val base = baseLoss(dTot, link.freqMhz, hEffA, hEffB)
        val pl = base + diff
        val common = link.a.gainDbi + link.b.gainDbi - link.feederDb - link.extraLossDb - pl
        val rxAB = dbm(link.a.powerW) + common
        val rxBA = dbm(link.b.powerW) + common
        val los = DoubleArray(n + 1) { ha + (hb - ha) * d[it] / dTot }
        val r1 = DoubleArray(n + 1) { sqrt(lam * d[it] * (dTot - d[it]) / dTot) }
        var worst = -1e9
        var worstAt = 0.0
        var minClear = 1e9
        for (i in 1 until n) {
            val o = top[i] - los[i]
            if (o > worst) {
                worst = o
                worstAt = d[i]
            }
            val c = (los[i] - top[i]) / max(r1[i], 0.1)
            if (c < minClear) minClear = c
        }
        val mAB = rxAB - link.sensDbm
        val mBA = rxBA - link.sensDbm
        val m = min(mAB, mBA)
        val verdict = when {
            m >= link.fadeDb -> "LIKELY WORKS"
            m >= 0 -> "MARGINAL"
            else -> "UNLIKELY"
        }
        return PathResult(dTot, d, top, los, r1, base, diff, mAB, mBA, rxAB, rxBA, worst, worstAt, minClear, verdict)
    }

    /** Radial coverage from a point. Receiver is link.b, transmitter link.a. */
    fun coverage(
        link: Link, la0: Double, lo0: Double, radiusM: Double, rays: Int, stepM: Double,
        elev: (Double, Double) -> Double, progress: (Int) -> Unit, twoWay: Boolean = false
    ): List<Cov> {
        val out = ArrayList<Cov>(rays * 300)
        val n = (radiusM / stepM).toInt()
        val d = DoubleArray(n + 1) { it * stepM }
        val g = DoubleArray(n + 1)
        val top = DoubleArray(n + 1)
        val ps = DoubleArray(n + 2)
        val kr = link.k * Geo.R
        val lam = lambda(link.freqMhz)
        val txDbm = dbm(link.a.powerW)
        val txDbmB = dbm(link.b.powerW)
        val gains = link.a.gainDbi + link.b.gainDbi - link.feederDb - link.extraLossDb
        g[0] = max(0.0, elev(la0, lo0))
        val ha = g[0] + link.a.heightM
        for (r in 0 until rays) {
            val az = r * 360.0 / rays
            for (i in 1..n) {
                val p = Geo.dest(la0, lo0, az, d[i])
                g[i] = max(0.0, elev(p[0], p[1]))
            }
            for (i in 0..n) ps[i + 1] = ps[i] + g[i]
            fun mean(i0: Int, i1: Int, maxI: Int): Double {
                val a = i0.coerceIn(0, maxI)
                val b = i1.coerceIn(a, maxI)
                return (ps[b + 1] - ps[a]) / (b - a + 1)
            }
            for (j in 2..n) {
                val dj = d[j]
                for (i in 0..j) top[i] = g[i] + d[i] * (dj - d[i]) / (2 * kr)
                val hb = g[j] + link.b.heightM
                val diff = min(80.0, deygout(d, top, 0, j, ha, hb, lam, 0))
                val w = windows(dj)
                val hEffTx = effHeight(link.a.heightM, ha, mean(Math.round(w[0] / stepM).toInt(), Math.round(w[1] / stepM).toInt(), j))
                val hEffRx = effHeight(link.b.heightM, hb, mean(Math.round((dj - w[1]) / stepM).toInt(), Math.round((dj - w[0]) / stepM).toInt(), j))
                val pl = baseLoss(dj, link.freqMhz, hEffTx, hEffRx) + diff
                val rx = if (twoWay) min(txDbm, txDbmB) + gains - pl else txDbm + gains - pl
                out.add(Cov(az, dj, rx - link.sensDbm))
            }
            progress(r + 1)
        }
        return out
    }
}
