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
private val FILES = listOf("planner", "layout", "codeplugs")
private fun Context.file(name: String) = getSharedPreferences(name, Context.MODE_PRIVATE)

// 1 = radios, 2 = markers, repeaters and route, 3 = everything else you've set up
private fun group(file: String, k: String) = when {
    file == "codeplugs" -> 3
    file == "layout" -> if (k.startsWith("cov")) 3 else 1
    listOf("mark", "route", "rep").any { k.lowercase().startsWith(it) } -> 2
    k.startsWith("eq") -> 1
    else -> 3
}

private fun Context.put(file: String, values: Map<String, Any?>, keys: Set<String>) {
    val e = file(file).edit()
    for (k in keys) when (val v = values[k]) {
        null -> e.remove(k)
        is String -> e.putString(k, v)
        is Boolean -> e.putBoolean(k, v)
        is Int -> e.putInt(k, v)
        is Long -> e.putLong(k, v)
        is Float -> e.putFloat(k, v)
        is Set<*> -> e.putStringSet(k, v.map { it.toString() }.toSet())
    }
    e.commit()
}

private fun Context.snapshot() {
    val e = box().edit().clear()
    for (f in FILES) {
        val o = JSONObject()
        for ((k, v) in file(f).all) {
            val type = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; else -> "t" }
            o.put(k, org.json.JSONArray().put(type).put(if (v is Set<*>) org.json.JSONArray(v.toList()) else v))
        }
        e.putString(f, o.toString())
    }
    e.commit()
}

// Also runs at startup, so closing the app mid-test can't leave test changes behind.
internal fun Context.restoreSandbox() {
    for (f in FILES) {
        val o = JSONObject(box().getString(f, null) ?: continue)
        val old = HashMap<String, Any?>()
        for (k in o.keys()) {
            val a = o.getJSONArray(k)
            old[k] = when (a.getString(0)) {
                "b" -> a.getBoolean(1)
                "i" -> a.getInt(1)
                "l" -> a.getLong(1)
                "f" -> a.getDouble(1).toFloat()
                "s" -> a.getString(1)
                else -> a.getJSONArray(1).let { l -> (0 until l.length()).map { l.getString(it) }.toSet() }
            }
        }
        put(f, old, old.keys + file(f).all.keys)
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
    val names = arrayOf("My position", "Other radios", "Markers, repeaters and route", "Settings, channel and code plugs")
    val on = BooleanArray(4)
    fun finish() {
        val a = map.a
        val b = map.b
        val tested = FILES.associateWith { HashMap<String, Any?>(file(it).all) }
        restoreSandbox()
        testLoc = false
        // copy back only what was ticked
        for (f in FILES) {
            val keys = (tested.getValue(f).keys + file(f).all.keys).filter { on[group(f, it)] }.toSet()
            put(f, tested.getValue(f), keys)
        }
        map.a = if (on[0]) a else savedA
        map.b = if (on[1]) b else savedB
        map.extra.clear()
        loadExtras()
        marks = store.marks()
        map.marks = marks
        route = store.route()
        map.route = route
        banner?.let { (it.parent as? ViewGroup)?.removeView(it) }
        target = ' '
        pathSpots = emptyList()
        clearCoverage()
        loadChannels()
        pointsChanged()
        refresh()
        autoSave()
    }
    AlertDialog.Builder(this)
        .setTitle("Leave TEST LOC. Keep what?")
        .setMultiChoiceItems(names, on) { _, i, v -> on[i] = v }
        .setPositiveButton("Keep ticked") { _, _ -> finish() }
        .setNeutralButton("Discard all") { _, _ -> on.fill(false); finish() }
        .setNegativeButton("Stay", null)
        .show()
}
