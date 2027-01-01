package com.example.coverageplanner

import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import org.json.JSONObject

// Planning sandbox: map data is copied on the way in and put back on the way out.
private const val GATE = "8b833ace33df3b957c23fe6dc61a636cc27ae1c1919b6bbe9a7d5a648a989ed9"
internal var testLoc = false
private var savedA: DoubleArray? = null
private var savedB: DoubleArray? = null
private var banner: TextView? = null

private fun Context.box() = getSharedPreferences("sandbox", Context.MODE_PRIVATE)
private fun mapKey(file: String, k: String) = file == "layout" || listOf("mark", "route", "rep", "eq").any { k.lowercase().startsWith(it) }

private fun Context.snapshot() {
    val e = box().edit().clear()
    for (file in listOf("planner", "layout")) {
        val o = JSONObject()
        for ((k, v) in getSharedPreferences(file, Context.MODE_PRIVATE).all) {
            if (!mapKey(file, k)) continue
            when (v) { is String -> o.put(k, "s" + v); is Boolean -> o.put(k, "b" + v); is Int -> o.put(k, "i" + v) }
        }
        e.putString(file, o.toString())
    }
    e.commit()
}

// Also runs at startup, so closing the app mid-test can't leave test data behind.
internal fun Context.restoreSandbox() {
    for (file in listOf("planner", "layout")) {
        val text = box().getString(file, null) ?: continue
        val o = JSONObject(text)
        val p = getSharedPreferences(file, Context.MODE_PRIVATE)
        val e = p.edit()
        for (k in p.all.keys) if (mapKey(file, k) && !o.has(k)) e.remove(k)
        for (k in o.keys()) {
            val v = o.getString(k)
            when (v[0]) { 's' -> e.putString(k, v.drop(1)); 'b' -> e.putBoolean(k, v.drop(1).toBoolean()); 'i' -> e.putInt(k, v.drop(1).toInt()) }
        }
        e.commit()
    }
    box().edit().clear().commit()
}

internal fun MainActivity.askDevCode() {
    var typed = ""
    val c = vbox()
    val dots = label("_ _ _ _", 28f)
    dots.gravity = Gravity.CENTER
    c.addView(dots)
    var d: AlertDialog? = null
    fun press(k: String) {
        typed = if (k == "CLEAR") "" else if (k == "\u232b") typed.dropLast(1) else typed + k
        dots.text = (0 until 4).joinToString(" ") { if (it < typed.length) "\u25cf" else "_" }
        if (typed.length < 4) return
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(typed.toByteArray()).joinToString("") { "%02x".format(it) }
        if (hash == GATE) {
            d?.dismiss()
            enterTestLoc()
        } else {
            typed = ""
            dots.text = "_ _ _ _"
        }
    }
    for (keys in listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("CLEAR", "0", "\u232b"))) {
        val buttons = keys.map { k -> btn { press(k) }.also { it.text = k } }
        c.addView(row(*buttons.toTypedArray()))
    }
    d = dialog("Enter code", c, "Cancel")
}

private fun MainActivity.enterTestLoc() {
    snapshot()
    savedA = map.a
    savedB = map.b
    testLoc = true
    banner = TextView(this).also {
        it.text = "TEST LOC"
        it.setTextColor(Color.BLACK)
        it.setBackgroundColor(Color.rgb(255, 152, 0))
        it.setPadding(px(16), px(4), px(16), px(4))
        addContentView(it, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.CENTER_HORIZONTAL).also { l -> l.topMargin = px(96) })
    }
    status.text = "Test mode. Tap TEST LOC, then the map, to move yourself. Hold it to leave."
    renderPath()
}

internal fun MainActivity.leaveTestLoc() {
    val names = arrayOf("My position", "Other radios", "Markers and route")
    val on = BooleanArray(3)
    fun finish(apply: Boolean) {
        val a = map.a
        val b = map.b
        val extras = HashMap(map.extra)
        val planner = getSharedPreferences("planner", Context.MODE_PRIVATE)
        val marksNow = planner.all.filter { (k, v) -> v is String && (k.startsWith("mark") || k.startsWith("route") || k.startsWith("rep")) }
        val layoutNow = getSharedPreferences("layout", Context.MODE_PRIVATE).all.toMap()
        val eqA = store.eqA
        val eqB = store.eqB
        restoreSandbox()
        testLoc = false
        map.a = if (apply && on[0]) a else savedA
        map.b = if (apply && on[1]) b else savedB
        if (apply && on[1]) {
            val e = getSharedPreferences("layout", Context.MODE_PRIVATE).edit().clear()
            for ((k, v) in layoutNow) when (v) { is String -> e.putString(k, v); is Boolean -> e.putBoolean(k, v); is Int -> e.putInt(k, v) }
            e.apply()
            store.eqA = eqA
            store.eqB = eqB
        }
        if (apply && on[2]) {
            val e = planner.edit()
            for ((k, v) in marksNow) e.putString(k, v as String)
            e.apply()
        }
        map.extra.clear()
        if (apply && on[1]) map.extra.putAll(extras) else loadExtras()
        if (apply && on[1]) for ((ch, p) in extras) setExtra(ch, p[0], p[1])
        marks = store.marks()
        map.marks = marks
        route = store.route()
        map.route = route
        banner?.let { (it.parent as? ViewGroup)?.removeView(it) }
        target = ' '
        pathSpots = emptyList()
        clearCoverage()
        pointsChanged()
        refresh()
    }
    AlertDialog.Builder(this)
        .setTitle("Leave TEST LOC. Keep what?")
        .setMultiChoiceItems(names, on) { _, i, v -> on[i] = v }
        .setPositiveButton("Keep ticked") { _, _ -> finish(true) }
        .setNeutralButton("Discard all") { _, _ -> finish(false) }
        .setNegativeButton("Stay", null)
        .show()
}
