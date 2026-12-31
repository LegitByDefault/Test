package com.example.coverageplanner

import android.app.AlertDialog
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.text.InputType
import android.widget.EditText
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

internal class CovJob(val name: String, val lat: Double, val lon: Double, val tx: Equip, val rx: Equip, val twoWay: Boolean, val rel: Int, val use: Int)

internal val COV_MODES = listOf("from A", "from B", "two-way from A", "two-way from B", "both A and B (two colors)")
private val ORANGE = Color.rgb(245, 130, 20)
private val TEAL = Color.rgb(0, 196, 190)
private val MID_PURPLE = Color.rgb(171, 71, 188)
private val GREEN = Color.rgb(74, 20, 120)
private val YELLOW = Color.rgb(186, 140, 230)
private val CYAN = Color.rgb(190, 30, 110)
private val PURPLE = Color.rgb(245, 140, 180)

internal fun covZ(r: Double) = when {
    r <= 30000 -> 11
    r <= 75000 -> 10
    r <= 150000 -> 9
    else -> 8
}

internal fun MainActivity.radiusLabel(): String {
    val km = store.radiusKm
    return if (km <= 0) "Auto" else if (store.units == 0) "%.0f km".format(km) else "%.0f mi".format(km / 1.609344)
}

/** Pick the circle size. Auto = the transmitter's own horizon plus receivers up on high ground, never fixed. */
internal fun MainActivity.pickRadius(lat: Double, lon: Double, tx: Equip, rx: Equip, freq: Double): Double {
    if (store.radiusKm > 0) return store.radiusKm * 1000
    // how high does the transmitter really stand over its surroundings? sample coarse terrain around it
    var hEff = tx.heightM
    try {
        val z = 10
        val set = HashSet<Triple<Int, Int, Int>>()
        val c = dem.tileOf(lat, lon, z)
        for (dx in -1..1) for (dy in -1..1) set.add(Triple(z, (c.first + dx).coerceAtLeast(0), (c.second + dy).coerceAtLeast(0)))
        dem.prefetch(set) { _, _ -> }
        val e0 = dem.elev(lat, lon, z)
        if (!e0.isNaN()) {
            var s = 0.0
            var n = 0
            for (r in listOf(10000.0, 25000.0)) for (a in 0 until 360 step 45) {
                val p = Geo.dest(lat, lon, a.toDouble(), r)
                val e = dem.elev(p[0], p[1], z)
                if (!e.isNaN()) { s += e; n++ }
            }
            if (n > 0) hEff = max(tx.heightM, e0 + tx.heightM - s / n)
        }
    } catch (t: Throwable) {
    }
    val horizonKm = 4.12 * (sqrt(hEff) + sqrt(rx.heightM + 150.0))
    val budget = Prop.dbm(tx.powerW) + tx.gainDbi + rx.gainDbi - 1.0 - store.clutter - store.sens
    val fsKm = 10.0.pow((budget - 32.44 - 20 * log10(freq)) / 20)
    return min(horizonKm, fsKm).coerceIn(15.0, 150.0) * 1000
}

private fun MainActivity.cp() = getSharedPreferences("layout", android.content.Context.MODE_PRIVATE)
internal fun MainActivity.covFrom(): String = cp().getString("covFrom", "ME")!!
internal fun MainActivity.covLabel(): String {
    val from = covFrom()
    return (if (from == "ALL") "ALL RADIOS" else from.replace("team:", "").replace(",", ", ")) + if (cp().getBoolean("covTwo", false)) " (TWO-WAY)" else ""
}

internal fun MainActivity.showCoverageMode() {
    val s = spots().filter { it.key != "A" }
    val keys = listOf("ME") + s.map { it.key } + "TWO"
    val labels = listOf("ME (my radio)") + s.map { it.label } + "Two-way (both directions)"
    val before = covFrom().split(",")
    val on = BooleanArray(keys.size) { keys[it] in before || (keys[it] == "TWO" && cp().getBoolean("covTwo", false)) }
    fun save(from: String) {
        cp().edit().putString("covFrom", from).putBoolean("covTwo", on.last()).apply()
        refresh()
    }
    AlertDialog.Builder(this)
        .setTitle("Coverage from")
        .setMultiChoiceItems(labels.toTypedArray(), on) { _, i, v -> on[i] = v }
        .setPositiveButton("OK") { _, _ -> save(keys.filterIndexed { i, k -> on[i] && k != "TWO" }.joinToString(",").ifEmpty { "ME" }) }
        .setNeutralButton("ALL RADIOS") { _, _ -> save("ALL") }
        .setNegativeButton("Cancel", null)
        .show()
}

internal fun MainActivity.showRadius() {
    val mi = store.units != 0
    val unit = if (mi) "mi" else "km"
    val steps = if (mi) listOf(3, 5, 15, 30, 60, 100, 150) else listOf(5, 10, 25, 50, 100, 150, 250)
    val names = (listOf("Auto (sized to the radio's horizon, up to ${if (mi) "90 mi" else "150 km"})") + steps.map { "$it $unit" } + "Custom...").toTypedArray()
    // the setting is stored in kilometers whichever units are shown
    val vals = (listOf(0.0) + steps.map { if (mi) it * 1.609344 else it.toDouble() }).toDoubleArray()
    val cur = vals.indexOfFirst { Math.abs(it - store.radiusKm) < 0.01 }.let { if (it < 0) 8 else it }
    AlertDialog.Builder(this).setTitle("Coverage radius").setSingleChoiceItems(names, cur) { d, i ->
        d.dismiss()
        if (i < vals.size) {
            store.radiusKm = vals[i]
            refresh()
        } else {
            val e = EditText(this)
            e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL
            e.hint = if (store.units == 0) "kilometers" else "miles"
            AlertDialog.Builder(this).setTitle("Custom radius").setMessage("Any distance up to about ${if (mi) "250 mi" else "400 km"}. Big circles take longer and use coarser terrain.").setView(e)
                .setPositiveButton("OK") { _, _ ->
                    val v = e.text.toString().toDoubleOrNull()
                    if (v != null && v > 0) {
                        store.radiusKm = min(if (store.units == 0) v else v * 1.609344, 400.0)
                        refresh()
                    }
                }.setNegativeButton("Cancel", null).show()
        }
    }.setNegativeButton("Cancel", null).show()
}

internal fun MainActivity.coverage() {
    val base = link()
    val from = covFrom()
    val two = cp().getBoolean("covTwo", false)
    val picked = from.split(",")
    val all = spots()
    val sources = ArrayList<Pair<Spot?, DoubleArray>>()
    for (s in all) if (from == "ALL" || s.key in picked) sources.add(s to doubleArrayOf(s.lat, s.lon))
    // "ME", or nothing placed: use point A, else the phone's own position
    if (("ME" in picked && sources.none { it.first?.key == "A" }) || (from == "ALL" && map.a == null) || sources.isEmpty()) {
        val me = map.a ?: lastLoc?.let { doubleArrayOf(it.latitude, it.longitude) }
        if (me == null) {
            status.text = "Finding your location..."
            locate { coverage() }
            return
        }
        sources.add(0, null to me)
    }
    val jobs = sources.map { (spot, p) ->
        val mine = spot == null || spot.key == "A"
        val tx = if (mine) base.a else eq(radioName(spot!!.radio))
        CovJob(spot?.key?.removePrefix("team:") ?: "ME", p[0], p[1], tx, if (mine) base.b else base.a, two, GREEN, YELLOW)
    }
    runCoverage(ArrayList(jobs), base)
}

internal fun MainActivity.runCoverage(jobs: List<CovJob>, base: Link) {
    if (busy) return stillWorking()
    busy = true
    Thread {
        try {
            val ovs = ArrayList<Ov>()
            val sb = StringBuilder()
            for (job in jobs) {
                say("${job.name}: sizing the coverage circle...")
                val radius = pickRadius(job.lat, job.lon, job.tx, job.rx, base.freqMhz)
                var z = covZ(radius)
                var tiles: Set<Triple<Int, Int, Int>>?
                val latSpan = radius / 111320.0
                val lonSpan = radius / (111320.0 * cos(Math.toRadians(job.lat)))
                tiles = boxTiles(job.lat - latSpan, job.lat + latSpan, job.lon - lonSpan, job.lon + lonSpan, z)
                while (tiles == null && z > 6) {
                    z--
                    tiles = boxTiles(job.lat - latSpan, job.lat + latSpan, job.lon - lonSpan, job.lon + lonSpan, z)
                }
                val failed = dem.prefetch(tiles ?: emptySet()) { d, t -> say("${job.name}: terrain tiles $d/$t") }
                val elev = elevFn(z)
                val rays = if (radius <= 30000) 180 else 360
                val step = max(60.0, radius / 300)
                val link = Link(base.freqMhz, job.tx, job.rx, base.extraLossDb, base.feederDb, base.sensDbm, base.fadeDb, base.k)
                val cov = Prop.coverage(link, job.lat, job.lon, radius, rays, step, elev, { r ->
                    if (r % 10 == 0) say("${job.name}: computing coverage ${r * 100 / rays}%")
                }, job.twoWay)
                sb.append(covSummary(job, cov, link, radius, rays, failed)).append("\n")
                val ov = buildOverlay(cov, job.lat, job.lon, radius, step, rays, link.fadeDb, job.rel, job.use)
                ov.key = job.name
                ov.alt = buildOverlay(cov, job.lat, job.lon, radius, step, rays, link.fadeDb, CYAN, PURPLE).bmp
                ovs.add(ov)
            }
            runOnUiThread {
                try {
                    map.fadeDb = base.fadeDb
                    map.overlays = ovs
                    status.text = sb.toString().trim()
                } catch (t: Throwable) {
                    status.text = "Couldn't draw the result: " + t.message
                }
            }
        } catch (t: Throwable) {
            say("Coverage failed: " + t.message)
        } finally {
            busy = false
        }
    }.start()
}

private fun buildOverlay(cov: List<Cov>, lat0: Double, lon0: Double, radius: Double, step: Double, rays: Int, fade: Double, rel: Int, use: Int): Ov {
    val latRad = Math.toRadians(lat0)
    var oz = 11
    while (oz > 5 && 2 * radius / (156543.03392 * cos(latRad) / (1 shl oz)) > 2300) oz--
    val zd = oz.toDouble()
    var minX = Double.MAX_VALUE
    var maxX = -Double.MAX_VALUE
    var minY = Double.MAX_VALUE
    var maxY = -Double.MAX_VALUE
    for (a in 0 until 360 step 4) {
        val p = Geo.dest(lat0, lon0, a.toDouble(), radius * 1.03)
        val x = worldX(p[1], zd)
        val y = worldY(p[0], zd)
        minX = min(minX, x); maxX = max(maxX, x); minY = min(minY, y); maxY = max(maxY, y)
    }
    val x0 = floor(minX) - 2
    val y0 = floor(minY) - 2
    val bmp = Bitmap.createBitmap((ceil(maxX - minX) + 4).toInt(), (ceil(maxY - minY) + 4).toInt(), Bitmap.Config.ARGB_8888)
    val cv = Canvas(bmp)
    val pr = Paint().apply { color = rel }
    val pu = Paint().apply { color = use }
    val path = Path()
    val halfDeg = 180.0 / rays * 1.05
    fun pt(az: Double, r: Double): FloatArray {
        val p = Geo.dest(lat0, lon0, az, r)
        return floatArrayOf((worldX(p[1], zd) - x0).toFloat(), (worldY(p[0], zd) - y0).toFloat())
    }
    for (c in cov) {
        if (c.margin < 0) continue
        val p1 = pt(c.az - halfDeg, c.r - step / 2)
        val p2 = pt(c.az - halfDeg, c.r + step / 2)
        val p3 = pt(c.az + halfDeg, c.r + step / 2)
        val p4 = pt(c.az + halfDeg, c.r - step / 2)
        path.reset()
        path.moveTo(p1[0], p1[1])
        path.lineTo(p2[0], p2[1])
        path.lineTo(p3[0], p3[1])
        path.lineTo(p4[0], p4[1])
        path.close()
        cv.drawPath(path, if (c.margin >= fade) pr else pu)
    }
    return Ov(bmp, x0, y0, oz)
}

private fun MainActivity.covSummary(job: CovJob, cov: List<Cov>, l: Link, radius: Double, rays: Int, failed: Int): String {
    val solid = DoubleArray(rays) { radius }
    val usable = DoubleArray(rays) { radius }
    val doneS = BooleanArray(rays)
    val doneU = BooleanArray(rays)
    var wAll = 0.0
    var wSolid = 0.0
    var wUse = 0.0
    for (c in cov) {
        val i = Math.round(c.az * rays / 360.0).toInt() % rays
        if (!doneS[i] && c.margin < l.fadeDb) { solid[i] = c.r; doneS[i] = true }
        if (!doneU[i] && c.margin < 0) { usable[i] = c.r; doneU[i] = true }
        wAll += c.r
        if (c.margin >= l.fadeDb) wSolid += c.r
        if (c.margin >= 0) wUse += c.r
    }
    solid.sort()
    usable.sort()
    val sb = StringBuilder()
    sb.append("${job.name}: ${if (job.twoWay) "two-way " else ""}${job.tx.name} on ${freqs[store.fIdx].second}, other end ${job.rx.name}. Circle ${fd(radius)}${if (store.radiusKm <= 0) " (auto)" else ""}.\n")
    sb.append("Reliable out to about ${fd(solid[rays / 2])} median (best ${fd(solid[rays - 1])}, worst ${fd(solid[0])}); usable ${fd(usable[rays / 2])} median (best ${fd(usable[rays - 1])}).\n")
    sb.append("%.0f%% of the circle reliable, %.0f%% usable.".format(100 * wSolid / wAll, 100 * wUse / wAll))
    if (failed > 0) sb.append(" Warning: $failed terrain tiles missing.")
    return sb.toString()
}
