package com.example.coverageplanner

import android.animation.ValueAnimator
import android.app.AlertDialog
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.widget.FrameLayout
import android.widget.TextView
import android.widget.Toast

// Undo and redo: the app notes what changed and keeps the last 30 steps while it's open.
private data class State(val prefs: Map<String, Map<String, Any?>>, val a: List<Double>?, val b: List<Double>?)
private class Step(val name: String, val before: State, val after: State)

private val undone = ArrayList<Step>()
private val done = ArrayList<Step>()
private var last: State? = null
private var lastTest = false

private val SETTINGS_KEYS = mapOf("fIdx" to "Channel", "radiusKm" to "Radius", "clutter" to "Surroundings", "units" to "Units", "covMode" to "Coverage", "teamName" to "My name")

private fun kept(file: String, k: String) = file != "planner" || k in SETTINGS_KEYS || k.startsWith("eq") ||
    listOf("mark", "route", "rep").any { k.lowercase().startsWith(it) }

private fun MainActivity.state() = State(
    listOf("planner", "layout", "keys").associateWith { f -> getSharedPreferences(f, Context.MODE_PRIVATE).all.filter { kept(f, it.key) } },
    map.a?.toList(), map.b?.toList()
)

private fun describe(x: State, y: State): String {
    val out = LinkedHashSet<String>()
    if (x.a != y.a) out.add(if (y.a == null) "Cleared A" else "Placed A")
    if (x.b != y.b) out.add(if (y.b == null) "Cleared B" else "Placed B")
    for (f in x.prefs.keys) {
        val old = x.prefs.getValue(f)
        val new = y.prefs.getValue(f)
        for (k in old.keys + new.keys) {
            if (old[k] == new[k]) continue
            out.add(when {
                f == "keys" -> "Hold function"
                k.startsWith("pt") && f == "layout" -> (if (new[k] == null) "Cleared " else "Placed ") + k.drop(2)
                k.startsWith("name") -> "Name " + k.drop(4)
                f == "layout" && k.startsWith("cov") -> "Coverage choice"
                f == "layout" -> "Radio keys"
                k.lowercase().startsWith("mark") -> "Markers"
                k.lowercase().startsWith("route") -> "Route"
                k.lowercase().startsWith("rep") -> "Repeaters"
                k.startsWith("eq") -> "Radio " + k.drop(2)
                else -> SETTINGS_KEYS[k] ?: k
            })
        }
    }
    return out.take(3).joinToString(", ")
}

private fun MainActivity.record() {
    if (testLoc != lastTest) {
        // the sandbox has its own history
        done.clear()
        undone.clear()
        lastTest = testLoc
        last = null
    }
    val now = state()
    val was = last
    last = now
    if (was == null || was == now) return
    done.add(Step(describe(was, now), was, now))
    if (done.size > 30) done.removeAt(0)
    undone.clear()
}

internal fun MainActivity.watchChanges() {
    window.decorView.postDelayed(object : Runnable {
        override fun run() {
            if (isDestroyed) return
            record()
            window.decorView.postDelayed(this, 700)
        }
    }, 700)
}

private fun MainActivity.apply(from: State, to: State) {
    for ((f, new) in to.prefs) {
        val old = from.prefs.getValue(f)
        val e = getSharedPreferences(f, Context.MODE_PRIVATE).edit()
        for (k in old.keys + new.keys) {
            if (old[k] == new[k]) continue
            when (val v = new[k]) {
                null -> e.remove(k)
                is String -> e.putString(k, v)
                is Boolean -> e.putBoolean(k, v)
                is Int -> e.putInt(k, v)
                is Long -> e.putLong(k, v)
                is Float -> e.putFloat(k, v)
                is Set<*> -> e.putStringSet(k, v.map { it.toString() }.toSet())
            }
        }
        e.commit()
    }
    map.a = to.a?.toDoubleArray()
    map.b = to.b?.toDoubleArray()
    map.extra.clear()
    loadExtras()
    marks = store.marks()
    map.marks = marks
    route = store.route()
    map.route = route
    target = ' '
    clearCoverage()
    loadChannels()
    pointsChanged()
    refresh()
    last = state()
}

// Shows the next three steps; picking one goes back (or forward) that far.
internal fun MainActivity.history(redo: Boolean) {
    record()
    val from = if (redo) undone else done
    val to = if (redo) done else undone
    if (from.isEmpty()) {
        Toast.makeText(this, if (redo) "Nothing to redo" else "Nothing to undo", Toast.LENGTH_SHORT).show()
        return
    }
    val items = from.asReversed().take(3).mapIndexed { i, s -> "${i + 1}.  ${s.name}" }.toTypedArray()
    AlertDialog.Builder(this).setTitle(if (redo) "Redo" else "Undo").setItems(items) { _, n ->
        repeat(n + 1) {
            val s = from.removeAt(from.size - 1)
            if (redo) apply(s.before, s.after) else apply(s.after, s.before)
            to.add(s)
        }
    }.setNegativeButton("Cancel", null).show()
}

private var torchOn = false
private var pulse: ValueAnimator? = null

// Hold for the flashlight. The F pulses green and white while it's lit.
internal fun MainActivity.addTorch(host: FrameLayout) {
    val f = TextView(this)
    f.text = "F"
    f.textSize = 20f
    f.gravity = Gravity.CENTER
    f.setTypeface(null, android.graphics.Typeface.BOLD)
    f.setTextColor(Color.WHITE)
    f.background = android.graphics.drawable.GradientDrawable().also {
        it.shape = android.graphics.drawable.GradientDrawable.OVAL
        it.setColor(Color.argb(220, 20, 20, 28))
        it.setStroke(px(1), Color.LTGRAY)
    }
    fun show() {
        pulse?.cancel()
        f.setTextColor(Color.WHITE)
        if (torchOn) pulse = ValueAnimator.ofArgb(Color.rgb(0, 230, 90), Color.WHITE).also { a ->
            a.duration = 700
            a.repeatCount = ValueAnimator.INFINITE
            a.repeatMode = ValueAnimator.REVERSE
            a.addUpdateListener { f.setTextColor(it.animatedValue as Int) }
            a.start()
        }
    }
    f.setOnLongClickListener {
        try {
            val cm = getSystemService(android.hardware.camera2.CameraManager::class.java)
            val id = cm.cameraIdList.first { cm.getCameraCharacteristics(it).get(android.hardware.camera2.CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            cm.setTorchMode(id, !torchOn)
            torchOn = !torchOn
            show()
        } catch (t: Throwable) {
            Toast.makeText(this, "Couldn't use the flashlight", Toast.LENGTH_SHORT).show()
        }
        true
    }
    show()
    host.addView(f, FrameLayout.LayoutParams(px(48), px(48), Gravity.TOP or Gravity.END).also { it.setMargins(0, px(10), px(10), 0) })
}
