package com.example.coverageplanner

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.cos
import kotlin.math.max

// ---------- tiny UI helpers ----------
internal fun Activity.px(v: Int) = (v * resources.displayMetrics.density).toInt()

internal fun Activity.vbox(): LinearLayout {
    val l = LinearLayout(this)
    l.orientation = LinearLayout.VERTICAL
    l.setPadding(px(14), px(8), px(14), px(8))
    return l
}

internal fun Activity.label(s: String, size: Float = 13f): TextView {
    val t = TextView(this)
    t.text = s
    t.textSize = size
    t.setPadding(0, px(6), 0, px(2))
    return t
}

internal fun Activity.button(s: String, onClick: () -> Unit): Button {
    val b = Button(this)
    b.text = s
    b.isAllCaps = false
    b.textSize = 13f
    b.setOnClickListener { onClick() }
    return b
}

/** mode 0 = text, 1 = signed decimal number */
internal fun Activity.input(hint: String, value: String, mode: Int = 0): EditText {
    val e = EditText(this)
    e.hint = hint
    e.setText(value)
    if (mode == 1) e.inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
    return e
}

internal fun Activity.dialog(title: String, content: View, ok: String? = "OK", onOk: (() -> Unit)? = null, cancel: String? = null): AlertDialog {
    val sv = ScrollView(this)
    sv.addView(content)
    val b = AlertDialog.Builder(this).setTitle(title).setView(sv)
    if (ok != null) b.setPositiveButton(ok) { _, _ -> onOk?.invoke() }
    if (cancel != null) b.setNegativeButton(cancel, null)
    val d = b.create()
    d.show()
    return d
}

internal fun Activity.confirm(msg: String, yes: String, onYes: () -> Unit) {
    AlertDialog.Builder(this).setMessage(msg).setPositiveButton(yes) { _, _ -> onYes() }.setNegativeButton("Cancel", null).show()
}

private fun num(e: EditText, d: Double) = e.text.toString().trim().toDoubleOrNull() ?: d

// ---------- Help ----------
internal fun MainActivity.showHelp() {
    val t = label(
        """QUICK START
1. Tap the map to drop A, then tap again for B. "Tap sets" switches between A, B and markers.
2. Analyze path A\u2194B draws the side view of the terrain between them and says whether a radio link is likely.
3. Run coverage paints where a radio at one end can be heard: green = reliable, yellow = usable.

POINTS
\u2022 GPS \u2192 A puts A on your location. The \u25ce button on the map just centers the map on you.
\u2022 Paste coords \u2192 B reads your clipboard. It understands decimal degrees, degrees+minutes, DMS, N/S/E/W letters, UTM, MGRS, and map links (Google, Apple, OSM, geo:). If a longitude has no W or minus sign and the place would be far from here, it assumes West.
\u2022 Copy A / Copy B copies coordinates plus a map link, ready to paste into a text message. Tap A or B on the map for more options.

COVERAGE
\u2022 Tap the Coverage button to choose: from A, from B, two-way (the weaker direction, which is what a real conversation needs), or both A and B drawn in two color sets.
\u2022 Tap the Radius button to pick a size. Auto sizes the circle to the radio's own horizon (up to 150 km); pick a number, or Custom for anything up to about 400. Big circles use coarser terrain.
\u2022 Green = reliable, yellow = usable. Both-A-and-B: A is green/yellow, B is cyan/purple.
\u2022 A long clear link, like ridge to ridge, can reach much farther than flat ground does. The model accounts for how high each antenna really stands above its surroundings.

BLOCKING TERRAIN
When the path is blocked, a pulsing red ! marks the ridge on the map. Tap it to save it as a marker, copy its coordinates, or find relay spots.

RELAY POS LX
Tools > Relay POS LX searches around A and B for places where a third radio could hear both. Tap a result and the app drops a marker, draws both hops, shows the weaker hop's path analysis, and paints that spot's coverage, so you can check it's worth the hike before you go.

TEAM POSITIONS
\u2022 Tools > Team sharing: over the internet. Make a team code, give it to your team, and everyone appears on each other's maps. Encrypted; only people with the code can see you.
\u2022 Tools > Position sharing over the radio: no signal needed. Your phone sends a short burst of tones through your radio; teammates' phones decode it from their radio's speaker. Read Radio rules first: GMRS bursts must be 1 second or shorter and 30 seconds apart, on 462 MHz channels.

RADIOS ON THE MAP
Tap any marker and tick "This marker is a radio", then pick its radio. A, B and radio markers all join the team link matrix (with link lines and optional coverage for each) and the antenna height what-if.

MAP
\u2022 Terrain: shaded relief, works anywhere. Satellite and Topo (US only) show trees, buildings, trails. Use them to judge what the model can't see.
\u2022 Offline maps downloads an area so everything works with no signal. GPS and compass never need signal.

MARKERS
Tap sets: marker, then tap the map to drop one. Each marker has a type with its own color and symbol (Settings > Marker types): danger, water, camp, extraction, radio, repeater and more. Tap a marker to edit, copy its coordinates, or make it A or B.

COMPASS
The strip above the map. Tap the N button to hide or show it. Hold the phone flat or upright; if it says to wave in a figure 8, do that to calibrate. Settings switches between true and magnetic north (Alaska's declination is large, so it matters).

HOW THE ESTIMATE WORKS
Free-space and ground-reflection loss, plus knife-edge diffraction over ridges (earth radius 4/3), using free terrain data at roughly 20-40 m resolution. Trees, buildings and body loss are a flat allowance (Settings). It's a planning aid, not a guarantee: test important links on the air.

PRIVACY
Everything stays on your phone. Map and terrain tiles come from AWS terrain data and the USGS National Map."""
            .replace("\\u2194", "\u2194").replace("\\u2192", "\u2192").replace("\\u2022", "\u2022").replace("\\u25ce", "\u25ce")
    )
    val c = vbox()
    c.addView(t)
    dialog("Help", c, "Close")
}

// ---------- Settings ----------
internal fun MainActivity.showSettings() {
    val c = vbox()
    val bUnits = button("") {}
    val bNorth = button("") {}
    val bFmt = button("") {}
    fun upd() {
        bUnits.text = "Units: " + if (store.units == 0) "metric (km, m)" else "imperial (mi, ft)"
        bNorth.text = "Compass north: " + if (store.trueNorth) "True" else "Magnetic"
        bFmt.text = "Coordinates: " + Coords.formatNames[store.coordFmt]
    }
    bUnits.setOnClickListener { store.units = 1 - store.units; upd() }
    bNorth.setOnClickListener { store.trueNorth = !store.trueNorth; upd() }
    bFmt.setOnClickListener { store.coordFmt = (store.coordFmt + 1) % Coords.formatNames.size; upd() }
    upd()
    val fSens = input("dBm", store.sens.toString(), 1)
    val fClut = input("dB", store.clutter.toString(), 1)
    val fFade = input("dB", store.fade.toString(), 1)
    c.addView(bUnits)
    c.addView(bNorth)
    c.addView(bFmt)
    c.addView(label("Receiver sensitivity (dBm). Lower = hears weaker signals. Typical handheld: -115 to -120."))
    c.addView(fSens)
    c.addView(label("Trees / buildings / body allowance (dB). More in forest and town, less in open country."))
    c.addView(fClut)
    c.addView(label("Margin counted as reliable (dB). Higher = pickier green zone."))
    c.addView(fFade)
    c.addView(button("My radios (add custom, e.g. your manpack)") { showRadios() })
    c.addView(button("Marker types and colors") { showTypes() })
    c.addView(button("Offline maps and saved data") { showOffline() })
    c.addView(button("Restore default settings") {
        store.resetSettings()
        fSens.setText(store.sens.toString())
        fClut.setText(store.clutter.toString())
        fFade.setText(store.fade.toString())
        upd()
    })
    dialog("Settings", c, "Save", {
        store.sens = num(fSens, store.sens)
        store.clutter = num(fClut, store.clutter)
        store.fade = num(fFade, store.fade)
        refresh()
        updateBearings()
    }, "Cancel")
}

// ---------- Reset ----------
internal fun MainActivity.showReset() {
    val items = arrayOf("Clear coverage overlay", "Clear points A and B", "Clear the route", "Clear everything on the map (A, B, route, coverage, results)", "Delete ALL markers")
    AlertDialog.Builder(this).setTitle("Reset / clear").setItems(items) { _, i ->
        when (i) {
            0 -> clearCoverage()
            1 -> clearPoints()
            2 -> {
                route.clear()
                store.saveRoute(route)
                routeChanged()
                showProfileView()
            }
            3 -> {
                clearCoverage()
                clearPoints()
                route.clear()
                store.saveRoute(route)
                routeChanged()
                showProfileView()
                status.text = "Cleared."
            }
            else -> confirm("Delete all ${marks.size} markers? This can't be undone.", "Delete") {
                marks.clear()
                store.saveMarks(marks)
                pushMarks()
            }
        }
    }.setNegativeButton("Cancel", null).show()
}

// ---------- Paste ----------
internal fun MainActivity.showPasteDialog(prefill: String) {
    val c = vbox()
    c.addView(label("I couldn't find coordinates in your clipboard. Paste or type them here. Accepted:\n61.2181, -149.9003\n61.2181N 149.9003W\n61\u00b013'05\"N 149\u00b054'01\"W\n61 13.086 N 149 54.018 W\n6V 344247 6790537 (UTM)\n06VUN4424790536 (MGRS)\nGoogle / Apple / OSM map links"))
    val e = input("Coordinates", prefill, 0)
    e.minLines = 2
    c.addView(e)
    val d = dialog("Paste coordinates", c, "Set B", null, "Cancel")
    d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val p = Coords.parse(e.text.toString(), map.cLat, map.cLon)
        if (p == null) {
            Toast.makeText(this, "Still can't read that. Check the numbers.", Toast.LENGTH_LONG).show()
        } else {
            setPoint('B', p.lat, p.lon, true)
            status.text = "B set to " + Coords.format(p.lat, p.lon, store.coordFmt) + (if (p.note.isNotEmpty()) "\n" + p.note else "")
            d.dismiss()
        }
    }
}

// ---------- A / B point actions ----------
internal fun MainActivity.showPointDialog(kind: String) {
    val p = (if (kind == "A") map.a else map.b) ?: return
    val items = arrayOf("Copy for SMS (coordinates + map link)", "Copy plain coordinates", "Center map here", "Remove point $kind")
    AlertDialog.Builder(this).setTitle("$kind: " + Coords.format(p[0], p[1], store.coordFmt)).setItems(items) { _, i ->
        when (i) {
            0 -> copyPoint(kind[0], true)
            1 -> copyPoint(kind[0], false)
            2 -> map.centerOn(p[0], p[1])
            else -> {
                if (kind == "A") map.a = null else map.b = null
                pointsChanged()
            }
        }
    }.show()
}

// ---------- Markers ----------
internal fun MainActivity.typeLabel(t: MType) = (glyph(t.symbol).ifEmpty { "\u25cf" }) + " " + t.name

internal fun MainActivity.showMarkerEditor(m: Mark?, lat: Double, lon: Double) {
    val c = vbox()
    var typeId = m?.typeId ?: (if (types.any { it.id == store.lastType }) store.lastType else types[0].id)
    val name = input("Name", m?.name ?: "", 0)
    val note = input("Note (optional)", m?.note ?: "", 0)
    val bType = button("") {}
    fun upd() {
        val t = types.first { it.id == typeId }
        bType.text = "Type: ${typeLabel(t)}  (tap to change)"
        bType.setTextColor(t.color)
    }
    bType.setOnClickListener {
        val i = types.indexOfFirst { it.id == typeId }
        typeId = types[(i + 1) % types.size].id
        upd()
    }
    upd()
    var radioName = m?.radio ?: "Handheld 5 W"
    val cbRadio = CheckBox(this)
    cbRadio.text = "This marker is a radio (used by the team link matrix and the height what-if)"
    cbRadio.isChecked = m?.isRadio ?: false
    val bRadio = button("") {}
    fun updR() {
        bRadio.text = "Radio here: $radioName  (tap to change)"
        bRadio.visibility = if (cbRadio.isChecked) View.VISIBLE else View.GONE
    }
    bRadio.setOnClickListener {
        val names = equips().map { it.name }
        radioName = names[(names.indexOf(radioName) + 1) % names.size]
        updR()
    }
    cbRadio.setOnCheckedChangeListener { _, _ -> updR() }
    updR()
    c.addView(label(Coords.format(lat, lon, store.coordFmt)))
    c.addView(name)
    c.addView(bType)
    c.addView(note)
    c.addView(cbRadio)
    c.addView(bRadio)
    lateinit var d: AlertDialog
    if (m != null) {
        c.addView(button("Set as A") { d.dismiss(); setPoint('A', m.lat, m.lon, false) })
        c.addView(button("Set as B") { d.dismiss(); setPoint('B', m.lat, m.lon, false) })
        c.addView(button("Copy for SMS (coordinates + link)") {
            getSystemService(android.content.ClipboardManager::class.java)
                .setPrimaryClip(android.content.ClipData.newPlainText("marker", m.name + "\n" + Coords.shareText(m.lat, m.lon, store.coordFmt)))
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
        })
        c.addView(button("Delete marker") {
            d.dismiss()
            marks.remove(m)
            store.saveMarks(marks)
            pushMarks()
        })
    }
    d = dialog(if (m == null) "New marker" else "Edit marker", c, "Save", {
        val t = types.first { it.id == typeId }
        val nm = name.text.toString().trim().ifEmpty { t.name }
        store.lastType = typeId
        if (m == null) {
            marks.add(Mark(System.currentTimeMillis(), nm, typeId, lat, lon, note.text.toString().trim(), radioName, cbRadio.isChecked))
        } else {
            m.name = nm
            m.typeId = typeId
            m.note = note.text.toString().trim()
            m.radio = radioName
            m.isRadio = cbRadio.isChecked
        }
        store.saveMarks(marks)
        pushMarks()
    }, "Cancel")
}

internal fun MainActivity.showMarkerList() {
    val c = vbox()
    lateinit var d: AlertDialog
    c.addView(label("${marks.size} markers. Tap one to center the map on it; tap it on the map to edit."))
    c.addView(button("Add marker at the center of the map") {
        d.dismiss()
        showMarkerEditor(null, map.cLat, map.cLon)
    })
    for (m in marks.sortedBy { it.name.lowercase() }) {
        val t = types.firstOrNull { it.id == m.typeId }
        val dist = fd(Geo.dist(map.cLat, map.cLon, m.lat, m.lon))
        val b = button("${if (t != null) typeLabel(t) else "?"}  ${m.name}${if (m.isRadio) "  [radio]" else ""}  \u2022  $dist away") {
            d.dismiss()
            map.centerOn(m.lat, m.lon, max(map.zoom, 12.0))
        }
        b.setTextColor(t?.color ?: Color.GRAY)
        c.addView(b)
    }
    c.addView(button("Marker types, colors and symbols") { d.dismiss(); showTypes() })
    d = dialog("Markers", c, "Close")
}

private val palette = intArrayOf(
    Color.rgb(211, 47, 47), Color.rgb(244, 81, 30), Color.rgb(255, 152, 0), Color.rgb(253, 216, 53), Color.rgb(156, 204, 101), Color.rgb(46, 160, 67),
    Color.rgb(0, 150, 136), Color.rgb(0, 188, 212), Color.rgb(33, 150, 243), Color.rgb(63, 81, 181), Color.rgb(156, 39, 176), Color.rgb(233, 30, 99),
    Color.rgb(121, 85, 72), Color.rgb(158, 158, 158), Color.rgb(255, 255, 255), Color.rgb(0, 0, 0), Color.rgb(255, 112, 67), Color.rgb(124, 77, 255)
)

internal fun MainActivity.showTypes() {
    val c = vbox()
    lateinit var d: AlertDialog
    c.addView(label("Each marker has a type. The type sets its color and symbol."))
    for (t in types) {
        val b = button(typeLabel(t)) { d.dismiss(); showTypeEditor(t) }
        b.setTextColor(t.color)
        c.addView(b)
    }
    c.addView(button("+ Add a type") { d.dismiss(); showTypeEditor(null) })
    d = dialog("Marker types", c, "Close")
}

internal fun MainActivity.showTypeEditor(t: MType?) {
    val c = vbox()
    var color = t?.color ?: palette[2]
    var symbol = t?.symbol ?: "dot"
    val name = input("Name (e.g. Camp, Repeater site, Hazard)", t?.name ?: "", 0)
    val hex = input("#RRGGBB", "#%06X".format(color and 0xFFFFFF), 0)
    val swatches = ArrayList<Pair<View, Int>>()
    val symBtns = ArrayList<Pair<Button, String>>()
    fun mark() {
        for ((v, col) in swatches) {
            val g = GradientDrawable()
            g.shape = GradientDrawable.OVAL
            g.setColor(col)
            g.setStroke(if (col == color) px(4) else px(1), if (col == color) Color.WHITE else Color.GRAY)
            v.background = g
        }
        for ((b, sy) in symBtns) {
            val g = GradientDrawable()
            g.cornerRadius = px(8).toFloat()
            g.setColor(if (sy == symbol) color else Color.argb(60, 255, 255, 255))
            g.setStroke(if (sy == symbol) px(3) else px(1), if (sy == symbol) Color.WHITE else Color.GRAY)
            b.background = g
        }
        hex.setText("#%06X".format(color and 0xFFFFFF))
    }
    c.addView(name)
    c.addView(label("Pick a symbol"))
    var srow: LinearLayout? = null
    for ((i, sp) in SYMBOLS.withIndex()) {
        if (i % 5 == 0) {
            srow = LinearLayout(this)
            srow.orientation = LinearLayout.HORIZONTAL
            c.addView(srow)
        }
        val b = Button(this)
        b.text = sp.second.ifEmpty { "\u25cf" }
        b.textSize = 20f
        b.setOnClickListener { symbol = sp.first; mark() }
        srow!!.addView(b, LinearLayout.LayoutParams(px(56), px(56)).also { it.setMargins(px(3), px(3), px(3), px(3)) })
        symBtns.add(Pair(b, sp.first))
    }
    c.addView(label("Pick a color"))
    var rowL: LinearLayout? = null
    for ((i, col) in palette.withIndex()) {
        if (i % 6 == 0) {
            rowL = LinearLayout(this)
            rowL.orientation = LinearLayout.HORIZONTAL
            c.addView(rowL)
        }
        val v = View(this)
        v.setOnClickListener { color = col; mark() }
        rowL!!.addView(v, LinearLayout.LayoutParams(px(44), px(44)).also { it.setMargins(px(4), px(4), px(4), px(4)) })
        swatches.add(Pair(v, col))
    }
    mark()
    c.addView(label("Or type a custom color"))
    c.addView(hex)
    lateinit var d: AlertDialog
    if (t != null && types.size > 1) {
        c.addView(button("Delete this type") {
            d.dismiss()
            confirm("Delete type '${t.name}'? Its markers switch to another type.", "Delete") {
                types.remove(t)
                for (m in marks) if (m.typeId == t.id) m.typeId = types[0].id
                store.saveTypes(types)
                store.saveMarks(marks)
                pushMarks()
            }
        })
    }
    d = dialog(if (t == null) "New type" else "Edit type", c, "Save", {
        val typed = try { Color.parseColor(hex.text.toString().trim()) } catch (e: Throwable) { null }
        val col = typed ?: color
        val nm = name.text.toString().trim().ifEmpty { "Type" }
        if (t == null) {
            types.add(MType((types.maxOfOrNull { it.id } ?: 0) + 1, nm, col, symbol))
        } else {
            t.name = nm
            t.color = col
            t.symbol = symbol
        }
        store.saveTypes(types)
        pushMarks()
    }, "Cancel")
}

// ---------- Custom radios ----------
internal fun MainActivity.showRadios() {
    val c = vbox()
    lateinit var d: AlertDialog
    val imp = store.units == 1
    c.addView(label("Built in: handheld, pack whip, two manpacks, mobile, base, repeater. Add your own below. Yours show up when you tap the A: and B: buttons, and in each radio marker's settings."))
    val list = store.customs()
    for (r in list) {
        c.addView(button("Delete: ${r.name}  (${r.power} W, ${fh(r.height)}, ${r.gain} dBi)") {
            list.remove(r)
            store.saveCustoms(list)
            d.dismiss()
            showRadios()
        })
    }
    c.addView(label("ADD A RADIO", 15f))
    val n = input("e.g. My manpack", "", 0)
    val p = input("watts", "20", 1)
    val h = input(if (imp) "feet" else "meters", if (imp) "6" else "1.9", 1)
    val g = input("dBi", "2", 1)
    c.addView(label("Name: anything you like"))
    c.addView(n)
    c.addView(label("Power: what the radio puts out, in watts. A handheld is 5, a manpack 10 to 50."))
    c.addView(p)
    c.addView(label("Antenna height: how high the antenna sits above the ground, in ${if (imp) "feet" else "meters"}. A handheld held up is about ${if (imp) "6 ft" else "1.8 m"}; a pack whip about ${if (imp) "6 ft" else "1.9 m"}; a roof antenna about ${if (imp) "7 ft" else "2 m"}; a mast is whatever it is."))
    c.addView(h)
    c.addView(label("Antenna gain: how much the antenna focuses the signal, in dBi. Use 0 for a plain whip or the rubber duck that came with the radio, about 2 to 3 for a good vehicle or pack antenna."))
    c.addView(g)
    c.addView(button("Add radio") {
        val name = n.text.toString().trim()
        if (name.isEmpty() || builtin.any { it.name == name } || list.any { it.name == name }) {
            Toast.makeText(this, "Give it a new, unique name", Toast.LENGTH_SHORT).show()
        } else {
            val hv = num(h, if (imp) 6.0 else 1.9)
            list.add(Custom(name, num(p, 5.0), if (imp) hv / 3.28084 else hv, num(g, 0.0)))
            store.saveCustoms(list)
            d.dismiss()
            showRadios()
        }
    })
    d = dialog("My radios", c, "Close", { refresh() })
}

// ---------- Offline maps ----------
private fun range(dem: Dem, z: Int, b: DoubleArray): IntArray {
    val t0 = dem.tileOf(b[1], b[2], z)
    val t1 = dem.tileOf(b[0], b[3], z)
    return intArrayOf(t0.first, t1.first, t0.second, t1.second)
}

private fun count(dem: Dem, zs: IntRange, b: DoubleArray): Long {
    var n = 0L
    for (z in zs) {
        val r = range(dem, z, b)
        n += (r[1] - r[0] + 1).toLong() * (r[3] - r[2] + 1)
    }
    return n
}

private fun listTiles(dem: Dem, zs: IntRange, b: DoubleArray): List<Triple<Int, Int, Int>> {
    val out = ArrayList<Triple<Int, Int, Int>>()
    for (z in zs) {
        val r = range(dem, z, b)
        for (x in r[0]..r[1]) for (y in r[2]..r[3]) out.add(Triple(z, x, y))
    }
    return out
}

internal fun MainActivity.showOffline() {
    val c = vbox()
    var areaMode = 0
    var maxZ = 14
    val bArea = button("") {}
    val bZ = button("") {}
    val cbSat = CheckBox(this)
    cbSat.text = "Satellite imagery (US)"
    cbSat.isChecked = true
    val cbTopo = CheckBox(this)
    cbTopo.text = "Topo map (US)"
    val info = label("")
    val stored = label("")

    fun bnds(): DoubleArray {
        val a = map.a
        if (areaMode == 1 && a != null) {
            val r = max(store.radiusKm, 25.0) * 1000.0 + 2000.0
            val dLat = r / 111320.0
            val dLon = r / (111320.0 * cos(Math.toRadians(a[0])))
            return doubleArrayOf(a[0] - dLat, a[0] + dLat, a[1] - dLon, a[1] + dLon)
        }
        return map.bounds()
    }

    fun totals(): LongArray {
        val b = bnds()
        val terrain = count(dem, 8..12, b)
        val sat = if (cbSat.isChecked) count(dem, 9..maxZ, b) else 0L
        val topo = if (cbTopo.isChecked) count(dem, 9..maxZ, b) else 0L
        return longArrayOf(terrain, sat, topo)
    }

    lateinit var bGo: Button
    fun upd() {
        bArea.text = "Area: " + if (areaMode == 0) "what's on screen now" else "circle around A (${if (store.radiusKm > 0) radiusLabel() else "25 km"} + 2 km)"
        bZ.text = "Imagery detail: up to zoom $maxZ  " + when (maxZ) { 12 -> "(coarse)"; 13 -> "(medium)"; 14 -> "(good)"; else -> "(fine, big)" }
        val t = totals()
        val total = t[0] + t[1] + t[2]
        val mb = t[0] * 0.10 + (t[1] + t[2]) * 0.03
        info.text = "This will download about $total tiles, roughly %.0f MB.".format(mb) +
            if (total > 12000) "\nToo big. Zoom the map in, pick a smaller radius, or lower the detail." else ""
        bGo.isEnabled = total in 1..12000
        stored.text = "Saved on this phone now: %.0f MB (everything you've browsed or downloaded).".format((dirSize(dem.dir) + dirSize(tiles.root)) / 1048576.0)
    }
    bArea.setOnClickListener { areaMode = 1 - areaMode; upd() }
    bZ.setOnClickListener { maxZ = if (maxZ >= 15) 12 else maxZ + 1; upd() }
    cbSat.setOnCheckedChangeListener { _, _ -> upd() }
    cbTopo.setOnCheckedChangeListener { _, _ -> upd() }
    lateinit var d: AlertDialog
    bGo = button("Download") {
        val b = bnds()
        val terrain = listTiles(dem, 8..12, b)
        val sat = if (cbSat.isChecked) listTiles(dem, 9..maxZ, b) else emptyList()
        val topo = if (cbTopo.isChecked) listTiles(dem, 9..maxZ, b) else emptyList()
        d.dismiss()
        val msg = label("Starting...")
        val pc = vbox()
        pc.addView(msg)
        cancelDownload = false
        val pd = AlertDialog.Builder(this).setTitle("Downloading offline maps").setView(pc).setCancelable(false)
            .setNegativeButton("Cancel") { _, _ -> cancelDownload = true }.show()
        Thread {
            var failed = 0
            val cancel = { cancelDownload }
            failed += dem.prefetch(terrain, cancel) { dn, tt -> runOnUiThread { msg.text = "Terrain data $dn / $tt" } }
            if (sat.isNotEmpty() && !cancelDownload) failed += tiles.prefetch(Base.SATELLITE, sat, cancel) { dn, tt -> runOnUiThread { msg.text = "Satellite $dn / $tt" } }
            if (topo.isNotEmpty() && !cancelDownload) failed += tiles.prefetch(Base.TOPO, topo, cancel) { dn, tt -> runOnUiThread { msg.text = "Topo $dn / $tt" } }
            runOnUiThread {
                pd.dismiss()
                status.text = (if (cancelDownload) "Download cancelled. " else "Offline download finished. ") +
                    (if (failed > 0) "$failed tiles couldn't be fetched (outside US coverage or no signal). " else "") + "Map, profile and coverage now work in this area without signal."
            }
        }.start()
    }
    val bClear = button("Delete all saved map data") {
        confirm("Delete all saved map and terrain data? You'd need signal to see the map again.", "Delete") {
            dem.dir.listFiles()?.forEach { it.deleteRecursively() }
            tiles.root.listFiles()?.forEach { it.deleteRecursively() }
            Toast.makeText(this, "Deleted", Toast.LENGTH_SHORT).show()
            upd()
        }
    }
    c.addView(label("Save an area so the map, path analysis and coverage all work with no signal. Terrain data is always included."))
    c.addView(bArea)
    c.addView(cbSat)
    c.addView(cbTopo)
    c.addView(bZ)
    c.addView(info)
    c.addView(bGo)
    c.addView(stored)
    c.addView(bClear)
    d = dialog("Offline maps", c, "Close")
    upd()
}
