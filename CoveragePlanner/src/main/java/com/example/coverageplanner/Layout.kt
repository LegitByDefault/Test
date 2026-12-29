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
private fun MainActivity.choosePath() {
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

private fun MainActivity.radioButton(c: Char): android.widget.Button {
    val name = lp().getString("radio$c", null) ?: eq(store.eqB).name
    val b = btn {
        if (off(c)) lp().edit().putBoolean("off$c", false).apply()
        else if (c == 'B') cycleEq(false)
        else {
            val names = equips().map { it.name }
            lp().edit().putString("radio$c", names[(names.indexOf(name) + 1) % names.size]).apply()
        }
        renderPath()
    }
    b.text = "$c: " + if (off(c)) "off" else if (c == 'B') eq(store.eqB).name else name
    b.alpha = if (off(c)) 0.4f else 1f
    b.setOnLongClickListener {
        lp().edit().putBoolean("off$c", true).apply()
        if (target == c) target = 'A'
        renderPath()
        true
    }
    return b
}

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
    val points = listOf('A', 'B') + shown().flatMap { letters(it) }.filter { it > 'B' && !off(it) }
    val order = points + listOf('M', 'R')
    val letter = target != 'M' && target != 'R'
    fun needLetter(go: () -> Unit) {
        if (letter) go() else Toast.makeText(this, "Tap SET until it shows a letter", Toast.LENGTH_SHORT).show()
    }
    val set = btn { target = order[(order.indexOf(target) + 1) % order.size]; renderPath() }
    set.text = "SET: " + when (target) { 'M' -> "MARKER"; 'R' -> "ROUTE"; else -> target.toString() }
    val gps = btn { needLetter { val c = target; locate { loc -> setPoint(c, loc.latitude, loc.longitude, true); status.text = "$c set to your location." } } }
    gps.text = if (letter) "GPS SET: $target" else "GPS SET:"
    pathBox.addView(row(set, gps))
    val enter = btn { needLetter { enterGps(target) } }
    enter.text = "ENTER GPS"
    val copy = btn { copyPoint(picked) }
    copy.text = "COPY"
    pathBox.addView(row(enter, copy))
    val mine = btn { cycleEq(true) }
    mine.text = "A: " + eq(store.eqA).name
    val more = btn { addRadioRow() }
    more.text = "Radio +"
    pathBox.addView(row(mine, more))
    for (r in shown()) pathBox.addView(row(radioButton(letters(r)[0]), radioButton(letters(r)[1])))
    val channel = btn { pickChannel() }
    channel.text = "CHANNEL: " + freqs[store.fIdx].second
    val path = btn { choosePath() }
    path.text = "PATH ANALYSIS"
    pathBox.addView(row(channel, path))
}
