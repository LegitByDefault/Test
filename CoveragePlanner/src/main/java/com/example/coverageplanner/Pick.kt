package com.example.coverageplanner

import android.app.AlertDialog
import android.widget.Toast

// A radio that can be picked: a placed point, or a teammate seen on the map.
internal class Spot(val key: String, val label: String, val lat: Double, val lon: Double, val radio: Char)

internal fun MainActivity.spots(): List<Spot> {
    val points = ('A'..'I').mapNotNull { c ->
        pointOf(c)?.let { Spot(c.toString(), if (c == 'A') "A (me)" else "$c  " + eq(radioName(c)).name, it[0], it[1], c) }
    }
    return points + map.members.map { Spot("team:" + it.name, it.name, it.lat, it.lon, 'B') }
}

// Tick any number of radios, or take them all.
private fun MainActivity.pickRadios(title: String, keys: List<String>, labels: List<String>, on: BooleanArray, all: () -> Unit, ok: (List<String>) -> Unit) {
    AlertDialog.Builder(this)
        .setTitle(title)
        .setMultiChoiceItems(labels.toTypedArray(), on) { _, i, v -> on[i] = v }
        .setPositiveButton("OK") { _, _ -> ok(keys.filterIndexed { i, _ -> on[i] }) }
        .setNeutralButton("ALL RADIOS") { _, _ -> all() }
        .setNegativeButton("Cancel", null)
        .show()
}

internal fun MainActivity.choosePath() {
    val s = spots()
    if (s.size < 2) {
        Toast.makeText(this, "Place at least two radios first", Toast.LENGTH_SHORT).show()
        return
    }
    if (s.size == 2) return runPath(s)
    val before = pathSpots.map { it.key }
    pickRadios("Check paths between", s.map { it.key }, s.map { it.label }, BooleanArray(s.size) { s[it].key in before }, { runPath(s) }) { keys ->
        if (keys.size < 2) Toast.makeText(this, "Tick at least two", Toast.LENGTH_SHORT).show()
        else runPath(s.filter { it.key in keys })
    }
}

// Lines are drawn only between the radios picked. The graph shows the first placed pair.
private fun MainActivity.runPath(sel: List<Spot>) {
    if (busy) return stillWorking()
    pathSpots = sel
    map.links = emptyList()
    val placed = sel.filter { !it.key.startsWith("team:") }
    if (placed.size >= 2) {
        analyze(placed[0].radio, placed[1].radio)
        return
    }
    busy = true
    Thread {
        try {
            val lines = pairLines(sel)
            runOnUiThread {
                map.links = lines
                map.invalidate()
                status.text = "Radios: " + sel.joinToString(", ") { it.label } + "\nPaths checked."
            }
        } catch (t: Throwable) {
            say("Path check failed: " + t.message)
        } finally {
            busy = false
        }
    }.start()
}

// One colored line per pair. The weaker direction sets the color. Call off the main thread.
internal fun MainActivity.pairLines(sel: List<Spot>): List<LinkLine> {
    val pairs = sel.indices.flatMap { i -> (i + 1 until sel.size).map { sel[i] to sel[it] } }
    val margins = pairs.mapNotNull { (p, q) ->
        val d = Geo.dist(p.lat, p.lon, q.lat, q.lon)
        val z = if (d < 15000) 12 else 11
        val brg = Geo.bearing(p.lat, p.lon, q.lat, q.lon)
        val n = (d / 300).toInt().coerceAtLeast(2)
        val tiles = (0..n).map { k ->
            val at = if (k == n) doubleArrayOf(q.lat, q.lon) else Geo.dest(p.lat, p.lon, brg, d * k / n)
            val t = dem.tileOf(at[0], at[1], z)
            Triple(z, t.first, t.second)
        }.toSet()
        say("Checking ${p.label} to ${q.label}...")
        if (dem.prefetch(tiles) { _, _ -> } > 0) null
        else {
            val r = Prop.analyze(link(p.radio, q.radio), p.lat, p.lon, q.lat, q.lon) { la, lo -> dem.elev(la, lo, z).let { if (it.isNaN()) 0.0 else it } }
            Triple(p, q, minOf(r.marginAB, r.marginBA))
        }
    }
    val reached = margins.filter { it.first.key == "A" && it.third >= 0 }.map { it.second.key }.toSet() + "A"
    if (sel.size > 2) runOnUiThread { map.postDelayed({ showResults(margins) }, 500) }
    val haveMe = sel.any { it.key == "A" }
    return margins.map { (p, q, m) -> LinkLine(p.lat, p.lon, q.lat, q.lon, m, haveMe && (p.key !in reached || q.key !in reached)) }
}

// Every pair in words. Tapping a pair of placed radios opens its graph.
private fun MainActivity.showResults(found: List<Triple<Spot, Spot, Double>>) {
    val items = found.map { (p, q, m) ->
        val word = if (m < 0) "no" else if (m < store.fade) "marginal" else "good"
        "${p.key.removePrefix("team:")} \u2013 ${q.key.removePrefix("team:")}:  $word  (%+.0f dB)".format(m)
    }
    val chains = relayChains(found, store.fade)
    val rows = (chains.map { it.first } + items).toTypedArray()
    android.app.AlertDialog.Builder(this)
        .setTitle("Paths")
        .setItems(rows) { _, row ->
            if (row < chains.size) {
                // show just the chain on the map
                map.links = chains[row].second
                map.invalidate()
                status.text = chains[row].first
                return@setItems
            }
            val i = row - chains.size
            val (p, q, _) = found[i]
            if (!p.key.startsWith("team:") && !q.key.startsWith("team:")) {
                pathSpots = listOf(p, q)
                analyze(p.radio, q.radio)
            }
        }
        .setNegativeButton("Close", null)
        .show()
}

// For each radio you can't reach directly: who could pass a message along, by voice.
// Fewest hops wins, then the strongest weakest link. Solid links are tried before marginal ones.
private fun relayChains(found: List<Triple<Spot, Spot, Double>>, fade: Double): List<Pair<String, List<LinkLine>>> {
    val spots = found.flatMap { listOf(it.first, it.second) }.distinctBy { it.key }
    if (spots.none { it.key == "A" }) return emptyList()
    fun name(k: String) = if (k == "A") "you" else k.removePrefix("team:")
    fun link(x: String, y: String) = found.first { (it.first.key == x && it.second.key == y) || (it.first.key == y && it.second.key == x) }
    fun search(floor: Double, goal: String): List<String>? {
        var front = mapOf("A" to (listOf("A") to Double.MAX_VALUE))
        val seen = hashSetOf("A")
        while (front.isNotEmpty()) {
            val next = HashMap<String, Pair<List<String>, Double>>()
            for ((from, path) in front) for (to in spots.map { it.key }) {
                if (to in seen) continue
                val m = link(from, to).third
                if (m < floor) continue
                val weakest = minOf(path.second, m)
                if (weakest > (next[to]?.second ?: -1e9)) next[to] = (path.first + to) to weakest
            }
            next[goal]?.let { return it.first }
            seen.addAll(next.keys)
            front = next
        }
        return null
    }
    return spots.map { it.key }.filter { it != "A" && link("A", it).third < 0 }.map { goal ->
        val path = search(fade, goal) ?: search(0.0, goal)
        if (path == null) "No relay to ${name(goal)}" to emptyList<LinkLine>()
        else {
            val hops = path.zipWithNext().map { (x, y) -> link(x, y) }
            val weak = hops.minByOrNull { it.third }!!
            val text = "Relay: " + path.joinToString(" \u2192 ") { name(it) } +
                "\nweakest ${name(weak.first.key)} \u2013 ${name(weak.second.key)} (%+.0f dB)".format(weak.third)
            text to hops.map { (a, b, m) -> LinkLine(a.lat, a.lon, b.lat, b.lon, m) }
        }
    }
}
