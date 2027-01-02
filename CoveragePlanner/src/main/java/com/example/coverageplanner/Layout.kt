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
        } else if (assigningKey) pickShort("$c:")
        else if (name == null) chooseRadio(c)
        else AlertDialog.Builder(this)
            .setTitle("$c: $name")
            .setItems(arrayOf("Check path from me to $c", "Change radio", "Remove from keypad")) { _, i ->
                when (i) {
                    0 -> { pathSpots = emptyList(); analyze('A', c) }
                    1 -> chooseRadio(c)
                    else -> removeRadio(c)
                }
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
    b.text = "$c: " + if (off(c)) "off" else name ?: "Radio"
    b.alpha = if (off(c)) 0.4f else 1f
    // unlocked only: hold runs the key's job
    b.setOnLongClickListener { if (unlocked() && (assigningKey || hasSecondary(c))) keyHeld(b as Key) else false }
    return b
}

// Letters on screen that still need a spot on the map.
private fun MainActivity.unplaced() = (listOf('B') + shown().flatMap { letters(it) }.filter { it > 'B' }).filter { !off(it) && pointOf(it) == null }

internal fun MainActivity.nextUnplaced(after: Char): Char = unplaced().let { u -> u.firstOrNull { it > after } ?: u.firstOrNull() ?: ' ' }

private fun MainActivity.removeRadio(c: Char) {
    lp().edit().putBoolean("off$c", true).apply()
    clearRadio(c)
}

// Every radio key there could be right now, including removed ones.
private fun MainActivity.slots() = listOf('B') + (0 until lp().getInt("rows", 0)).flatMap { letters(it) }.filter { it > 'B' }

private fun MainActivity.addRadioRow() {
    val rows = lp().getInt("rows", 0)
    val removed = slots().firstOrNull { off(it) }
    val e = lp().edit()
    if (removed != null) e.putBoolean("off$removed", false)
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
    map.names = ('A'..'I').mapNotNull { c -> nameOf(c).takeIf { it.isNotEmpty() }?.let { c to it } }.toMap()
    pathBox.removeAllViews()
    val mk = btn { target = if (target == 'M') ' ' else 'M'; renderPath() }
    mk.text = if (target == 'M') "SET MK \u25cf" else "SET MK"
    val rte = btn { target = if (target == 'R') ' ' else 'R'; renderPath() }
    rte.text = if (target == 'R') "SET RTE \u25cf" else "SET RTE"
    // always this phone's own position, which is point A
    val gps = btn {
        if (testLoc) {
            target = 'A'
            status.text = "Tap the map to move yourself."
            renderPath()
        } else locate { loc -> setPoint('A', loc.latitude, loc.longitude, true); status.text = "A set to your location." }
    }
    gps.text = if (testLoc) "TEST LOC" else "SET GPS"
    gps.setOnLongClickListener {
        if (testLoc) leaveTestLoc() else askDevCode()
        true
    }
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
    // removed radios leave no gap: the rest close up in pairs
    for (pair in slots().filter { !off(it) }.chunked(2)) pathBox.addView(row(*pair.mapIndexed { i, c -> radioButton(c).also { slideOff(it, c, i == 0) } }.toTypedArray()))
    pathBox.post { hideMovedKeys() }
    covBox.visibility = if (coverageMovedUp()) android.view.View.GONE else android.view.View.VISIBLE
}


// Takes one radio's spot off the map, along with anything drawn from it.
internal fun MainActivity.clearRadio(c: Char) {
    when (c) {
        'A' -> map.a = null
        'B' -> map.b = null
        else -> {
            map.extra.remove(c)
            saveExtras()
            lp().edit().remove("name$c").apply()
        }
    }
    if (target == c) target = ' '
    pathSpots = emptyList()
    clearCoverage()
    pointsChanged()
    renderPath()
}

internal fun MainActivity.showRadioMarker(c: Char) {
    highlightCoverage(c)
    val items = mutableListOf("Clear $c from the map", "Copy location", if (c == 'A') "Set my name" else "Set name")
    if (c <= 'B') items.add("Details")
    val who = nameOf(c)
    AlertDialog.Builder(this)
        .setTitle((if (who.isEmpty()) "" else "$who, ") + "$c: " + eq(radioName(c)).name)
        .setItems(items.toTypedArray()) { _, i ->
            when (i) {
                0 -> clearRadio(c)
                1 -> copyPoint(c)
                2 -> askName(c)
                else -> showPointDialog(c.toString())
            }
        }
        .setNegativeButton("Cancel", null)
        .show()
}

internal fun MainActivity.chooseClear() {
    val set = ('A'..'I').filter { pointOf(it) != null }
    if (set.isEmpty()) {
        android.widget.Toast.makeText(this, "No radios on the map", android.widget.Toast.LENGTH_SHORT).show()
        return
    }
    AlertDialog.Builder(this)
        .setTitle("Clear which radio?")
        .setItems((set.map { if (it == 'A') "A (me)" else "$it: " + eq(radioName(it)).name } + "All of them").toTypedArray()) { _, i ->
            if (i < set.size) clearRadio(set[i]) else {
                clearCoverage()
                clearPoints()
                renderPath()
            }
        }
        .setNegativeButton("Cancel", null)
        .show()
}

private var highlightRun = 0

// Shows one radio's coverage in pink for a few seconds.
internal fun MainActivity.highlightCoverage(c: Char) {
    val key = if (map.overlays.any { it.key == c.toString() }) c.toString() else if (c == 'A') "ME" else return
    if (map.overlays.none { it.key == key }) return
    val run = ++highlightRun
    map.highlight = key
    map.invalidate()
    map.postDelayed({
        if (run == highlightRun) {
            map.highlight = ""
            map.invalidate()
        }
    }, 10000)
}

// My own name is the one team sharing uses, so there's only one to set.
internal fun MainActivity.nameOf(c: Char): String = if (c == 'A') store.teamName else lp().getString("name$c", "") ?: ""

private fun MainActivity.askName(c: Char) {
    val e = android.widget.EditText(this)
    e.setText(nameOf(c))
    e.isSingleLine = true
    dialog(if (c == 'A') "My name on the map" else "Name for $c", e, "Save", {
        val n = e.text.toString().trim().take(20)
        if (c == 'A') store.teamName = n else lp().edit().putString("name$c", n).apply()
        renderPath()
    }, "Cancel")
}

// Unlocked only: slide a radio key outward (left key left, right key right) to remove it.
private fun MainActivity.slideOff(b: android.widget.Button, c: Char, left: Boolean) {
    var x0 = 0f
    b.setOnTouchListener { v, ev ->
        if (!unlocked()) return@setOnTouchListener false
        val dx = ev.rawX - x0
        when (ev.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                x0 = ev.rawX
                v.parent.requestDisallowInterceptTouchEvent(true)
                false
            }
            MotionEvent.ACTION_UP -> if (if (left) dx < -px(48) else dx > px(48)) {
                v.cancelLongPress()
                v.isPressed = false
                removeRadio(c)
                true
            } else false
            else -> false
        }
    }
}
