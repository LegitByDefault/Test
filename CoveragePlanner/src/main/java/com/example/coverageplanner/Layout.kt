package com.example.coverageplanner

import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.view.GestureDetector
import android.view.MotionEvent
import android.widget.EditText
import android.widget.Toast

// PATH section: points A to I, each with a radio. Path analysis uses A and B.
private const val MAX_ROWS = 4
private fun MainActivity.lp() = getSharedPreferences("layout", Context.MODE_PRIVATE)
private fun MainActivity.off(c: Char) = lp().getBoolean("off$c", false)
private fun letters(row: Int) = listOf('B' + 2 * row, 'C' + 2 * row)
private fun MainActivity.shown() = (0 until lp().getInt("rows", 0)).filter { r -> letters(r).any { !off(it) } }

internal fun MainActivity.radioName(c: Char) = when (c) {
    'A' -> store.eqA
    'B' -> store.eqB
    else -> lp().getString("radio$c", null) ?: store.eqB
}

// With only A and B set it just runs. With more points set, ask which pair.
internal fun MainActivity.choosePath() {
    val set = ('A'..'I').filter { pointOf(it) != null && (it <= 'B' || !off(it)) }
    if (set.none { it > 'B' }) {
        analyze()
        return
    }
    val pairs = set.flatMapIndexed { i, x -> set.drop(i + 1).map { x to it } }
    AlertDialog.Builder(this)
        .setTitle("Check which path?")
        .setItems(pairs.map { "${it.first} \u2194 ${it.second}" }.toTypedArray()) { _, n -> analyze(pairs[n].first, pairs[n].second) }
        .setNegativeButton("Cancel", null)
        .show()
}

internal fun MainActivity.pointOf(c: Char) = when (c) { 'A' -> map.a; 'B' -> map.b; else -> map.extra[c] }

private fun MainActivity.saveExtras() {
    val e = lp().edit()
    for (c in 'C'..'I') {
        val p = map.extra[c]
        if (p == null) e.remove("pt$c") else e.putString("pt$c", "${p[0]},${p[1]}")
    }
    e.apply()
}

internal fun MainActivity.setExtra(c: Char, lat: Double, lon: Double) {
    map.extra[c] = doubleArrayOf(lat, lon)
    saveExtras()
    map.invalidate()
}

internal fun MainActivity.loadExtras() {
    for (c in 'C'..'I') lp().getString("pt$c", null)?.split(",")?.let { map.extra[c] = doubleArrayOf(it[0].toDouble(), it[1].toDouble()) }
}

internal fun MainActivity.clearExtras() {
    map.extra.clear()
    picked = 'A'
    saveExtras()
}

// A teammate's radio is chosen once and then locked, so a stray tap can't change it.
private fun MainActivity.chooseRadio(c: Char) {
    val names = equips().map { it.name }
    AlertDialog.Builder(this)
        .setTitle("Radio for $c")
        .setItems(names.toTypedArray()) { _, i ->
            lp().edit().putString("radio$c", names[i]).apply()
            if (c == 'B') store.eqB = names[i]
            renderPath()
        }
        .setNegativeButton("Cancel", null)
        .show()
}

private fun MainActivity.radioButton(c: Char): android.widget.Button {
    val name = lp().getString("radio$c", null)
    val b = btn {
        if (off(c)) {
            lp().edit().putBoolean("off$c", false).apply()
            renderPath()
        } else if (name == null) chooseRadio(c)
        else AlertDialog.Builder(this)
            .setTitle("$c: $name")
            .setItems(arrayOf("Check path from me to $c", "Change radio")) { _, i -> if (i == 0) analyze('A', c) else chooseRadio(c) }
            .setNegativeButton("Cancel", null)
            .show()
    }
    b.text = "$c: " + if (off(c)) "off" else name ?: "Radio"
    b.alpha = if (off(c)) 0.4f else 1f
    b.setOnLongClickListener {
        lp().edit().putBoolean("off$c", true).apply()
        if (target == c) target = ' '
        renderPath()
        true
    }
    return b
}

// Letters on screen that still need a spot on the map.
private fun MainActivity.unplaced() = (listOf('B') + shown().flatMap { letters(it) }.filter { it > 'B' }).filter { !off(it) && pointOf(it) == null }

internal fun MainActivity.nextUnplaced(after: Char): Char = unplaced().let { u -> u.firstOrNull { it > after } ?: u.firstOrNull() ?: ' ' }

private fun MainActivity.addRadioRow() {
    val rows = lp().getInt("rows", 0)
    val hidden = (0 until rows).firstOrNull { it !in shown() }
    val e = lp().edit()
    if (hidden != null) for (c in letters(hidden)) e.putBoolean("off$c", false)
    else if (rows < MAX_ROWS) e.putInt("rows", rows + 1)
    else Toast.makeText(this, "Four radio rows is the limit", Toast.LENGTH_SHORT).show()
    e.apply()
    renderPath()
}

private fun MainActivity.enterGps(c: Char) {
    val box = vbox()
    val e = EditText(this)
    e.hint = "Coordinates"
    val taps = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDoubleTap(ev: MotionEvent): Boolean {
            e.post { e.selectAll() }
            return false
        }
    })
    e.setOnTouchListener { _, ev -> taps.onTouchEvent(ev); false }
    box.addView(label("Accepted:\n61.2181, -149.9003\n61.2181N 149.9003W\n61\u00b013'05\"N 149\u00b054'01\"W\n61 13.086 N 149 54.018 W\n6V 344247 6790537 (UTM)\n06VUN4424790536 (MGRS)\nGoogle / Apple / OSM map links", 13f))
    box.addView(e)
    box.addView(button("PASTE") {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        if (clip != null && clip.itemCount > 0) e.setText(clip.getItemAt(0).coerceToText(this))
    })
    val d = dialog("Enter GPS for $c", box, "SET $c", null, "CANCEL")
    d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val p = Coords.parse(e.text.toString(), map.cLat, map.cLon)
        if (p == null) Toast.makeText(this, "Couldn't read those coordinates", Toast.LENGTH_SHORT).show()
        else {
            setPoint(c, p.lat, p.lon, true)
            d.dismiss()
        }
    }
}

internal fun MainActivity.renderPath() {
    pathBox.removeAllViews()
    val mk = btn { target = if (target == 'M') ' ' else 'M'; renderPath() }
    mk.text = if (target == 'M') "SET MK \u25cf" else "SET MK"
    val rte = btn { target = if (target == 'R') ' ' else 'R'; renderPath() }
    rte.text = if (target == 'R') "SET RTE \u25cf" else "SET RTE"
    // always this phone's own position, which is point A
    val gps = btn { locate { loc -> setPoint('A', loc.latitude, loc.longitude, true); status.text = "A set to your location." } }
    gps.text = "SET GPS"
    pathBox.addView(row(mk, rte, gps))
    val letter = target in 'A'..'I'
    val set = btn {
        val u = unplaced()
        target = if (letter) u.firstOrNull { it > target } ?: ' ' else u.firstOrNull() ?: ' '
        if (u.isEmpty()) Toast.makeText(this, "Every radio is placed", Toast.LENGTH_SHORT).show()
        renderPath()
    }
    set.text = "SET RADIO: " + if (letter) target.toString() else ""
    val enter = btn {
        if (target in 'A'..'I') enterGps(target)
        else Toast.makeText(this, "Pick a radio with SET RADIO first", Toast.LENGTH_SHORT).show()
    }
    enter.text = "ENTER GPS"
    pathBox.addView(row(set, enter))
    val mine = btn { cycleEq(true) }
    mine.text = "A: " + eq(store.eqA).name
    val more = btn { addRadioRow() }
    more.text = "Radio +"
    pathBox.addView(row(mine, more))
    // B always has a button, then any added pairs
    if (shown().isEmpty()) pathBox.addView(row(radioButton('B')))
    for (r in shown()) pathBox.addView(row(radioButton(letters(r)[0]), radioButton(letters(r)[1])))
}

// A colored path line for every pair of placed radios. The weaker direction sets the color.
internal fun MainActivity.allLinks(): List<LinkLine> {
    val spots = ('A'..'I').mapNotNull { c -> pointOf(c)?.takeIf { c <= 'B' || !off(c) }?.let { c to it } }.toMutableList()
    lastLoc?.let { m -> if (spots.none { Geo.dist(it.second[0], it.second[1], m.latitude, m.longitude) < 30 }) spots.add('A' to doubleArrayOf(m.latitude, m.longitude)) }
    val out = ArrayList<LinkLine>()
    for (i in spots.indices) for (j in i + 1 until spots.size) {
        val (c1, p) = spots[i]
        val (c2, q) = spots[j]
        val d = Geo.dist(p[0], p[1], q[0], q[1])
        val z = if (d < 15000) 12 else 11
        val brg = Geo.bearing(p[0], p[1], q[0], q[1])
        val n = (d / 300).toInt().coerceAtLeast(2)
        val tiles = (0..n).map { k ->
            val at = if (k == n) q else Geo.dest(p[0], p[1], brg, d * k / n)
            val t = dem.tileOf(at[0], at[1], z)
            Triple(z, t.first, t.second)
        }.toSet()
        say("Checking path $c1 to $c2...")
        if (dem.prefetch(tiles) { _, _ -> } > 0) continue
        val r = Prop.analyze(link(c1, c2), p[0], p[1], q[0], q[1]) { la, lo -> dem.elev(la, lo, z).let { if (it.isNaN()) 0.0 else it } }
        out.add(LinkLine(p[0], p[1], q[0], q[1], minOf(r.marginAB, r.marginBA)))
    }
    // "me" is the first spot: A, or my own position
    if (spots.firstOrNull()?.first != 'A') return out
    val me = spots[0].second
    fun mine(l: LinkLine) = (l.la1 == me[0] && l.lo1 == me[1])
    val reached = out.filter { mine(it) && it.margin >= 0 }.map { it.la2 to it.lo2 }.toSet() + (me[0] to me[1])
    return out.map { LinkLine(it.la1, it.lo1, it.la2, it.lo2, it.margin, (it.la1 to it.lo1) !in reached || (it.la2 to it.lo2) !in reached) }
}
