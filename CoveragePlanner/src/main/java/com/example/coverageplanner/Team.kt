package com.example.coverageplanner

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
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
    if (busy) return stillWorking()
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
    if (busy) return stillWorking()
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
    c.addView(button("Relay POS LX for this path") { d.dismiss(); relayFinder() })
    d = dialog("Blocking terrain", c, "Close")
}

// ---------- Relay POS LX: show the chosen spot's paths and coverage ----------
internal fun MainActivity.relayDetail(a: DoubleArray, b: DoubleArray, lat: Double, lon: Double, m1: Double, m2: Double, n: Int, base: Link) {
    map.fadeDb = base.fadeDb
    map.links = listOf(LinkLine(a[0], a[1], lat, lon, m1), LinkLine(lat, lon, b[0], b[1], m2))
    map.centerOn(lat, lon, max(map.zoom, 11.0))
    status.text = "Relay #$n: A\u2194relay %.0f dB, relay\u2194B %.0f dB. Checking the weaker hop and drawing the relay's coverage...".format(m1, m2)
    val weakFirst = m1 <= m2
    val hop = if (weakFirst) Link(base.freqMhz, base.a, base.b, base.extraLossDb, base.feederDb, base.sensDbm, base.fadeDb, base.k)
    else Link(base.freqMhz, base.b, base.b, base.extraLossDb, base.feederDb, base.sensDbm, base.fadeDb, base.k)
    val p1 = if (weakFirst) a else doubleArrayOf(lat, lon)
    val p2 = if (weakFirst) doubleArrayOf(lat, lon) else b
    Thread {
        try {
            val z = pathZ(Geo.dist(p1[0], p1[1], p2[0], p2[1]))
            val res = Prop.analyze(hop, p1[0], p1[1], p2[0], p2[1], elevFn(z))
            runOnUiThread {
                profile.res = res
                showProfileView()
                setBlocker(p1, p2, res, z)
                status.text = "Relay #$n: A\u2194relay %.0f dB, relay\u2194B %.0f dB. Profile shows the weaker hop (${if (weakFirst) "A to relay" else "relay to B"}).\n".format(m1, m2) + summary(res, hop)
                runCoverage(listOf(CovJob("Relay #$n", lat, lon, base.b, base.b, true, Color.rgb(0, 188, 212), Color.rgb(171, 71, 188))), base)
            }
        } catch (t: Throwable) {
            say("Relay detail failed: " + t.message)
        }
    }.start()
}

// ---------- team sharing (internet) ----------
internal fun MainActivity.showTeamShare() {
    val c = vbox()
    lateinit var d: AlertDialog
    val intervals = intArrayOf(15, 30, 60, 120, 300)
    c.addView(label("Share your position with your team over the internet. Only phones with the same team code can see each other. Positions are encrypted on your phone, so the relay service carries scrambled data only. This needs cell data or Wi-Fi; there's a radio version of this too, see Radio rules."))
    val name = input("Your name on the map", store.teamName, 0)
    val code = input("Team code", store.teamCode, 0)
    c.addView(label("Your name"))
    c.addView(name)
    c.addView(label("Team code. Everyone on the team enters the same one. Make one here and send it to them privately."))
    c.addView(code)
    c.addView(button("Create a new random team code") { code.setText(TeamCrypto.newCode()) })
    c.addView(button("Copy code") {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("team code", code.text.toString()))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    })
    c.addView(button("Share code (text message, etc.)") {
        val i = Intent(Intent.ACTION_SEND)
        i.type = "text/plain"
        i.putExtra(Intent.EXTRA_TEXT, "Coverage Planner team code: ${code.text}")
        startActivity(Intent.createChooser(i, "Share team code"))
    })
    val bInt = button("") {}
    fun updI() { bInt.text = "Send my position every ${intervals.firstOrNull { it == store.teamSec } ?: 60} s  (tap to change)" }
    bInt.setOnClickListener {
        val i = intervals.indexOf(store.teamSec)
        store.teamSec = intervals[(i + 1) % intervals.size]
        updI()
    }
    updI()
    c.addView(bInt)
    val st = label(if (TeamNet.running) "Status: ${TeamNet.status}" else "Status: not sharing", 13f)
    c.addView(st)
    c.addView(button(if (store.teamOn) "Stop sharing" else "Start sharing") {
        if (store.teamOn) {
            store.teamOn = false
            stopService(Intent(this, TeamService::class.java))
            TeamNet.stop()
            pushMembers()
            d.dismiss()
            status.text = "Team sharing stopped. Your position is removed from the team's view."
        } else {
            val cd = code.text.toString().trim()
            if (!TeamCrypto.validCode(cd)) {
                Toast.makeText(this, "Enter or create a team code first", Toast.LENGTH_LONG).show()
            } else if (checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                locate { }
                Toast.makeText(this, "Allow location, then tap Start sharing again", Toast.LENGTH_LONG).show()
            } else {
                store.teamName = name.text.toString().trim().ifEmpty { "Anon" }
                store.teamCode = cd
                store.teamOn = true
                if (android.os.Build.VERSION.SDK_INT >= 33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    requestPermissions(arrayOf(android.Manifest.permission.POST_NOTIFICATIONS), 5)
                }
                startForegroundService(Intent(this, TeamService::class.java))
                d.dismiss()
                status.text = "Team sharing started. Teammates appear on the map as they check in."
            }
        }
    })
    c.addView(label("Teammates right now", 14f))
    val ms = TeamNet.members.values.sortedBy { it.name.lowercase() }
    if (ms.isEmpty()) c.addView(label("Nobody yet.")) else for (m in ms) {
        c.addView(button("${m.name}  \u2022  ${ageText(System.currentTimeMillis() - m.tMs)}  \u2022  ${fd(Geo.dist(map.cLat, map.cLon, m.lat, m.lon))} from the map center") {
            d.dismiss()
            showMemberDialog(m)
        })
    }
    c.addView(label("Privacy: no accounts. The code makes a private channel name and the encryption key; nobody without it can read or add positions. The free public relay service can see that encrypted data is passing and from which IP addresses, not what it says. Change the code any time to cut someone off. Stopping removes your last position."))
    d = dialog("Team sharing", c, "Close")
}

internal fun MainActivity.showMemberDialog(m: Member) {
    val c = vbox()
    lateinit var d: AlertDialog
    c.addView(label("${m.name}\n${ageText(System.currentTimeMillis() - m.tMs)}, accuracy about ${fh(m.acc.toDouble())}\n${Coords.format(m.lat, m.lon, store.coordFmt)}"))
    c.addView(button("Set as A") { d.dismiss(); setPoint('A', m.lat, m.lon, false) })
    c.addView(button("Set as B") { d.dismiss(); setPoint('B', m.lat, m.lon, false) })
    c.addView(button("Center the map here") { d.dismiss(); map.centerOn(m.lat, m.lon, max(map.zoom, 12.0)) })
    c.addView(button("Save as a marker") {
        d.dismiss()
        marks.add(Mark(System.currentTimeMillis(), m.name, store.lastType.takeIf { id -> types.any { it.id == id } } ?: types[0].id, m.lat, m.lon, "Last seen " + ageText(System.currentTimeMillis() - m.tMs)))
        store.saveMarks(marks)
        pushMarks()
    })
    c.addView(button("Send a message") { d.dismiss(); writeMessage(m.id, m.name) })
    if (m.id.startsWith("near:")) c.addView(button("Block") { d.dismiss(); Chat.block(this, m.id) })
    d = dialog(if (m.id.startsWith("near:")) "Nearby user" else "Teammate", c, "Close")
}

// ---------- radio rules ----------
internal fun MainActivity.showRules() {
    val c = vbox()
    c.addView(label("""SHARING POSITIONS OVER THE AIR: WHAT THE RULES SAY
A summary of FCC rules as I found them, not legal advice. Rules change, so check fcc.gov before you rely on this.

GMRS (needs your GMRS license)
\u2022 Handheld units may send location data, a request for location, or a brief text message to another GMRS or FRS unit.
\u2022 Since 2021, automatic or periodic location transmissions are allowed on all GMRS channels.
\u2022 Each data burst must be 1 second or shorter, and no more than one every 30 seconds.
\u2022 The data rules rule out the 467 MHz main channels. Use the 462 MHz channels.
\u2022 Plain language only: no encryption, no codes.
\u2022 These limits are written for certified handhelds with data built in and a non-removable antenna. Feeding phone audio into an ordinary radio is not quite the same thing, and I haven't found the FCC saying how that's treated. Treat it as experimental and stay inside every limit above.

MURS (no license, 151/154 MHz)
\u2022 The rules explicitly allow voice, data or image signals, and telemetry. Power limit is 2 W. This is the cleanest fit for data beacons.

2 m amateur (needs an amateur license, not a GMRS one)
\u2022 Data is allowed, but you must identify with your call sign, and messages can't be encoded to hide their meaning. Keep beacons off 146.52, the national calling frequency.

Internet team sharing has no radio rules involved. Position data over the radio in this app is never encrypted."""))
    dialog("Radio rules for position sharing", c, "Close")
}
