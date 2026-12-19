package com.example.coverageplanner

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ContentValues
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min

internal const val REPEATER_EQ = "Repeater 50 W, 30 m"

internal fun MainActivity.elevFn(z: Int): (Double, Double) -> Double = { la, lo ->
    val e = dem.elev(la, lo, z)
    if (e.isNaN()) 0.0 else e
}

internal fun MainActivity.boxTiles(latMin: Double, latMax: Double, lonMin: Double, lonMax: Double, z: Int): Set<Triple<Int, Int, Int>>? {
    val t0 = dem.tileOf(latMax, lonMin, z)
    val t1 = dem.tileOf(latMin, lonMax, z)
    if ((t1.first - t0.first + 1).toLong() * (t1.second - t0.second + 1) > 600) return null
    val set = HashSet<Triple<Int, Int, Int>>()
    for (x in t0.first..t1.first) for (y in t0.second..t1.second) set.add(Triple(z, x, y))
    return set
}

private fun hm(h: Double): String {
    val m = Math.round(h * 60).toInt()
    return if (m >= 60) "${m / 60} h ${m % 60} min" else "$m min"
}

// ---------- menu ----------
internal fun MainActivity.showTools() {
    val items = arrayOf(
        "Route comms check (A = base, plus a drawn route)",
        "Route: undo last point",
        "Route: clear",
        "Relay spot finder (when A and B can't hear each other)",
        "Team link matrix (who can reach whom)",
        "Antenna height what-if",
        "Trip info: daylight and route numbers",
        "Export GPX (markers, repeaters, route)",
        "Share GPX",
        "Import GPX"
    )
    AlertDialog.Builder(this).setTitle("Tools").setItems(items) { _, i ->
        when (i) {
            0 -> routeCheck()
            1 -> {
                if (route.isNotEmpty()) route.removeAt(route.size - 1)
                store.saveRoute(route)
                routeChanged()
            }
            2 -> {
                route.clear()
                store.saveRoute(route)
                routeChanged()
            }
            3 -> relayFinder()
            4 -> teamMatrix()
            5 -> showWhatIf()
            6 -> tripInfo()
            7 -> exportGpx(false)
            8 -> exportGpx(true)
            else -> startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 41)
        }
    }.show()
}

internal fun MainActivity.routeChanged() {
    map.route = route
    map.routeData = null
    routeView.data = null
    map.invalidate()
}

// ---------- route comms check ----------
internal fun MainActivity.routeCheck() {
    val a = map.a
    if (a == null) {
        status.text = "Set A first. It's the base, vehicle or repeater the hiker talks to."
        return
    }
    if (route.size < 2) {
        status.text = "Draw a route first: set Tap sets to route and tap along the path, or import a GPX."
        return
    }
    if (busy) return
    busy = true
    val link = link()
    val pts = route.toList()
    Thread {
        try {
            var latMin = a[0]
            var latMax = a[0]
            var lonMin = a[1]
            var lonMax = a[1]
            for (p in pts) {
                latMin = min(latMin, p[0]); latMax = max(latMax, p[0])
                lonMin = min(lonMin, p[1]); lonMax = max(lonMax, p[1])
            }
            val spanKm = max((latMax - latMin) * 111.0, (lonMax - lonMin) * 111.0 * cos(Math.toRadians(a[0])))
            val z = if (spanKm < 25) 12 else 11
            val tiles = boxTiles(latMin - 0.01, latMax + 0.01, lonMin - 0.02, lonMax + 0.02, z)
            if (tiles == null) {
                say("That route is too spread out to check in one go. Try a shorter section.")
                return@Thread
            }
            val failed = dem.prefetch(tiles) { d, t -> say("Terrain tiles $d/$t") }
            val elev = elevFn(z)
            say("Checking radio contact along the route...")
            val rd = Trip.sample(pts, 300, elev)
            val m = DoubleArray(rd.lat.size)
            for (i in m.indices) {
                val dd = Geo.dist(a[0], a[1], rd.lat[i], rd.lon[i])
                m[i] = if (dd < 40) 99.0 else Prop.analyze(link, a[0], a[1], rd.lat[i], rd.lon[i], elev).let { min(it.marginAB, it.marginBA) }
            }
            rd.margin = m
            val st = Trip.stats(rd)
            val n = m.size
            val good = m.count { it >= link.fadeDb } * 100.0 / n
            val use = m.count { it >= 0 && it < link.fadeDb } * 100.0 / n
            val dead = 100.0 - good - use
            var bestLen = 0.0
            var bestAt = 0.0
            var runStart = -1
            for (i in 0 until n) {
                if (m[i] < 0) {
                    if (runStart < 0) runStart = i
                    val len = rd.d[i] - rd.d[runStart]
                    if (len > bestLen) { bestLen = len; bestAt = rd.d[runStart] }
                } else runStart = -1
            }
            val firstLoss = (0 until n).firstOrNull { m[it] < 0 }
            val sb = StringBuilder()
            sb.append("Route ${fd(rd.total)}, climb +${fh(st[0])}, descent -${fh(st[1])}, about ${hm(Trip.hours(rd))} on trail.\n")
            sb.append("Contact with A (${link.a.name} to ${link.b.name}): reliable %.0f%%, usable %.0f%%, none %.0f%% of the way.\n".format(good, use, dead))
            if (firstLoss == null) sb.append("Contact holds the whole way.")
            else sb.append("First loss of contact ${fd(rd.d[firstLoss])} along. Longest dead stretch ${fd(bestLen)}, starting ${fd(bestAt)} along.")
            if (failed > 0) sb.append("\nWarning: $failed terrain tiles are missing (counted as sea level).")
            val info = "+${fh(st[0])} / -${fh(st[1])}   green = reliable, yellow = usable, red = none"
            runOnUiThread {
                routeView.fade = link.fadeDb
                routeView.info = info
                routeView.data = rd
                map.fadeDb = link.fadeDb
                map.routeData = rd
                showRouteView()
                map.invalidate()
                status.text = sb.toString()
            }
        } catch (t: Throwable) {
            say("Route check failed: " + t.message)
        } finally {
            busy = false
        }
    }.start()
}

// ---------- relay spot finder ----------
internal fun MainActivity.relayFinder() {
    val a = map.a
    val b = map.b
    if (a == null || b == null) {
        status.text = "Set both A and B first."
        return
    }
    if (busy) return
    busy = true
    val base = link()
    Thread {
        try {
            class Cand(val lat: Double, val lon: Double) {
                var m1 = 0.0
                var m2 = 0.0
                var e = 0.0
                val score get() = min(m1, m2)
            }
            val dTot = Geo.dist(a[0], a[1], b[0], b[1])
            val brg = Geo.bearing(a[0], a[1], b[0], b[1])
            val half = min(dTot * 0.5, 15000.0)
            val nT = 25
            val nL = 21
            val cands = ArrayList<Cand>()
            for (i in 0 until nT) {
                val c0 = Geo.dest(a[0], a[1], brg, dTot * (0.04 + 0.92 * i / (nT - 1)))
                for (j in 0 until nL) {
                    val off = (j - (nL - 1) / 2.0) / ((nL - 1) / 2.0) * half
                    val p = if (off >= 0) Geo.dest(c0[0], c0[1], brg + 90, off) else Geo.dest(c0[0], c0[1], brg - 90, -off)
                    cands.add(Cand(p[0], p[1]))
                }
            }
            var latMin = min(a[0], b[0]); var latMax = max(a[0], b[0]); var lonMin = min(a[1], b[1]); var lonMax = max(a[1], b[1])
            for (c in cands) {
                latMin = min(latMin, c.lat); latMax = max(latMax, c.lat); lonMin = min(lonMin, c.lon); lonMax = max(lonMax, c.lon)
            }
            val tiles = boxTiles(latMin - 0.01, latMax + 0.01, lonMin - 0.02, lonMax + 0.02, 11)
            if (tiles == null) {
                say("A and B are too far apart for the relay finder. Try a shorter hop.")
                return@Thread
            }
            dem.prefetch(tiles) { d, t -> say("Terrain tiles $d/$t") }
            val elev = elevFn(11)
            say("Searching for relay spots...")
            val relay = base.b
            val l1 = Link(base.freqMhz, base.a, relay, base.extraLossDb, base.feederDb, base.sensDbm, base.fadeDb, base.k)
            val l2 = Link(base.freqMhz, relay, base.b, base.extraLossDb, base.feederDb, base.sensDbm, base.fadeDb, base.k)
            val direct = Prop.analyze(base, a[0], a[1], b[0], b[1], elev).let { min(it.marginAB, it.marginBA) }
            for (c in cands) {
                c.m1 = Prop.analyze(l1, a[0], a[1], c.lat, c.lon, elev).let { min(it.marginAB, it.marginBA) }
                c.m2 = Prop.analyze(l2, c.lat, c.lon, b[0], b[1], elev).let { min(it.marginAB, it.marginBA) }
                c.e = elev(c.lat, c.lon)
            }
            val sorted = cands.sortedByDescending { it.score + it.e * 0.001 }
            val picks = ArrayList<Cand>()
            val sep = max(500.0, dTot / 20)
            for (c in sorted) {
                if (picks.size >= 5) break
                if (picks.none { Geo.dist(it.lat, it.lon, c.lat, c.lon) < sep }) picks.add(c)
            }
            runOnUiThread {
                val box = vbox()
                box.addView(label("Direct A to B margin: %.0f dB. Relay spots below use ${relay.name} at the relay. Margin is the weaker direction of each hop.".format(direct)))
                lateinit var d: AlertDialog
                for ((i, c) in picks.withIndex()) {
                    val txt = "#${i + 1}  ${fh(c.e)} high  \u2022  A\u2194relay %.0f dB  \u2022  relay\u2194B %.0f dB  \u2022  ${fd(Geo.dist(a[0], a[1], c.lat, c.lon))} from A".format(c.m1, c.m2)
                    val btn = button(txt) {
                        d.dismiss()
                        var t = types.firstOrNull { it.name == "Relay site" }
                        if (t == null) {
                            t = MType((types.maxOfOrNull { it.id } ?: 0) + 1, "Relay site", Color.rgb(0, 188, 212))
                            types.add(t)
                            store.saveTypes(types)
                        }
                        marks.add(Mark(System.currentTimeMillis(), "Relay #${i + 1}", t.id, c.lat, c.lon, "A\u2194relay %.0f dB, relay\u2194B %.0f dB".format(c.m1, c.m2)))
                        store.saveMarks(marks)
                        pushMarks()
                        map.centerOn(c.lat, c.lon, max(map.zoom, 12.0))
                        status.text = "Dropped marker Relay #${i + 1}. Tap it to set it as A or B and re-check the hops."
                    }
                    btn.setTextColor(marginColor(c.score, base.fadeDb))
                    box.addView(btn)
                }
                if (picks.isEmpty()) box.addView(label("No candidate spots found."))
                box.addView(label("Tap a spot to drop a marker there. Green = both hops reliable, yellow = usable, red = still not enough."))
                d = dialog("Relay spots", box, "Close")
                status.text = "Relay search done."
            }
        } catch (t: Throwable) {
            say("Relay search failed: " + t.message)
        } finally {
            busy = false
        }
    }.start()
}

// ---------- team link matrix ----------
internal fun MainActivity.teamMatrix() {
    if (marks.size < 2) {
        status.text = "Drop at least 2 markers first (one per radio): set Tap sets to marker."
        return
    }
    val c = vbox()
    c.addView(label("Tick the markers that are radios (up to 8) and set each one's radio. Repeater and station markers work too."))
    val checks = ArrayList<Pair<CheckBox, Mark>>()
    for (m in marks.sortedBy { it.name.lowercase() }) {
        val cb = CheckBox(this)
        cb.text = m.name
        c.addView(cb)
        val b = button(m.radio) {}
        b.setOnClickListener {
            val names = equips().map { it.name }
            m.radio = names[(names.indexOf(m.radio) + 1) % names.size]
            b.text = m.radio
            store.saveMarks(marks)
        }
        c.addView(b)
        checks.add(Pair(cb, m))
    }
    dialog("Team link matrix", c, "Compute", {
        val sel = checks.filter { it.first.isChecked }.map { it.second }.take(8)
        if (sel.size < 2) Toast.makeText(this, "Tick at least 2 markers", Toast.LENGTH_SHORT).show() else computeMatrix(sel)
    }, "Cancel")
}

private fun MainActivity.computeMatrix(sel: List<Mark>) {
    if (busy) return
    busy = true
    val base = link()
    Thread {
        try {
            var maxD = 0.0
            val set = HashSet<Triple<Int, Int, Int>>()
            for (i in sel.indices) for (j in i + 1 until sel.size) maxD = max(maxD, Geo.dist(sel[i].lat, sel[i].lon, sel[j].lat, sel[j].lon))
            val z = if (maxD < 15000) 12 else 11
            for (i in sel.indices) {
                for (j in i + 1 until sel.size) {
                    val d = Geo.dist(sel[i].lat, sel[i].lon, sel[j].lat, sel[j].lon)
                    val brg = Geo.bearing(sel[i].lat, sel[i].lon, sel[j].lat, sel[j].lon)
                    val steps = (d / 400).toInt().coerceAtLeast(2)
                    for (k in 0..steps) {
                        val p = Geo.dest(sel[i].lat, sel[i].lon, brg, d * k / steps)
                        val t = dem.tileOf(p[0], p[1], z)
                        set.add(Triple(z, t.first, t.second))
                    }
                }
            }
            if (set.size > 600) {
                say("That team is spread over too much ground for one check.")
                return@Thread
            }
            dem.prefetch(set) { d, t -> say("Terrain tiles $d/$t") }
            val elev = elevFn(z)
            val n = sel.size
            val mat = Array(n) { DoubleArray(n) { 99.0 } }
            for (i in 0 until n) {
                for (j in i + 1 until n) {
                    val l = Link(base.freqMhz, eq(sel[i].radio), eq(sel[j].radio), base.extraLossDb, base.feederDb, base.sensDbm, base.fadeDb, base.k)
                    val r = Prop.analyze(l, sel[i].lat, sel[i].lon, sel[j].lat, sel[j].lon, elev)
                    val m = min(r.marginAB, r.marginBA)
                    mat[i][j] = m
                    mat[j][i] = m
                }
            }
            // who is connected to whom (usable links), through relays
            val comp = IntArray(n) { it }
            fun find(x: Int): Int { var y = x; while (comp[y] != y) y = comp[y]; return y }
            for (i in 0 until n) for (j in i + 1 until n) if (mat[i][j] >= 0) comp[find(i)] = find(j)
            val groups = (0 until n).groupBy { find(it) }.values
            runOnUiThread {
                val box = vbox()
                val tl = TableLayout(this)
                val hdr = TableRow(this)
                hdr.addView(TextView(this))
                for (m in sel) hdr.addView(TextView(this).also { it.text = m.name.take(7); it.textSize = 11f; it.setPadding(px(4), 0, px(4), 0) })
                tl.addView(hdr)
                for (i in 0 until n) {
                    val r = TableRow(this)
                    r.addView(TextView(this).also { it.text = sel[i].name.take(7); it.textSize = 11f; it.setPadding(0, 0, px(6), 0) })
                    for (j in 0 until n) {
                        val cell = TextView(this)
                        cell.textSize = 12f
                        cell.gravity = Gravity.CENTER
                        cell.setPadding(px(6), px(6), px(6), px(6))
                        if (i == j) cell.text = "-" else {
                            cell.text = "%+.0f".format(mat[i][j])
                            cell.setBackgroundColor(marginColor(mat[i][j], base.fadeDb))
                            cell.setTextColor(Color.BLACK)
                        }
                        r.addView(cell)
                    }
                    tl.addView(r)
                }
                box.addView(tl)
                var s = "Numbers are margin in dB for the weaker direction. Green = reliable, yellow = usable, red = can't talk directly.\n"
                if (groups.size == 1) s += "Everyone can be reached, directly or by relaying through someone."
                else {
                    s += "The team splits into ${groups.size} groups that can't reach each other:\n"
                    for (g in groups) s += "\u2022 " + g.joinToString(", ") { sel[it].name } + "\n"
                }
                box.addView(label(s, 12f))
                dialog("Link matrix", box, "Close")
                status.text = "Link matrix done."
            }
        } catch (t: Throwable) {
            say("Matrix failed: " + t.message)
        } finally {
            busy = false
        }
    }.start()
}

// ---------- height what-if ----------
internal fun MainActivity.pathZ(d: Double) = if (d < 15000) 12 else 11

internal fun MainActivity.liveAnalyze(out: TextView?) {
    val a = map.a
    val b = map.b
    if (a == null || b == null) {
        out?.text = "Set A and B on the map to see the path update live."
        return
    }
    val link = link()
    val res = Prop.analyze(link, a[0], a[1], b[0], b[1], elevFn(pathZ(Geo.dist(a[0], a[1], b[0], b[1]))))
    profile.res = res
    showProfileView()
    out?.text = "${res.verdict}: A\u2192B margin %.0f dB, B\u2192A %.0f dB".format(res.marginAB, res.marginBA)
}

internal fun MainActivity.showWhatIf() {
    val c = vbox()
    val out = label("", 13f)
    val la = label("")
    val lb = label("")
    val sa = SeekBar(this)
    val sb = SeekBar(this)
    sa.max = 79
    sb.max = 79
    fun h(p: Int) = 0.5 + 0.5 * p
    sa.progress = (((ovHA ?: eq(store.eqA).heightM) - 0.5) / 0.5).toInt().coerceIn(0, 79)
    sb.progress = (((ovHB ?: eq(store.eqB).heightM) - 0.5) / 0.5).toInt().coerceIn(0, 79)
    fun text() {
        la.text = "A antenna height: ${fh(ovHA ?: eq(store.eqA).heightM)}  (radio default ${fh(eq(store.eqA).heightM)})"
        lb.text = "B antenna height: ${fh(ovHB ?: eq(store.eqB).heightM)}  (radio default ${fh(eq(store.eqB).heightM)})"
    }
    text()
    sa.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
            if (u) { ovHA = h(p); text(); liveAnalyze(out) }
        }
        override fun onStartTrackingTouch(s: SeekBar?) {}
        override fun onStopTrackingTouch(s: SeekBar?) {}
    })
    sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
        override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) {
            if (u) { ovHB = h(p); text(); liveAnalyze(out) }
        }
        override fun onStartTrackingTouch(s: SeekBar?) {}
        override fun onStopTrackingTouch(s: SeekBar?) {}
    })
    c.addView(label("Slide to raise or lower an antenna (a mast, a pole, standing on a rock). The profile above updates live. Run coverage afterwards to repaint the map with these heights."))
    c.addView(la)
    c.addView(sa)
    c.addView(lb)
    c.addView(sb)
    c.addView(out)
    c.addView(button("Back to each radio's own height") {
        ovHA = null
        ovHB = null
        sa.progress = (((eq(store.eqA).heightM) - 0.5) / 0.5).toInt().coerceIn(0, 79)
        sb.progress = (((eq(store.eqB).heightM) - 0.5) / 0.5).toInt().coerceIn(0, 79)
        text()
        liveAnalyze(out)
    })
    val d = dialog("Antenna height what-if", c, "Done")
    d.window?.setGravity(Gravity.BOTTOM)
    d.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    d.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
    liveAnalyze(out)
}

// ---------- trip info ----------
internal fun MainActivity.tripInfo() {
    val a = map.a
    val lat = a?.get(0) ?: map.cLat
    val lon = a?.get(1) ?: map.cLon
    val cal = Calendar.getInstance()
    cal.set(Calendar.HOUR_OF_DAY, 12)
    cal.set(Calendar.MINUTE, 0)
    cal.set(Calendar.SECOND, 0)
    cal.set(Calendar.MILLISECOND, 0)
    val s = Trip.sun(lat, lon, cal.timeInMillis)
    val tf = SimpleDateFormat("h:mm a", Locale.US)
    fun t(v: Long?) = if (v == null) "-" else tf.format(Date(v))
    val sb = StringBuilder()
    sb.append("DAYLIGHT (${if (a != null) "at A" else "at the map center"}, today, your phone's time zone)\n")
    sb.append("Sunrise ${t(s.rise)}   Sunset ${t(s.set)}\n")
    if (s.rise != null && s.set != null) sb.append("Daylight ${hm((s.set - s.rise) / 3600000.0)}\n")
    sb.append("First light ${t(s.dawn)}   Last light ${t(s.dusk)}  (civil twilight)\n")
    if (s.note.isNotEmpty()) sb.append(s.note + "\n")
    val lastLight = s.dusk ?: s.set
    if (route.size < 2) {
        sb.append("\nDraw a route (Tap sets: route) to add distance, climb and walking time.")
        dialog("Trip info", vbox().also { it.addView(label(sb.toString())) }, "Close")
        return
    }
    if (busy) return
    busy = true
    val pts = route.toList()
    Thread {
        try {
            var latMin = pts[0][0]; var latMax = latMin; var lonMin = pts[0][1]; var lonMax = lonMin
            for (p in pts) { latMin = min(latMin, p[0]); latMax = max(latMax, p[0]); lonMin = min(lonMin, p[1]); lonMax = max(lonMax, p[1]) }
            val spanKm = max((latMax - latMin) * 111.0, (lonMax - lonMin) * 111.0 * cos(Math.toRadians(latMin)))
            val z = if (spanKm < 25) 12 else 11
            val tiles = boxTiles(latMin - 0.01, latMax + 0.01, lonMin - 0.02, lonMax + 0.02, z)
            if (tiles != null) dem.prefetch(tiles) { d, tt -> say("Terrain tiles $d/$tt") }
            val rd = Trip.sample(pts, 400, elevFn(z))
            val st = Trip.stats(rd)
            val hrs = Trip.hours(rd)
            sb.append("\nROUTE\n")
            sb.append("Distance ${fd(rd.total)}\nClimb +${fh(st[0])}, descent -${fh(st[1])}\nHighest ${fh(st[3])}, lowest ${fh(st[2])}\n")
            sb.append("Walking time on a trail: about ${hm(hrs)} (Tobler's hiking function). Add time for a heavy pack, snow, brush or no trail.\n")
            if (lastLight != null) {
                val leave = lastLight - (hrs * 3600000).toLong()
                sb.append("To finish by last light (${tf.format(Date(lastLight))}), start by ${tf.format(Date(leave))}.")
            }
            runOnUiThread {
                status.text = "Trip info ready."
                dialog("Trip info", vbox().also { it.addView(label(sb.toString())) }, "Close")
            }
        } catch (t: Throwable) {
            say("Trip info failed: " + t.message)
        } finally {
            busy = false
        }
    }.start()
}

// ---------- GPX ----------
internal fun MainActivity.exportGpx(share: Boolean) {
    try {
        val xml = Gpx.write(marks, types.associateBy { it.id }, route, reps)
        val name = "CoveragePlanner_" + SimpleDateFormat("yyyyMMdd_HHmm", Locale.US).format(Date()) + ".gpx"
        val v = ContentValues()
        v.put(MediaStore.Downloads.DISPLAY_NAME, name)
        v.put(MediaStore.Downloads.MIME_TYPE, "application/gpx+xml")
        v.put(MediaStore.Downloads.RELATIVE_PATH, "Download/CoveragePlanner")
        val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
        contentResolver.openOutputStream(uri)!!.use { it.write(xml.toByteArray()) }
        status.text = "Saved Downloads/CoveragePlanner/$name (${marks.size} markers, ${reps.size} repeaters, ${route.size} route points)."
        if (share) {
            val i = Intent(Intent.ACTION_SEND)
            i.type = "application/gpx+xml"
            i.putExtra(Intent.EXTRA_STREAM, uri)
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(i, "Share GPX"))
        }
    } catch (t: Throwable) {
        status.text = "GPX export failed: " + t.message
    }
}

internal fun MainActivity.handleResult(req: Int, res: Int, data: Intent?) {
    val uri: Uri = data?.data ?: return
    if (res != android.app.Activity.RESULT_OK) return
    if (req == 41) {
        try {
            val g = contentResolver.openInputStream(uri)!!.use { Gpx.parse(it) }
            for (w in g.wpts) {
                val t = types.firstOrNull { it.name.equals(w.type, true) } ?: types[0]
                marks.add(Mark(System.currentTimeMillis() + marks.size, w.name.ifEmpty { t.name }, t.id, w.lat, w.lon, w.desc))
            }
            store.saveMarks(marks)
            pushMarks()
            if (g.route.size > 1) {
                route.clear()
                route.addAll(g.route)
                store.saveRoute(route)
                routeChanged()
                map.centerOn(g.route[0][0], g.route[0][1], 12.0)
            } else if (g.wpts.isNotEmpty()) map.centerOn(g.wpts[0].lat, g.wpts[0].lon, 12.0)
            status.text = "Imported ${g.wpts.size} waypoints and a ${g.route.size}-point route."
        } catch (t: Throwable) {
            status.text = "GPX import failed: " + t.message
        }
    } else if (req == 42) {
        try {
            val text = contentResolver.openInputStream(uri)!!.use { it.readBytes().toString(Charsets.UTF_8) }
            val (list, skipped) = RepCsv.parse(text, "CSV")
            reps.addAll(list)
            store.saveReps(reps)
            pushReps()
            if (list.isNotEmpty()) map.centerOn(list[0].lat, list[0].lon, 9.0)
            status.text = "Imported ${list.size} repeaters." + if (skipped > 0) " Skipped $skipped rows with no coordinates or frequency." else ""
        } catch (t: Throwable) {
            status.text = "CSV import failed: " + t.message
        }
    }
}

// ---------- repeaters ----------
internal fun MainActivity.showRepeaters() {
    val c = vbox()
    lateinit var d: AlertDialog
    c.addView(label("${reps.size} repeaters saved. Showing the 30 nearest the center of the map."))
    val f = input("Filter by name, callsign or city", "", 0)
    c.addView(f)
    val list = LinearLayout(this)
    list.orientation = LinearLayout.VERTICAL
    c.addView(list)
    fun fill() {
        list.removeAllViews()
        val q = f.text.toString().trim().lowercase()
        val items = reps.filter { q.isEmpty() || it.name.lowercase().contains(q) || it.call.lowercase().contains(q) || it.city.lowercase().contains(q) }
            .sortedBy { Geo.dist(map.cLat, map.cLon, it.lat, it.lon) }.take(30)
        for (r in items) {
            val txt = "${r.call.ifEmpty { r.name }}  \u2022  %.4f MHz  \u2022  ${r.tone.ifEmpty { "no tone" }}  \u2022  ${fd(Geo.dist(map.cLat, map.cLon, r.lat, r.lon))}".format(r.outMhz)
            list.addView(button(txt) { d.dismiss(); showRepDialog(r) })
        }
        if (items.isEmpty()) list.addView(label("Nothing yet. Import a CSV or add one by hand."))
    }
    f.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) { fill() }
    })
    fill()
    c.addView(button("Import CSV file (needs a latitude and longitude column)") {
        d.dismiss()
        startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 42)
    })
    c.addView(button("Add a repeater by hand") { d.dismiss(); showAddRepeater() })
    c.addView(button("myGMRS: sign in and download") { d.dismiss(); showMyGmrs() })
    c.addView(button("Delete all repeaters") {
        confirm("Delete all ${reps.size} repeaters?", "Delete") {
            reps.clear()
            store.saveReps(reps)
            pushReps()
        }
    })
    d = dialog("Repeaters", c, "Close")
}

internal fun MainActivity.pushReps() {
    map.reps = reps
    map.invalidate()
}

internal fun MainActivity.showAddRepeater() {
    val c = vbox()
    val call = input("Callsign (e.g. WQXX123)", "", 0)
    val name = input("Name / site", "", 0)
    val out = input("Output MHz (what you listen on)", "462.675", 1)
    val inp = input("Input MHz (what you transmit on)", "467.675", 1)
    val tone = input("Tone (e.g. 141.3)", "", 0)
    val pos = input("Coordinates (leave blank to use the center of the map)", "", 0)
    c.addView(call); c.addView(name); c.addView(out); c.addView(inp); c.addView(tone); c.addView(pos)
    dialog("Add repeater", c, "Save", {
        val p = if (pos.text.isBlank()) LL(map.cLat, map.cLon) else Coords.parse(pos.text.toString(), map.cLat, map.cLon)
        if (p == null) {
            Toast.makeText(this, "Couldn't read those coordinates", Toast.LENGTH_LONG).show()
        } else {
            val fo = out.text.toString().toDoubleOrNull() ?: 0.0
            reps.add(Rep(System.currentTimeMillis(), name.text.toString().ifBlank { call.text.toString().ifBlank { "Repeater" } }, call.text.toString().trim(),
                fo, inp.text.toString().toDoubleOrNull() ?: 0.0, tone.text.toString().trim(), p.lat, p.lon, "", "", "manual"))
            store.saveReps(reps)
            pushReps()
        }
    }, "Cancel")
}

internal fun MainActivity.showRepDialog(r: Rep) {
    val c = vbox()
    lateinit var d: AlertDialog
    c.addView(label("%s\nOutput %.4f MHz, input %.4f MHz\nTone: %s\n%s\n%s\nSource: %s".format(
        r.call.ifEmpty { r.name }, r.outMhz, r.inMhz, r.tone.ifEmpty { "none listed" }, Coords.format(r.lat, r.lon, store.coordFmt),
        (r.city + " " + r.note).trim(), r.source)))
    c.addView(button("Show coverage from this repeater") {
        d.dismiss()
        store.eqA = REPEATER_EQ
        store.covMode = 0
        setPoint('A', r.lat, r.lon, true)
        refresh()
        coverage()
    })
    c.addView(button("Use as A (repeater site)") {
        d.dismiss()
        store.eqA = REPEATER_EQ
        setPoint('A', r.lat, r.lon, true)
        refresh()
    })
    c.addView(button("Center the map here") { d.dismiss(); map.centerOn(r.lat, r.lon, max(map.zoom, 11.0)) })
    c.addView(button("Copy for programming a radio") {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("repeater",
            "%s RX %.4f TX %.4f tone %s".format(r.call.ifEmpty { r.name }, r.outMhz, r.inMhz, r.tone.ifEmpty { "none" })))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    })
    c.addView(button("Delete this repeater") {
        d.dismiss()
        reps.remove(r)
        store.saveReps(reps)
        pushReps()
    })
    d = dialog("Repeater", c, "Close")
}

internal fun MainActivity.showMyGmrs() {
    val c = vbox()
    val form = "App name: Coverage Planner\n" +
        "Description: Personal Android app that plots GMRS repeater coverage on terrain maps using my own myGMRS account. Read-only access to repeater listings.\n" +
        "Platform: Android (public client, OAuth 2.0 authorization code with PKCE)\n" +
        "Redirect URI: com.example.coverageplanner://mygmrs"
    c.addView(label("myGMRS now has an official developer API with OAuth sign-in. You sign in on myGMRS's own page, so this app never sees your password.\n\n" +
        "Status: this app still needs to be registered with myGMRS. It's a short free form.\n\n" +
        "1. Tap Copy form answers, then Open registration page and paste them in.\n" +
        "2. When they send you a client ID, give it to me along with what their docs say about the repeater endpoints, and I'll finish the sign-in and download.\n\n" +
        "Until then, repeaters work from CSV import or by hand, and the full library still plugs into coverage, markers and GPX."))
    c.addView(button("Copy form answers") {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("myGMRS form", form))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    })
    c.addView(button("Open registration page") {
        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://developers.mygmrs.com/getting-started")))
    })
    dialog("myGMRS", c, "Close")
}
