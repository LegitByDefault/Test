package com.example.coverageplanner

import android.app.AlertDialog
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.Toast

// Press-and-hold secondary functions, like the second legend on a radio key.
private class Fn(val id: String, val name: String, val run: MainActivity.() -> Unit)

internal var heldLetter = 'A'

private val FNS = listOf(
    Fn("thispath", "Path to this radio") {
        if (heldLetter == 'A') choosePath() else {
            pathSpots = emptyList()
            analyze('A', heldLetter)
        }
    },
    Fn("thiscov", "Coverage from this radio") {
        getSharedPreferences("layout", Context.MODE_PRIVATE).edit().putString("covFrom", if (heldLetter == 'A') "ME" else heldLetter.toString()).apply()
        refresh()
        coverage()
    },
    Fn("addrep", "Add repeater by hand") { showAddRepeater() },
    Fn("reps", "Repeaters") { showRepeaters() },
    Fn("marks", "Marker list") { showMarkerList() },
    Fn("run", "Run coverage") { coverage() },
    Fn("path", "Path analysis") { choosePath() },
    Fn("channel", "Channel") { pickChannel() },
    Fn("radius", "Radius") { showRadius() },
    Fn("covfrom", "Coverage") { showCoverageMode() },
    Fn("clearcov", "Clear coverage") { clearCoverage(); map.invalidate() },
    Fn("clearradio", "Clear a radio") { chooseClear() },
    Fn("reset", "Reset menu") { showReset() },
    Fn("tools", "Tools") { showTools() },
    Fn("offline", "Offline maps") { showOffline() },
    Fn("settings", "Settings") { showSettings() },
    Fn("myradios", "My radios") { showRadios() },
    Fn("codeplugs", "Code plugs") { showProfiles() },
    Fn("files", "Files & Backup") { showFolder() },
    Fn("team", "Team sharing") { showTeamShare() },
    Fn("nearby", "Nearby and messages") { showNearby() },
    Fn("whatif", "Antenna what-if") { showWhatIf() },
    Fn("beacon", "Send position by radio") { showBeacon() },
    Fn("help", "Help") { showHelp() },
    Fn("glossary", "Glossary") { showGlossary() },
    Fn("bug", "Bug report") { reportBug() }
)

// Headings for the long list, in the order they appear.
private val GROUPS = listOf(
    "THIS RADIO" to listOf("thispath", "thiscov"),
    "PATH AND COVERAGE" to listOf("path", "run", "covfrom", "radius", "channel", "whatif", "clearcov"),
    "MAP AND MARKERS" to listOf("marks", "reps", "addrep", "offline"),
    "RADIOS" to listOf("myradios", "codeplugs", "clearradio"),
    "TEAM" to listOf("nearby", "team", "beacon"),
    "SETUP AND HELP" to listOf("tools", "settings", "files", "reset", "help", "glossary", "bug")
)
private fun groupOf(f: Fn) = GROUPS.indexOfFirst { f.id in it.second }.let { if (it < 0) GROUPS.size else it }

private val KEYS = listOf(
    "SET MK", "SET RTE", "SET RADIO", "ENTER GPS", "A:", "B:", "C:", "D:", "E:", "F:", "G:", "H:", "I:", "Radio +", "PATH ANALYSIS", "COVERAGE:", "RADIUS:", "RUN COVERAGE",
    "MORE", "CHANNEL:", "TOOLS", "MARKERS", "REPEATERS", "OFFLINE MAPS", "SETTINGS", "HELP", "RESET"
)

private fun idOf(text: CharSequence): String? {
    val t = if (text.startsWith("LESS")) "MORE" else text.toString()
    return KEYS.firstOrNull { t.startsWith(it) }
}

private fun Context.keys() = getSharedPreferences("keys", Context.MODE_PRIVATE)
private fun Context.uses() = getSharedPreferences("keyuse", Context.MODE_PRIVATE)
private fun Context.assigned(key: String) = (keys().getString(key, "") ?: "").split(",").mapNotNull { id -> FNS.firstOrNull { it.id == id } }

internal var assigningKey = false
private var assignAll = false

internal class Key(context: Context) : Button(context) {
    init {
        setOnLongClickListener { (context as MainActivity).keyHeld(this) }
    }

    override fun performClick(): Boolean {
        val id = idOf(text)
        if (id != null) context.uses().edit().putInt(id, context.uses().getInt(id, 0) + 1).apply()
        return super.performClick()
    }

    override fun onDraw(canvas: Canvas) {
        val set = idOf(text)?.let { context.assigned(it) }.orEmpty()
        if (set.isEmpty()) return super.onDraw(canvas)
        val d = resources.displayMetrics.density
        canvas.save()
        canvas.translate(0f, -7 * d)
        super.onDraw(canvas)
        canvas.restore()
        val p = Paint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.rgb(255, 82, 82)
        p.textSize = 10 * d
        p.textAlign = Paint.Align.CENTER
        val full = set.joinToString(" + ") { it.name }
        val fit = p.breakText(full, true, width - 14 * d, null)
        canvas.drawText(if (fit < full.length) full.take((fit - 1).coerceAtLeast(0)) + "\u2026" else full, width / 2f, height - 9 * d, p)
    }
}

private fun isRadio(key: String) = key.length == 2 && key[1] == ':'
private fun fits(f: Fn, key: String) = isRadio(key) || !f.id.startsWith("this")
internal fun MainActivity.hasSecondary(c: Char) = assigned("$c:").isNotEmpty()

internal fun MainActivity.keyHeld(k: Key): Boolean {
    val id = idOf(k.text) ?: return false
    if (isRadio(id) && !unlocked()) return false
    if (isRadio(id)) heldLetter = id[0]
    if (assigningKey) {
        assigningKey = false
        pickShort(id)
        return true
    }
    val list = assigned(id)
    if (list.isEmpty()) return false
    runInOrder(list, 0)
    return true
}

// Each one waits for the previous popup or job to finish.
private fun MainActivity.runInOrder(list: List<Fn>, i: Int) {
    if (i >= list.size) return
    list[i].run.invoke(this)
    fun next() {
        window.decorView.postDelayed({
            if (window.decorView.hasWindowFocus() && !busy) runInOrder(list, i + 1) else next()
        }, 500)
    }
    if (i + 1 < list.size) next()
}

private fun redraw(v: View) {
    v.invalidate()
    if (v is ViewGroup) for (i in 0 until v.childCount) redraw(v.getChildAt(i))
}

// Tap functions in the order they should run. Tap again to take one off.
private fun MainActivity.pickFns(key: String, options: List<Fn>, asKeys: Boolean, done: () -> Unit = {}) {
    val order = assigned(key).toMutableList()
    val grouped = asKeys && assignAll
    val shown = (options + order).distinct().let { l -> if (grouped) l.sortedBy { groupOf(it) } else l }
    var heading = -1
    val box = vbox()
    val labels = ArrayList<Button>()
    fun paint() {
        for ((i, b) in labels.withIndex()) {
            val n = order.indexOf(shown[i])
            b.text = (if (n < 0) "" else if (order.size == 1) "\u2713  " else "\u2713 ${n + 1}.  ") + shown[i].name
        }
    }
    for (f in shown) {
        if (grouped && groupOf(f) != heading) {
            heading = groupOf(f)
            box.addView(label(GROUPS.getOrNull(heading)?.first ?: "OTHER", 13f).also {
                it.setTextColor(Color.rgb(255, 152, 0))
                it.setPadding(px(16), px(12), px(16), px(2))
            })
        }
        val click = {
            if (!order.remove(f)) order.add(f)
            paint()
        }
        val b = if (asKeys) btn { click() } else button("") { click() }
        b.setOnLongClickListener(null)
        b.isLongClickable = false
        labels.add(b)
        box.addView(if (asKeys) row(b) else b)
    }
    paint()
    fun save(value: String) {
        keys().edit().putString(key, value).apply()
        renderPath()
        redraw(window.decorView)
        done()
    }
    val d = AlertDialog.Builder(this)
        .setTitle("Hold " + key.trimEnd(':') + " to...")
        .setView(android.widget.ScrollView(this).also { it.addView(box) })
        .setPositiveButton("Save") { _, _ -> save(order.joinToString(",") { it.id }) }
        .setNeutralButton("Remove all") { _, _ -> save("") }
        .setNegativeButton("Cancel", null)
    d.show()
}

// Codes 0000 (everyday list) and 9999 (everything): then hold the key to set up.
internal fun MainActivity.startKeyAssign(full: Boolean) {
    assigningKey = true
    assignAll = full
    Toast.makeText(this, "Now hold the key you want to set up", Toast.LENGTH_LONG).show()
    status.text = "Hold the key you want to set up."
}

// Hold and slide on radio keys work only after a code has been entered.
internal fun Context.unlocked() = getSharedPreferences("unlock", Context.MODE_PRIVATE).getBoolean("on", false)
internal fun Context.unlock() = getSharedPreferences("unlock", Context.MODE_PRIVATE).edit().putBoolean("on", true).apply()

// A key leaves the screen once its job is on another key's hold, unless it holds a job itself.
private val MOVABLE = mapOf("HELP" to "help", "RESET" to "reset", "OFFLINE MAPS" to "offline", "SETTINGS" to "settings",
    "REPEATERS" to "reps", "MARKERS" to "marks", "TOOLS" to "tools", "CHANNEL:" to "channel")

internal fun MainActivity.hideMovedKeys() {
    val moved = KEYS.flatMap { assigned(it) }.map { it.id }.toSet()
    fun gone(id: String) = MOVABLE[id] in moved && assigned(id).isEmpty()
    fun walk(v: View) {
        if (v is Key) idOf(v.text)?.let { id ->
            if (id in MOVABLE) v.visibility = if (gone(id)) View.GONE else View.VISIBLE
            if (id == "MORE") v.visibility = if (assigned(id).isEmpty() && MOVABLE.keys.all { gone(it) }) View.GONE else View.VISIBLE
        }
        if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
    }
    walk(window.decorView)
}

// True when all four COVERAGE jobs are on hold keys in LOCATIONS & USERS.
internal fun MainActivity.coverageMovedUp(): Boolean {
    val up = KEYS.filter { isRadio(it) || it in listOf("SET MK", "SET RTE", "SET RADIO", "ENTER GPS", "Radio +") }
    val have = up.flatMap { assigned(it) }.map { it.id }.toSet()
    return have.containsAll(listOf("path", "covfrom", "radius", "run"))
}

// The short list: Coverage and Radius, then everyday functions and the ones used most.
internal fun MainActivity.pickShort(id: String) {
    assigningKey = false
    if (isRadio(id)) heldLetter = id[0]
    val used = uses().all.entries.sortedByDescending { it.value as Int }.mapNotNull { e ->
        FNS.firstOrNull { it.name.equals(e.key.trimEnd(':'), true) }
    }
    fun byId(vararg ids: String) = ids.mapNotNull { i -> FNS.firstOrNull { it.id == i } }
    val radio = if (isRadio(id)) byId("thispath", "thiscov") else emptyList()
    val list = if (assignAll) FNS else radio + byId("covfrom", "radius", "run", "path", "addrep", "channel", "settings") + used.take(4)
    pickFns(id, list.filter { fits(it, id) }.distinct(), true)
}
