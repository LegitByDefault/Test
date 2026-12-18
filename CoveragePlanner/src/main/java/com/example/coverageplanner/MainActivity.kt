package com.example.coverageplanner

import android.Manifest
import android.app.Activity
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.location.LocationManager
import android.os.Bundle
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

class MainActivity : Activity() {
    private lateinit var dem: Dem
    private lateinit var map: MapView
    private lateinit var profile: ProfileView
    private lateinit var status: TextView
    private lateinit var btnTarget: Button
    private lateinit var btnEqA: Button
    private lateinit var btnEqB: Button
    private lateinit var btnFreq: Button
    private lateinit var btnRadius: Button

    private val equips = listOf(
        Equip("Handheld 5 W", 5.0, 1.8, 0.0),
        Equip("5 W + pack whip", 5.0, 1.5, 2.0),
        Equip("Mobile 50 W, roof", 50.0, 2.0, 3.0),
        Equip("Base 25 W, 10 m mast", 25.0, 10.0, 6.0),
        Equip("Repeater 50 W, 30 m", 50.0, 30.0, 6.0)
    )
    private val freqs = listOf(462.6 to "GMRS 462.6", 467.6 to "GMRS 467.6", 146.5 to "2 m 146.5", 151.9 to "MURS 151.9")
    private val radii = listOf(5, 10, 15, 25)
    private var eqA = 0
    private var eqB = 0
    private var fIdx = 0
    private var rIdx = 1
    private var target = 'A'
    private var busy = false

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun btn(onClick: () -> Unit): Button {
        val b = Button(this)
        b.isAllCaps = false
        b.textSize = 12f
        b.minHeight = 0
        b.minimumHeight = dp(40)
        b.setOnClickListener { onClick() }
        return b
    }

    private fun row(vararg v: Button): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        for (x in v) r.addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return r
    }

    private fun link() = Link(freqs[fIdx].first, equips[eqA], equips[eqB])

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dem = Dem(this)
        map = MapView(this, dem)
        profile = ProfileView(this)
        status = TextView(this)
        status.textSize = 12f
        status.setPadding(dp(8), dp(4), dp(8), dp(4))
        status.text = "Tap the map to place A, then B. Pinch to zoom, drag to pan. The first view of an area downloads terrain."

        map.onTap = { lat, lon ->
            if (target == 'A') {
                map.a = doubleArrayOf(lat, lon)
                if (map.b == null) target = 'B'
            } else {
                map.b = doubleArrayOf(lat, lon)
            }
            profile.res = null
            map.invalidate()
            refresh()
        }

        btnTarget = btn { target = if (target == 'A') 'B' else 'A'; refresh() }
        val btnGps = btn { gps() }
        btnGps.text = "GPS \u2192 A"
        btnEqA = btn { eqA = (eqA + 1) % equips.size; refresh() }
        btnEqB = btn { eqB = (eqB + 1) % equips.size; refresh() }
        btnFreq = btn { fIdx = (fIdx + 1) % freqs.size; refresh() }
        btnRadius = btn { rIdx = (rIdx + 1) % radii.size; refresh() }
        val btnAnalyze = btn { analyze() }
        btnAnalyze.text = "Analyze path A\u2194B"
        val btnCov = btn { coverage() }
        btnCov.text = "Coverage from A"

        val controls = LinearLayout(this)
        controls.orientation = LinearLayout.VERTICAL
        controls.addView(row(btnTarget, btnGps))
        controls.addView(row(btnEqA, btnEqB))
        controls.addView(row(btnFreq, btnRadius))
        controls.addView(row(btnAnalyze, btnCov))
        controls.addView(status)
        val sv = ScrollView(this)
        sv.addView(controls)

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(0, dp(28), 0, 0)
        root.addView(map, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f))
        root.addView(profile, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(130)))
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))
        setContentView(root)
        refresh()
    }

    private fun refresh() {
        btnTarget.text = "Tap sets: $target"
        btnEqA.text = "A: " + equips[eqA].name
        btnEqB.text = "B: " + equips[eqB].name
        btnFreq.text = "Freq: " + freqs[fIdx].second
        btnRadius.text = "Radius: ${radii[rIdx]} km"
    }

    private fun say(s: String) = runOnUiThread { status.text = s }

    // ---------- GPS ----------
    private fun gps() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 3)
            return
        }
        val lm = getSystemService(LocationManager::class.java)
        status.text = "Getting location..."
        try {
            lm.getCurrentLocation(LocationManager.FUSED_PROVIDER, null, mainExecutor) { loc ->
                if (loc == null) {
                    status.text = "No location fix. Is Location turned on?"
                } else {
                    map.a = doubleArrayOf(loc.latitude, loc.longitude)
                    map.cLat = loc.latitude
                    map.cLon = loc.longitude
                    map.zoom = 11.0
                    if (map.b == null) target = 'B'
                    profile.res = null
                    map.invalidate()
                    refresh()
                    status.text = "A set to your location."
                }
            }
        } catch (t: Throwable) {
            status.text = "Location unavailable: " + t.message
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) gps()
    }

    // ---------- path analysis ----------
    private fun analyze() {
        val a = map.a
        val b = map.b
        if (a == null || b == null) {
            status.text = "Tap the map to set both A and B first."
            return
        }
        if (busy) return
        busy = true
        val link = link()
        Thread {
            try {
                val dTot = Geo.dist(a[0], a[1], b[0], b[1])
                val z = if (dTot < 15000) 12 else 11
                val brg = Geo.bearing(a[0], a[1], b[0], b[1])
                val set = HashSet<Triple<Int, Int, Int>>()
                val steps = (dTot / 300).toInt().coerceAtLeast(2)
                for (i in 0..steps) {
                    val p = if (i == steps) b else Geo.dest(a[0], a[1], brg, dTot * i / steps)
                    val t = dem.tileOf(p[0], p[1], z)
                    set.add(Triple(z, t.first, t.second))
                }
                val failed = dem.prefetch(set) { d, t -> say("Terrain tiles $d/$t") }
                val elev = { la: Double, lo: Double ->
                    val e = dem.elev(la, lo, z)
                    if (e.isNaN()) 0.0 else e
                }
                val res = Prop.analyze(link, a[0], a[1], b[0], b[1], elev)
                val txt = summary(res, link) + if (failed > 0) "\nWarning: $failed terrain tiles didn't load (counted as sea level). Check your connection." else ""
                runOnUiThread {
                    profile.res = res
                    status.text = txt
                }
            } catch (t: Throwable) {
                say("Analysis failed: " + t.message)
            } finally {
                busy = false
            }
        }.start()
    }

    private fun summary(r: PathResult, l: Link): String {
        val sb = StringBuilder()
        sb.append(r.verdict).append("  \u2022  %.1f km  \u2022  %s\n".format(r.distM / 1000, freqs[fIdx].second))
        sb.append("A\u2192B: %.0f dBm at receiver, margin %.0f dB\n".format(r.rxAB, r.marginAB))
        sb.append("B\u2192A: %.0f dBm at receiver, margin %.0f dB\n".format(r.rxBA, r.marginBA))
        if (r.worstObstructionM > 0) {
            sb.append("Terrain blocks the line of sight: %.0f m above it, %.1f km from A.\n".format(r.worstObstructionM, r.worstAtM / 1000))
        } else if (r.minFresnelClear < 0.6) {
            sb.append("Line of sight is clear but tight (Fresnel zone partly blocked).\n")
        } else {
            sb.append("Line of sight is clear.\n")
        }
        sb.append("Path loss %.0f dB (distance %.0f, terrain %.0f). ".format(r.baseLoss + r.diffLoss, r.baseLoss, r.diffLoss))
        sb.append("Assumes %.0f dB for trees/body, receiver %.0f dBm, %.0f dB wanted for reliable.".format(l.extraLossDb, l.sensDbm, l.fadeDb))
        return sb.toString()
    }

    // ---------- coverage ----------
    private fun coverage() {
        val a = map.a
        if (a == null) {
            status.text = "Tap the map to set A first."
            return
        }
        if (busy) return
        busy = true
        val link = link()
        val radius = radii[rIdx] * 1000.0
        Thread {
            try {
                val z = 11
                val latSpan = radius / 111320.0
                val lonSpan = radius / (111320.0 * cos(Math.toRadians(a[0])))
                val t0 = dem.tileOf(a[0] + latSpan, a[1] - lonSpan, z)
                val t1 = dem.tileOf(a[0] - latSpan, a[1] + lonSpan, z)
                val set = HashSet<Triple<Int, Int, Int>>()
                for (x in t0.first..t1.first) for (y in t0.second..t1.second) set.add(Triple(z, x, y))
                val failed = dem.prefetch(set) { d, t -> say("Terrain tiles $d/$t") }
                val elev = { la: Double, lo: Double ->
                    val e = dem.elev(la, lo, z)
                    if (e.isNaN()) 0.0 else e
                }
                val rays = 180
                val step = max(60.0, radius / 300)
                val cov = Prop.coverage(link, a[0], a[1], radius, rays, step, elev) { r ->
                    if (r % 10 == 0) say("Computing coverage ${r * 100 / rays}%")
                }
                val txt = covSummary(cov, link, radius, rays, failed)
                val bmp = overlay(cov, a[0], radius, step, rays, link.fadeDb)
                val ox = worldX(a[1], MapView.OZ.toDouble()) - bmp.width / 2.0
                val oy = worldY(a[0], MapView.OZ.toDouble()) - bmp.height / 2.0
                runOnUiThread {
                    map.setOverlay(bmp, ox, oy)
                    status.text = txt
                }
            } catch (t: Throwable) {
                say("Coverage failed: " + t.message)
            } finally {
                busy = false
            }
        }.start()
    }

    private fun overlay(cov: List<Cov>, lat0: Double, radius: Double, step: Double, rays: Int, fade: Double): Bitmap {
        val mpp = 156543.03392 * cos(Math.toRadians(lat0)) / (1 shl MapView.OZ)
        val size = (2 * radius / mpp + 4).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val green = Paint().apply { color = Color.rgb(50, 210, 80) }
        val yellow = Paint().apply { color = Color.rgb(245, 215, 40) }
        val path = Path()
        val c0 = size / 2f
        val half = Math.PI / rays * 1.05
        for (c in cov) {
            if (c.margin < 0) continue
            val az = Math.toRadians(c.az)
            val r0 = ((c.r - step / 2) / mpp).toFloat()
            val r1 = ((c.r + step / 2) / mpp).toFloat()
            path.reset()
            path.moveTo(c0 + r0 * sin(az - half).toFloat(), c0 - r0 * cos(az - half).toFloat())
            path.lineTo(c0 + r1 * sin(az - half).toFloat(), c0 - r1 * cos(az - half).toFloat())
            path.lineTo(c0 + r1 * sin(az + half).toFloat(), c0 - r1 * cos(az + half).toFloat())
            path.lineTo(c0 + r0 * sin(az + half).toFloat(), c0 - r0 * cos(az + half).toFloat())
            path.close()
            cv.drawPath(path, if (c.margin >= fade) green else yellow)
        }
        return bmp
    }

    private fun covSummary(cov: List<Cov>, l: Link, radius: Double, rays: Int, failed: Int): String {
        val solid = DoubleArray(rays) { radius }
        val usable = DoubleArray(rays) { radius }
        val doneS = BooleanArray(rays)
        val doneU = BooleanArray(rays)
        var wAll = 0.0
        var wSolid = 0.0
        var wUse = 0.0
        for (c in cov) {
            val i = Math.round(c.az * rays / 360.0).toInt() % rays
            if (!doneS[i] && c.margin < l.fadeDb) {
                solid[i] = c.r
                doneS[i] = true
            }
            if (!doneU[i] && c.margin < 0) {
                usable[i] = c.r
                doneU[i] = true
            }
            wAll += c.r
            if (c.margin >= l.fadeDb) wSolid += c.r
            if (c.margin >= 0) wUse += c.r
        }
        solid.sort()
        usable.sort()
        val sb = StringBuilder()
        sb.append("Coverage from A: %s on %s, receiver %s.\n".format(l.a.name, freqs[fIdx].second, l.b.name))
        sb.append("Reliable (green) out to about %.1f km in the median direction (best %.1f, worst %.1f).\n".format(
            solid[rays / 2] / 1000, solid[rays - 1] / 1000, solid[0] / 1000))
        sb.append("Usable (yellow) out to about %.1f km median (best %.1f, worst %.1f).\n".format(
            usable[rays / 2] / 1000, usable[rays - 1] / 1000, usable[0] / 1000))
        sb.append("%.0f%% of the circle is reliable, %.0f%% usable.\n".format(100 * wSolid / wAll, 100 * wUse / wAll))
        sb.append("Terrain only. Trees and buildings are covered by a flat %.0f dB allowance, so real shadows can be worse.".format(l.extraLossDb))
        if (failed > 0) sb.append("\nWarning: $failed terrain tiles didn't load (counted as sea level).")
        return sb.toString()
    }
}
