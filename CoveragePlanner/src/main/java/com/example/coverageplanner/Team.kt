package com.example.coverageplanner

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Color
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TableLayout
import android.widget.TableRow
import android.widget.TextView
import android.widget.Toast
import kotlin.math.max
import kotlin.math.min

internal class Part(val name: String, val lat: Double, val lon: Double, val eq: Equip, val kind: Char, val id: Long)

private fun Equip.at(h: Double?) = if (h == null) this else Equip(name, powerW, h, gainDbi)

private val TEAM_COLORS = listOf(
    Pair(Color.rgb(50, 210, 80), Color.rgb(245, 215, 40)),
    Pair(Color.rgb(0, 188, 212), Color.rgb(171, 71, 188)),
    Pair(Color.rgb(255, 112, 67), Color.rgb(255, 193, 77)),
    Pair(Color.rgb(124, 77, 255), Color.rgb(186, 166, 230))
)

internal fun MainActivity.pathZ(d: Double) = if (d < 15000) 12 else 11

/** Every radio on the map: A, B, markers ticked as radios, and (optionally) saved repeaters nearby. */
internal fun MainActivity.participants(includeReps: Boolean, repRadiusM: Double): List<Part> {
    val out = ArrayList<Part>()
    val base = link()
    map.a?.let { out.add(Part("A", it[0], it[1], base.a, 'A', -1)) }
    map.b?.let { out.add(Part("B", it[0], it[1], base.b, 'B', -2)) }
    for (m in marks) if (m.isRadio) out.add(Part(m.name, m.lat, m.lon, eq(m.radio).at(ovMark[m.id]), 'M', m.id))
    if (includeReps) {
        val anchors = out.map { doubleArrayOf(it.lat, it.lon) }.ifEmpty { listOf(doubleArrayOf(map.cLat, map.cLon)) }
        val near = reps.filter { r -> anchors.any { Geo.dist(it[0], it[1], r.lat, r.lon) <= repRadiusM } }
            .sortedBy { r -> anchors.minOf { Geo.dist(it[0], it[1], r.lat, r.lon) } }.take(12)
        for (r in near) out.add(Part(r.call.ifEmpty { r.name }, r.lat, r.lon, eq(REPEATER_EQ).at(ovRep[r.id]), 'R', r.id))
    }
    return out
}

private fun MainActivity.tilesFor(parts: List<Part>): Pair<Int, Set<Triple<Int, Int, Int>>>? {
    var maxD = 0.0
    for (i in parts.indices) for (j in i + 1 until parts.size) maxD = max(maxD, Geo.dist(parts[i].lat, parts[i].lon, parts[j].lat, parts[j].lon))
    val z = if (maxD < 15000) 12 else 11
    val set = HashSet<Triple<Int, Int, Int>>()
    for (i in parts.indices) {
        for (j in i + 1 until parts.size) {
            val d = Geo.dist(parts[i].lat, parts[i].lon, parts[j].lat, parts[j].lon)
            val brg = Geo.bearing(parts[i].lat, parts[i].lon, parts[j].lat, parts[j].lon)
            val steps = (d / 400).toInt().coerceAtLeast(2)
            for (k in 0..steps) {
                val p = Geo.dest(parts[i].lat, parts[i].lon, brg, d * k / steps)
                val t = dem.tileOf(p[0], p[1], z)
                set.add(Triple(z, t.first, t.second))
            }
        }
    }
    return if (set.size > 600) null else Pair(z, set)
}

private fun MainActivity.matrixOf(parts: List<Part>, base: Link, elev: (Double, Double) -> Double): Array<DoubleArray> {
    val n = parts.size
    val mat = Array(n) { DoubleArray(n) { 99.0 } }
    for (i in 0 until n) {
        for (j in i + 1 until n) {
            val l = Link(base.freqMhz, parts[i].eq, parts[j].eq, base.extraLossDb, base.feederDb, base.sensDbm, base.fadeDb, base.k)
            val r = Prop.analyze(l, parts[i].lat, parts[i].lon, parts[j].lat, parts[j].lon, elev)
            mat[i][j] = min(r.marginAB, r.marginBA)
            mat[j][i] = mat[i][j]
        }
    }
    return mat
}

private fun linesFor(parts: List<Part>, mat: Array<DoubleArray>): List<LinkLine> {
    val out = ArrayList<LinkLine>()
    for (i in parts.indices) {
        for (j in i + 1 until parts.size) {
            // with a big team only draw links that involve A or B, to keep the map readable
            if (parts.size > 5 && parts[i].kind != 'A' && parts[i].kind != 'B' && parts[j].kind != 'A' && parts[j].kind != 'B') continue
            out.add(LinkLine(parts[i].lat, parts[i].lon, parts[j].lat, parts[j].lon, mat[i][j]))
        }
    }
    return out
}

// ---------- team link matrix ----------
internal fun MainActivity.teamMatrix() {
    val parts = participants(true, 60000.0)
    if (parts.size < 2) {
        status.text = "I need at least two radios. A and B count automatically. To add more: tap a marker, tick \"This marker is a radio\"."
        return
    }
    val c = vbox()
    c.addView(label("Who's in the team? A and B are included when set. Add more radios by tapping a marker and ticking \"This marker is a radio\". Saved repeaters near your radios are listed too."))
    val checks = ArrayList<Pair<CheckBox, Part>>()
    for (p in parts) {
        val cb = CheckBox(this)
        cb.text = "${p.name}  (${p.eq.name})"
        cb.isChecked = p.kind != 'R'
        c.addView(cb)
        checks.add(Pair(cb, p))
    }
    val cbLines = CheckBox(this)
    cbLines.text = "Draw link lines on the map"
    cbLines.isChecked = true
    val cbCov = CheckBox(this)
    cbCov.text = "Also draw a coverage map for each radio (first 4 ticked)"
    c.addView(cbLines)
    c.addView(cbCov)
    dialog("Team link matrix", c, "Compute", {
        val sel = checks.filter { it.first.isChecked }.map { it.second }.take(10)
        if (sel.size < 2) Toast.makeText(this, "Tick at least 2", Toast.LENGTH_SHORT).show() else computeMatrix(sel, cbLines.isChecked, cbCov.isChecked)
    }, "Cancel")
}

private fun MainActivity.computeMatrix(sel: List<Part>, drawLines: Boolean, drawCov: Boolean) {
    if (busy) return
    busy = true
    val base = link()
    Thread {
        var startCov: List<CovJob>? = null
        try {
            val tz = tilesFor(sel)
            if (tz == null) {
                say("That team is spread over too much ground for one check.")
                return@Thread
            }
            dem.prefetch(tz.second) { d, t -> say("Terrain tiles $d/$t") }
            val mat = matrixOf(sel, base, elevFn(tz.first))
            val n = sel.size
            val comp = IntArray(n) { it }
            fun find(x: Int): Int { var y = x; while (comp[y] != y) y = comp[y]; return y }
            for (i in 0 until n) for (j in i + 1 until n) if (mat[i][j] >= 0) comp[find(i)] = find(j)
            val groups = (0 until n).groupBy { find(it) }.values
            if (drawCov) {
                startCov = sel.take(4).mapIndexed { i, p ->
                    CovJob(p.name, p.lat, p.lon, p.eq, base.b, false, TEAM_COLORS[i].first, TEAM_COLORS[i].second)
                }
            }
            runOnUiThread {
                map.fadeDb = base.fadeDb
                map.links = if (drawLines) linesFor(sel, mat) else emptyList()
                val box = vbox()
                val tl = TableLayout(this)
                val hdr = TableRow(this)
                hdr.addView(TextView(this))
                for (p in sel) hdr.addView(TextView(this).also { it.text = p.name.take(7); it.textSize = 11f; it.setPadding(px(4), 0, px(4), 0) })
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
                var s = "Margin in dB for the weaker direction. Green = reliable, yellow = usable, red = can't talk directly.\n"
                s += if (groups.size == 1) "Everyone can be reached, directly or by relaying through someone."
                else "The team splits into ${groups.size} groups that can't reach each other:\n" + groups.joinToString("\n") { g -> "\u2022 " + g.joinToString(", ") { sel[it].name } }
                if (drawLines) s += "\nLink lines are drawn on the map with their margin."
                box.addView(label(s, 12f))
                dialog("Link matrix", box, "Close")
                status.text = "Link matrix done."
            }
        } catch (t: Throwable) {
            say("Matrix failed: " + t.message)
        } finally {
            busy = false
        }
        startCov?.let { jobs -> runOnUiThread { runCoverage(jobs, base) } }
    }.start()
}

// ---------- height what-if (every radio) ----------
internal fun MainActivity.liveAnalyze(out: TextView?) {
    val a = map.a
    val b = map.b
    if (a == null || b == null) return
    val link = link()
    val z = pathZ(Geo.dist(a[0], a[1], b[0], b[1]))
    val res = Prop.analyze(link, a[0], a[1], b[0], b[1], elevFn(z))
    profile.res = res
    showProfileView()
    setBlocker(a, b, res, z)
    out?.text = ""
}

internal fun MainActivity.showWhatIf() {
    val parts0 = participants(true, 40000.0)
    if (parts0.size < 2) {
        status.text = "Set A and B first, or tick some markers as radios. The what-if needs at least two radios."
        return
    }
    if (busy) return
    busy = true
    status.text = "Loading terrain for the what-if..."
    Thread {
        try {
            val tz = tilesFor(parts0)
            if (tz == null) {
                say("Those radios are spread over too much ground for the what-if.")
                return@Thread
            }
            dem.prefetch(tz.second) { d, t -> say("Terrain tiles $d/$t") }
            runOnUiThread { openWhatIf(tz.first) }
        } catch (t: Throwable) {
            say("What-if failed: " + t.message)
        } finally {
            busy = false
        }
    }.start()
}

private fun MainActivity.openWhatIf(z: Int) {
    val c = vbox()
    val out = label("", 12f)
    val parts0 = participants(true, 40000.0)
    c.addView(label("Slide any radio's antenna height. The results and the map's link lines update live. Run coverage afterwards to repaint the coverage map with these heights."))
    val live = {
        val parts = participants(true, 40000.0)
        val base = link()
        val mat = matrixOf(parts, base, elevFn(z))
        val sb = SpannableStringBuilder()
        for (i in parts.indices) {
            for (j in i + 1 until parts.size) {
                val line = "%s \u2194 %s   %+.0f dB\n".format(parts[i].name, parts[j].name, mat[i][j])
                val st = sb.length
                sb.append(line)
                sb.setSpan(ForegroundColorSpan(marginColor(mat[i][j], base.fadeDb)), st, sb.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        out.text = sb
        map.fadeDb = base.fadeDb
        map.links = linesFor(parts, mat)
        if (map.a != null && map.b != null) liveAnalyze(null)
    }
    val sliders = ArrayList<Triple<SeekBar, Part, TextView>>()
    for (p in parts0) {
        val lab = label("", 12f)
        val sb = SeekBar(this)
        sb.max = 119
        sb.progress = ((p.eq.heightM - 0.5) / 0.5).toInt().coerceIn(0, 119)
        fun txt() { lab.text = "${p.name}: antenna ${fh(0.5 + 0.5 * sb.progress)}  (${p.eq.name})" }
        txt()
        sb.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(s: SeekBar?, pr: Int, user: Boolean) {
                if (!user) return
                val h = 0.5 + 0.5 * pr
                when (p.kind) {
                    'A' -> ovHA = h
                    'B' -> ovHB = h
                    'M' -> ovMark[p.id] = h
                    else -> ovRep[p.id] = h
                }
                txt()
                live()
            }

            override fun onStartTrackingTouch(s: SeekBar?) {}
            override fun onStopTrackingTouch(s: SeekBar?) {}
        })
        c.addView(lab)
        c.addView(sb)
        sliders.add(Triple(sb, p, lab))
    }
    c.addView(button("Back to each radio's own height") {
        ovHA = null
        ovHB = null
        ovMark.clear()
        ovRep.clear()
        val fresh = participants(true, 40000.0)
        for ((sb, p, lab) in sliders) {
            val h = fresh.firstOrNull { it.kind == p.kind && it.id == p.id }?.eq?.heightM ?: p.eq.heightM
            sb.progress = ((h - 0.5) / 0.5).toInt().coerceIn(0, 119)
            lab.text = "${p.name}: antenna ${fh(h)}  (${p.eq.name})"
        }
        live()
    })
    c.addView(out)
    val d = dialog("Antenna height what-if", c, "Done")
    d.window?.setGravity(Gravity.BOTTOM)
    d.window?.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
    d.window?.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL)
    live()
}

// ---------- blocking ridge marker ----------
internal fun MainActivity.setBlocker(a: DoubleArray, b: DoubleArray, res: PathResult, z: Int) {
    if (res.worstObstructionM <= 0) {
        map.blocker = null
        return
    }
    val brg = Geo.bearing(a[0], a[1], b[0], b[1])
    val p = Geo.dest(a[0], a[1], brg, res.worstAtM)
    val e = dem.elev(p[0], p[1], z)
    blockerInfo = "Terrain rises ${fh(res.worstObstructionM)} above the line of sight here" +
        (if (!e.isNaN()) " (ground ${fh(e)} above sea level)" else "") +
        ", ${fd(res.worstAtM)} from A and ${fd(res.distM - res.worstAtM)} from B.\n" + Coords.format(p[0], p[1], store.coordFmt)
    map.blocker = doubleArrayOf(p[0], p[1])
}

internal fun MainActivity.showBlockerDialog() {
    val bl = map.blocker ?: return
    val c = vbox()
    lateinit var d: AlertDialog
    c.addView(label(blockerInfo))
    c.addView(button("Save as a marker") {
        d.dismiss()
        var t = types.firstOrNull { it.name == "Blocking ridge" }
        if (t == null) {
            t = MType((types.maxOfOrNull { it.id } ?: 0) + 1, "Blocking ridge", Color.rgb(230, 30, 30), "peak")
            types.add(t)
            store.saveTypes(types)
        }
        marks.add(Mark(System.currentTimeMillis(), "Blocking ridge", t.id, bl[0], bl[1], blockerInfo))
        store.saveMarks(marks)
        pushMarks()
        Toast.makeText(this, "Saved as a marker", Toast.LENGTH_SHORT).show()
    })
    c.addView(button("Copy coordinates") {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("ridge", Coords.shareText(bl[0], bl[1], store.coordFmt)))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    })
    c.addView(button("Center the map here") { d.dismiss(); map.centerOn(bl[0], bl[1], max(map.zoom, 12.0)) })
    c.addView(button("Find relay spots for this path") { d.dismiss(); relayFinder() })
    d = dialog("Blocking terrain", c, "Close")
}
