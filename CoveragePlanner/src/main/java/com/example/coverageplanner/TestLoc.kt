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
private val FILES = listOf("planner", "layout", "codeplugs", "keys")
private fun Context.file(name: String) = getSharedPreferences(name, Context.MODE_PRIVATE)

// 1 = radios, 2 = markers, repeaters and route, 3 = everything else you've set up
private fun group(file: String, k: String) = when {
    file == "codeplugs" || file == "keys" -> 3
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

private fun Context.saved(f: String): HashMap<String, Any?>? {
    val o = JSONObject(box().getString(f, null) ?: return null)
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
    return old
}

// Also runs at startup, so closing the app mid-test can't leave test changes behind.
internal fun Context.restoreSandbox() {
    for (f in FILES) {
        val old = saved(f) ?: continue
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
        if (typed == "0000" || typed == "9999") {
            unlock()
            d?.dismiss()
            startKeyAssign(typed == "9999")
            return
        }
        if (typed == "1234") {
            thankYou()
            typed = ""
            dots.text = "_ _ _ _"
            return
        }
        val hash = java.security.MessageDigest.getInstance("SHA-256").digest(typed.toByteArray()).joinToString("") { "%02x".format(it) }
        if (hash == GATE) {
            unlock()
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

private fun MainActivity.thankYou() {
    val t = dialog("Thank you!", label("Thank you for choosing SignalMap - Please report bugs!", 18f).also { it.gravity = Gravity.CENTER; it.setPadding(px(16), px(8), px(16), px(8)) }, "Close")
    window.decorView.postDelayed({ if (t.isShowing) t.dismiss() }, 5000)
}

private fun objects(json: Any?): LinkedHashMap<String, JSONObject> {
    val a = org.json.JSONArray(json as? String ?: "[]")
    val out = LinkedHashMap<String, JSONObject>()
    for (i in 0 until a.length()) a.optJSONObject(i)?.let { out[it.optString("i", it.toString())] = it }
    return out
}

// One tick box for each thing that changed in the sandbox.
internal fun MainActivity.leaveTestLoc() {
    val now = FILES.associateWith { HashMap<String, Any?>(file(it).all) }
    val old = FILES.associateWith { saved(it) ?: HashMap() }
    val testA = map.a
    val testB = map.b
    val shading = map.overlays
    val lines = map.links
    val spots = pathSpots
    val names = ArrayList<String>()
    val apply = ArrayList<() -> Unit>()
    val after = ArrayList<() -> Unit>()
    fun item(name: String, run: () -> Unit) {
        names.add(name)
        apply.add(run)
    }
    fun copy(f: String, keys: List<String>) = put(f, now.getValue(f), keys.toSet())
    fun changed(f: String) = (now.getValue(f).keys + old.getValue(f).keys).filter { now.getValue(f)[it] != old.getValue(f)[it] }

    if (shading.isNotEmpty()) item("Coverage map on screen") { after.add { map.overlays = shading } }
    if (lines.isNotEmpty()) item("Path lines on screen") { after.add { map.links = lines; pathSpots = spots } }
    if (testA?.toList() != savedA?.toList()) item("My position") { savedA = testA }

    val radioKeys = (changed("planner").filter { group("planner", it) == 1 } + changed("layout").filter { group("layout", it) == 1 })
    for (c in 'A'..'I') {
        val inPlanner = radioKeys.filter { it == "eq$c" }
        val inLayout = radioKeys.filter { it == "radio$c" || it == "off$c" || it == "pt$c" || it == "name$c" }
        val movedB = c == 'B' && testB?.toList() != savedB?.toList()
        if (inPlanner.isEmpty() && inLayout.isEmpty() && !movedB) continue
        item(if (c == 'A') "My radio and name" else "Radio $c") {
            copy("planner", inPlanner)
            copy("layout", inLayout + "rows")
            if (movedB) savedB = testB
        }
    }

    for (k in changed("planner").filter { group("planner", it) == 2 }) {
        if (k.startsWith("route")) {
            item("Route") { copy("planner", listOf(k)) }
            continue
        }
        val was = objects(old.getValue("planner")[k])
        val isNow = objects(now.getValue("planner")[k])
        val kind = if (k.startsWith("mark")) "marker" else "repeater"
        for (id in was.keys + isNow.keys) {
            val before = was[id]
            val test = isNow[id]
            if (before?.toString() == test?.toString()) continue
            val verb = if (before == null) "New" else if (test == null) "Deleted" else "Changed"
            item("$verb $kind: " + (test ?: before)!!.optString("n", "unnamed")) {
                val cur = objects(file("planner").getString(k, "[]"))
                if (test == null) cur.remove(id) else cur[id] = test
                file("planner").edit().putString(k, org.json.JSONArray(cur.values.toList()).toString()).commit()
            }
        }
    }

    val friendly = mapOf("fIdx" to "Channel", "radiusKm" to "Radius", "units" to "Units", "clutter" to "Surroundings",
        "teamName" to "My map name", "covFrom" to "Coverage choice", "covTwo" to "Two-way coverage")
    for (f in listOf("planner", "layout")) for (k in changed(f).filter { group(f, it) == 3 && !it.startsWith("map") })
        item(friendly[k] ?: "Setting: $k") { copy(f, listOf(k)) }
    if (changed("codeplugs").isNotEmpty()) item("Code plugs") { copy("codeplugs", changed("codeplugs")) }

    if (changed("keys").isNotEmpty()) item("Secondary keys") { copy("keys", changed("keys")) }

    val on = BooleanArray(names.size)
    fun finish() {
        restoreSandbox()
        testLoc = false
        for (i in on.indices) if (on[i]) apply[i]()
        map.a = savedA
        map.b = savedB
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
        after.forEach { it() }
        map.invalidate()
        autoSave()
    }
    val d = AlertDialog.Builder(this).setTitle(if (names.isEmpty()) "Leave TEST LOC? Nothing changed." else "Leave TEST LOC. Keep what?")
    if (names.isNotEmpty()) d.setMultiChoiceItems(names.toTypedArray(), on) { _, i, v -> on[i] = v }
    d.setPositiveButton(if (names.isEmpty()) "Leave" else "Keep ticked") { _, _ -> finish() }
        .setNeutralButton(if (names.isEmpty()) null else "Discard all") { _, _ -> on.fill(false); finish() }
        .setNegativeButton("Stay", null)
        .show()
}

// Named setups the user can go back to.
internal fun MainActivity.savePreset() {
    if (testLoc) return
    val e = android.widget.EditText(this)
    e.hint = "Name for this setup"
    e.isSingleLine = true
    dialog("Save current setup", e, "Save", {
        val name = e.text.toString().trim().take(30)
        if (name.isNotEmpty()) {
            snapshot()
            val o = JSONObject()
            for (f in FILES) o.put(f, box().getString(f, "{}"))
            file("presets").edit().putString(name, o.toString()).apply()
            box().edit().clear().commit()
            status.text = "Saved setup: $name"
        }
    }, "Cancel")
}

internal fun MainActivity.loadPreset() {
    val names = file("presets").all.keys.sorted()
    if (testLoc || names.isEmpty()) {
        status.text = "No saved setups. Use Save current setup first."
        return
    }
    AlertDialog.Builder(this).setTitle("Reset to").setItems(names.toTypedArray()) { _, i ->
        val o = JSONObject(file("presets").getString(names[i], "{}")!!)
        val e = box().edit()
        for (f in FILES) e.putString(f, o.getString(f))
        e.commit()
        restoreSandbox()
        clearCoverage()
        map.a = null
        map.b = null
        map.extra.clear()
        loadExtras()
        marks = store.marks()
        map.marks = marks
        route = store.route()
        map.route = route
        target = ' '
        loadChannels()
        pointsChanged()
        refresh()
        status.text = "Reset to ${names[i]}."
    }.setNegativeButton("Cancel", null).show()
}
