package com.example.coverageplanner

import android.Manifest
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.drawable.GradientDrawable
import android.hardware.GeomagneticField
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

class MainActivity : Activity() {
    internal lateinit var store: Store
    internal lateinit var dem: Dem
    internal lateinit var tiles: Tiles
    internal lateinit var map: MapView
    internal lateinit var profile: ProfileView
    internal lateinit var compass: CompassView
    internal lateinit var status: TextView
    private lateinit var btnTarget: Button
    private lateinit var btnEqA: Button
    private lateinit var btnEqB: Button
    private lateinit var btnFreq: Button
    private lateinit var btnRadius: Button
    private lateinit var btnCovMode: Button
    private lateinit var btnBase: Button

    internal val builtin = listOf(
        Equip("Handheld 5 W", 5.0, 1.8, 0.0),
        Equip("5 W + pack whip", 5.0, 1.5, 2.0),
        Equip("Manpack 20 W, pack whip", 20.0, 1.9, 2.0),
        Equip("Manpack 50 W, tall whip", 50.0, 2.4, 3.0),
        Equip("Mobile 50 W, roof", 50.0, 2.0, 3.0),
        Equip("Base 25 W, 10 m mast", 25.0, 10.0, 6.0),
        Equip("Repeater 50 W, 30 m", 50.0, 30.0, 6.0)
    )
    internal val freqs = listOf(462.6 to "GMRS 462.6", 467.6 to "GMRS 467.6", 146.5 to "2 m 146.5", 151.9 to "MURS 151.9")
    internal val radii = listOf(5, 10, 15, 25)
    private val covModes = listOf("from A", "from B", "two-way from A", "two-way from B")

    internal var target = 'A'
    internal var busy = false
    internal var lastLoc: Location? = null
    private var pendingLocate: ((Location) -> Unit)? = null
    internal var marks = mutableListOf<Mark>()
    internal var types = mutableListOf<MType>()
    internal var cancelDownload = false
    internal var route = mutableListOf<DoubleArray>()
    internal var reps = mutableListOf<Rep>()
    internal lateinit var routeView: RouteView
    internal lateinit var profileHost: FrameLayout
    internal var ovHA: Double? = null
    internal var ovHB: Double? = null

    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    internal fun equips(): List<Equip> = builtin + store.customs().map { Equip(it.name, it.power, it.height, it.gain) }
    internal fun eq(name: String): Equip = equips().firstOrNull { it.name == name } ?: builtin[0]

    private fun btn(onClick: () -> Unit): Button {
        val b = Button(this)
        b.isAllCaps = false
        b.textSize = 12f
        b.minHeight = 0
        b.minimumHeight = dp(40)
        b.setOnClickListener { onClick() }
        return b
    }

    private fun row(vararg v: Button): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        for (x in v) r.addView(x, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        return r
    }

    private fun fab(text: String, onClick: () -> Unit): Button {
        val b = Button(this)
        b.text = text
        b.isAllCaps = false
        b.textSize = 15f
        b.setTextColor(Color.WHITE)
        b.setPadding(0, 0, 0, 0)
        val g = GradientDrawable()
        g.shape = GradientDrawable.OVAL
        g.setColor(Color.argb(200, 25, 25, 35))
        g.setStroke(2, Color.GRAY)
        b.background = g
        b.setOnClickListener { onClick() }
        return b
    }

    internal fun link(): Link {
        val a = eq(store.eqA)
        val b = eq(store.eqB)
        return Link(
            freqs[store.fIdx].first,
            ovHA?.let { Equip(a.name, a.powerW, it, a.gainDbi) } ?: a,
            ovHB?.let { Equip(b.name, b.powerW, it, b.gainDbi) } ?: b,
            extraLossDb = store.clutter, sensDbm = store.sens, fadeDb = store.fade
        )
    }

    // ---------- units ----------
    internal fun fd(m: Double) = if (store.units == 0) "%.1f km".format(m / 1000) else "%.1f mi".format(m / 1609.344)
    internal fun fh(m: Double) = if (store.units == 0) "%.0f m".format(m) else "%.0f ft".format(m * 3.28084)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Net.start(this)
        store = Store(this)
        dem = Dem(this)
        tiles = Tiles(this)
        marks = store.marks()
        types = store.types()
        map = MapView(this, dem, tiles)
        if (store.hasView) {
            map.cLat = store.mapLat
            map.cLon = store.mapLon
            map.zoom = store.mapZoom
        } else {
            map.cLat = 39.5
            map.cLon = -98.35
            map.zoom = 5.0
        }
        route = store.route()
        reps = store.reps()
        map.route = route
        map.reps = reps
        map.onPickRep = { showRepDialog(it) }
        map.base = Base.values()[store.base.coerceIn(0, 2)]
        pushMarks()
        profile = ProfileView(this)
        routeView = RouteView(this)
        compass = CompassView(this)
        compass.visibility = if (store.compassOn) View.VISIBLE else View.GONE
        status = TextView(this)
        status.textSize = 12f
        status.setPadding(dp(8), dp(4), dp(8), dp(4))
        status.text = "Tap the map to place A, then B. Pinch or use + / - to zoom, drag to pan. Tap Help for a quick guide."

        map.onTap = { lat, lon ->
            when (target) {
                'A' -> {
                    map.a = doubleArrayOf(lat, lon)
                    if (map.b == null) target = 'B'
                }
                'B' -> map.b = doubleArrayOf(lat, lon)
                'R' -> {
                    route.add(doubleArrayOf(lat, lon))
                    store.saveRoute(route)
                    routeChanged()
                }
                else -> showMarkerEditor(null, lat, lon)
            }
            pointsChanged()
        }
        map.onPick = { kind, m ->
            if (kind != null) showPointDialog(kind) else if (m != null) showMarkerEditor(m, m.lat, m.lon)
        }

        btnTarget = btn { target = when (target) { 'A' -> 'B'; 'B' -> 'M'; 'M' -> 'R'; else -> 'A' }; refresh() }
        val btnGps = btn { locate { loc -> setPoint('A', loc.latitude, loc.longitude, true); status.text = "A set to your location." } }
        btnGps.text = "GPS \u2192 A"
        val btnPaste = btn { pasteB() }
        btnPaste.text = "Paste coords \u2192 B"
        val btnCopyA = btn { copyPoint('A') }
        btnCopyA.text = "Copy A"
        val btnCopyB = btn { copyPoint('B') }
        btnCopyB.text = "Copy B"
        btnEqA = btn { cycleEq(true) }
        btnEqB = btn { cycleEq(false) }
        btnFreq = btn { store.fIdx = (store.fIdx + 1) % freqs.size; refresh() }
        btnRadius = btn { store.rIdx = (store.rIdx + 1) % radii.size; refresh() }
        btnCovMode = btn { store.covMode = (store.covMode + 1) % covModes.size; refresh() }
        val btnAnalyze = btn { analyze() }
        btnAnalyze.text = "Analyze path A\u2194B"
        val btnCov = btn { coverage() }
        btnCov.text = "Run coverage"
        val btnTools = btn { showTools() }
        btnTools.text = "Tools"
        val btnReps = btn { showRepeaters() }
        btnReps.text = "Repeaters"
        val btnMarks = btn { showMarkerList() }
        btnMarks.text = "Markers"
        val btnOffline = btn { showOffline() }
        btnOffline.text = "Offline maps"
        val btnSettings = btn { showSettings() }
        btnSettings.text = "Settings"
        val btnHelp = btn { showHelp() }
        btnHelp.text = "Help"
        val btnReset = btn { showReset() }
        btnReset.text = "Reset / clear"

        val controls = LinearLayout(this)
        controls.orientation = LinearLayout.VERTICAL
        controls.addView(row(btnTarget, btnGps))
        controls.addView(row(btnPaste, btnCopyA, btnCopyB))
        controls.addView(row(btnEqA, btnEqB))
        controls.addView(row(btnFreq, btnRadius))
        controls.addView(row(btnCovMode))
        controls.addView(row(btnAnalyze, btnCov))
        controls.addView(row(btnTools, btnMarks, btnReps))
        controls.addView(row(btnOffline, btnSettings))
        controls.addView(row(btnHelp, btnReset))
        controls.addView(status)
        val sv = ScrollView(this)
        sv.addView(controls)

        // map with floating buttons
        val frame = FrameLayout(this)
        frame.addView(map, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        val side = LinearLayout(this)
        side.orientation = LinearLayout.VERTICAL
        val s = dp(44)
        fun lp() = LinearLayout.LayoutParams(s, s).also { it.topMargin = dp(6) }
        side.addView(fab("+") { map.zoomBy(1.0) }, lp())
        side.addView(fab("\u2212") { map.zoomBy(-1.0) }, lp())
        side.addView(fab("\u25ce") { locate { loc -> map.centerOn(loc.latitude, loc.longitude, max(map.zoom, 13.0)) } }, lp())
        side.addView(fab("N") {
            store.compassOn = !store.compassOn
            compass.visibility = if (store.compassOn) View.VISIBLE else View.GONE
            if (store.compassOn) startCompass() else stopCompass()
        }, lp())
        frame.addView(side, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.END or Gravity.CENTER_VERTICAL).also { it.rightMargin = dp(8) })
        btnBase = Button(this)
        btnBase.isAllCaps = false
        btnBase.textSize = 12f
        btnBase.setTextColor(Color.WHITE)
        btnBase.minHeight = 0
        btnBase.minimumHeight = dp(36)
        val bg = GradientDrawable()
        bg.cornerRadius = dp(18).toFloat()
        bg.setColor(Color.argb(200, 25, 25, 35))
        bg.setStroke(2, Color.GRAY)
        btnBase.background = bg
        btnBase.setOnClickListener {
            val next = Base.values()[(map.base.ordinal + 1) % 3]
            map.base = next
            store.base = next.ordinal
            refresh()
        }
        frame.addView(btnBase, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.START or Gravity.TOP).also { it.leftMargin = dp(8); it.topMargin = dp(8) })

        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(0, dp(28), 0, 0)
        root.addView(compass, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(58)))
        root.addView(frame, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 3f))
        profileHost = FrameLayout(this)
        profileHost.addView(profile, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        profileHost.addView(routeView, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        routeView.visibility = View.GONE
        root.addView(profileHost, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(130)))
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))
        setContentView(root)
        refresh()
    }

    private fun cycleEq(a: Boolean) {
        val names = equips().map { it.name }
        val cur = if (a) store.eqA else store.eqB
        val next = names[(names.indexOf(cur) + 1) % names.size]
        if (a) store.eqA = next else store.eqB = next
        refresh()
    }

    internal fun refresh() {
        btnTarget.text = "Tap sets: " + when (target) { 'A' -> "A"; 'B' -> "B"; 'M' -> "marker"; else -> "route" }
        btnEqA.text = "A: " + eq(store.eqA).name
        btnEqB.text = "B: " + eq(store.eqB).name
        btnFreq.text = "Freq: " + freqs[store.fIdx].second
        btnRadius.text = "Radius: " + (if (store.units == 0) "${radii[store.rIdx]} km" else "%.0f mi".format(radii[store.rIdx] / 1.609344))
        btnCovMode.text = "Coverage mode: " + covModes[store.covMode]
        btnBase.text = "Map: " + map.base.label
        updateBearings()
    }

    internal fun say(s: String) = runOnUiThread { status.text = s }

    internal fun showProfileView() {
        profile.visibility = View.VISIBLE
        routeView.visibility = View.GONE
    }

    internal fun showRouteView() {
        profile.visibility = View.GONE
        routeView.visibility = View.VISIBLE
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        handleResult(requestCode, resultCode, data)
    }

    internal fun pushMarks() {
        map.marks = marks
        map.types = types.associateBy { it.id }
        map.invalidate()
    }

    internal fun pointsChanged() {
        profile.res = null
        map.invalidate()
        refresh()
    }

    internal fun setPoint(which: Char, lat: Double, lon: Double, center: Boolean) {
        if (which == 'A') {
            map.a = doubleArrayOf(lat, lon)
            if (map.b == null) target = 'B'
        } else {
            map.b = doubleArrayOf(lat, lon)
        }
        if (center) map.centerOn(lat, lon, max(map.zoom, 11.0))
        pointsChanged()
    }

    // ---------- clipboard ----------
    private fun pasteB() {
        val cm = getSystemService(ClipboardManager::class.java)
        val txt = cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString() ?: ""
        val p = Coords.parse(txt, map.cLat, map.cLon)
        if (p == null) {
            showPasteDialog(txt)
        } else {
            setPoint('B', p.lat, p.lon, true)
            status.text = "B set to " + Coords.format(p.lat, p.lon, store.coordFmt) + (if (p.note.isNotEmpty()) "\n" + p.note else "")
        }
    }

    internal fun copyPoint(which: Char, share: Boolean = true) {
        val p = if (which == 'A') map.a else map.b
        if (p == null) {
            Toast.makeText(this, "Point $which isn't set", Toast.LENGTH_SHORT).show()
            return
        }
        val txt = if (share) Coords.shareText(p[0], p[1], store.coordFmt) else Coords.format(p[0], p[1], store.coordFmt)
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("coordinates", txt))
        Toast.makeText(this, "Copied $which: " + Coords.format(p[0], p[1], store.coordFmt), Toast.LENGTH_SHORT).show()
    }

    // ---------- location ----------
    internal fun locate(cb: (Location) -> Unit) {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            pendingLocate = cb
            requestPermissions(arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION), 3)
            return
        }
        val lm = getSystemService(LocationManager::class.java)
        status.text = "Getting location..."
        try {
            lm.getCurrentLocation(LocationManager.FUSED_PROVIDER, null, mainExecutor) { loc ->
                if (loc != null) {
                    lastLoc = loc
                    cb(loc)
                } else {
                    val last = lastLoc
                    if (last != null) cb(last) else status.text = "No location fix. Is Location turned on?"
                }
            }
        } catch (t: Throwable) {
            status.text = "Location unavailable: " + t.message
        }
    }

    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) {
            pendingLocate?.let {
                pendingLocate = null
                locate(it)
            }
            startLocUpdates()
        }
    }

    private val locListener = object : LocationListener {
        override fun onLocationChanged(loc: Location) {
            lastLoc = loc
            updateBearings()
        }
    }

    private fun startLocUpdates() {
        if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        try {
            getSystemService(LocationManager::class.java).requestLocationUpdates(LocationManager.FUSED_PROVIDER, 5000L, 5f, locListener)
        } catch (t: Throwable) {
        }
    }

    // ---------- compass ----------
    private var smooth = Double.NaN
    private val rot = FloatArray(9)
    private val rem = FloatArray(9)
    private val ori = FloatArray(3)

    private val sensorListener = object : SensorEventListener {
        override fun onSensorChanged(e: SensorEvent) {
            SensorManager.getRotationMatrixFromVector(rot, e.values)
            // phone held upright (camera pointing at the horizon): use the back of the phone as the pointer
            if (abs(rot[7]) > 0.7f) {
                SensorManager.remapCoordinateSystem(rot, SensorManager.AXIS_X, SensorManager.AXIS_Z, rem)
            } else {
                System.arraycopy(rot, 0, rem, 0, 9)
            }
            SensorManager.getOrientation(rem, ori)
            val az = (Math.toDegrees(ori[0].toDouble()) + 360) % 360
            smooth = if (smooth.isNaN()) az else (smooth + 0.15 * (((az - smooth + 540) % 360) - 180) + 360) % 360
            compass.trueNorth = store.trueNorth
            compass.weak = e.accuracy < SensorManager.SENSOR_STATUS_ACCURACY_MEDIUM
            compass.heading = (smooth + if (store.trueNorth) declination() else 0.0).toFloat()
            compass.invalidate()
        }

        override fun onAccuracyChanged(s: Sensor?, a: Int) {}
    }

    private fun declination(): Double {
        val l = lastLoc
        val lat = l?.latitude ?: map.cLat
        val lon = l?.longitude ?: map.cLon
        return GeomagneticField(lat.toFloat(), lon.toFloat(), (l?.altitude ?: 0.0).toFloat(), System.currentTimeMillis()).declination.toDouble()
    }

    internal fun updateBearings() {
        if (!::compass.isInitialized) return
        val l = lastLoc
        val adj = if (store.trueNorth) 0.0 else declination()
        fun b(p: DoubleArray?): Float? = if (l == null || p == null) null else (((Geo.bearing(l.latitude, l.longitude, p[0], p[1]) - adj) + 360) % 360).toFloat()
        compass.bearA = b(map.a)
        compass.bearB = b(map.b)
        compass.invalidate()
    }

    private fun startCompass() {
        if (!store.compassOn) return
        val sm = getSystemService(SensorManager::class.java)
        val s = sm.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)
        if (s == null) {
            compass.hasSensor = false
            compass.invalidate()
            return
        }
        sm.registerListener(sensorListener, s, SensorManager.SENSOR_DELAY_UI)
        startLocUpdates()
    }

    private fun stopCompass() {
        getSystemService(SensorManager::class.java).unregisterListener(sensorListener)
        try {
            getSystemService(LocationManager::class.java).removeUpdates(locListener)
        } catch (t: Throwable) {
        }
    }

    override fun onResume() {
        super.onResume()
        startCompass()
    }

    override fun onPause() {
        super.onPause()
        stopCompass()
        store.mapLat = map.cLat
        store.mapLon = map.cLon
        store.mapZoom = map.zoom
    }

    // ---------- reset ----------
    internal fun clearCoverage() {
        map.setOverlay(null, 0.0, 0.0)
    }

    internal fun clearPoints() {
        map.a = null
        map.b = null
        target = 'A'
        pointsChanged()
    }

    // ---------- path analysis ----------
    private fun analyze() {
        val a = map.a
        val b = map.b
        if (a == null || b == null) {
            status.text = "Tap the map to set both A and B first."
            return
        }
        if (busy) return
        busy = true
        val link = link()
        Thread {
            try {
                val dTot = Geo.dist(a[0], a[1], b[0], b[1])
                val z = if (dTot < 15000) 12 else 11
                val brg = Geo.bearing(a[0], a[1], b[0], b[1])
                val set = HashSet<Triple<Int, Int, Int>>()
                val steps = (dTot / 300).toInt().coerceAtLeast(2)
                for (i in 0..steps) {
                    val p = if (i == steps) b else Geo.dest(a[0], a[1], brg, dTot * i / steps)
                    val t = dem.tileOf(p[0], p[1], z)
                    set.add(Triple(z, t.first, t.second))
                }
                val failed = dem.prefetch(set) { d, t -> say("Terrain tiles $d/$t") }
                val elev = { la: Double, lo: Double ->
                    val e = dem.elev(la, lo, z)
                    if (e.isNaN()) 0.0 else e
                }
                val res = Prop.analyze(link, a[0], a[1], b[0], b[1], elev)
                val txt = summary(res, link) + if (failed > 0) "\nWarning: $failed terrain tiles are missing (counted as sea level). Connect once, or download this area in Offline maps." else ""
                runOnUiThread {
                    profile.res = res
                    showProfileView()
                    status.text = txt
                }
            } catch (t: Throwable) {
                say("Analysis failed: " + t.message)
            } finally {
                busy = false
            }
        }.start()
    }

    internal fun summary(r: PathResult, l: Link): String {
        val sb = StringBuilder()
        sb.append(r.verdict).append("  \u2022  ${fd(r.distM)}  \u2022  ${freqs[store.fIdx].second}\n")
        sb.append("A\u2192B: %.0f dBm at receiver, margin %.0f dB\n".format(r.rxAB, r.marginAB))
        sb.append("B\u2192A: %.0f dBm at receiver, margin %.0f dB\n".format(r.rxBA, r.marginBA))
        if (r.worstObstructionM > 0) {
            sb.append("Terrain blocks the line of sight: ${fh(r.worstObstructionM)} above it, ${fd(r.worstAtM)} from A.\n")
        } else if (r.minFresnelClear < 0.6) {
            sb.append("Line of sight is clear but tight (Fresnel zone partly blocked).\n")
        } else {
            sb.append("Line of sight is clear.\n")
        }
        sb.append("Path loss %.0f dB (distance %.0f, terrain %.0f). ".format(r.baseLoss + r.diffLoss, r.baseLoss, r.diffLoss))
        sb.append("Assumes %.0f dB for trees/body, receiver %.0f dBm, %.0f dB wanted for reliable.".format(l.extraLossDb, l.sensDbm, l.fadeDb))
        return sb.toString()
    }

    // ---------- coverage ----------
    internal fun coverage() {
        val mode = store.covMode
        val fromA = mode == 0 || mode == 2
        val origin = if (fromA) map.a else map.b
        if (origin == null) {
            status.text = "Tap the map to set ${if (fromA) "A" else "B"} first."
            return
        }
        if (busy) return
        busy = true
        val base = link()
        // the transmitting radio sits at the origin, the other one is the receiver
        val link = if (fromA) base else Link(base.freqMhz, base.b, base.a, base.extraLossDb, base.feederDb, base.sensDbm, base.fadeDb, base.k)
        val twoWay = mode >= 2
        val radius = radii[store.rIdx] * 1000.0
        Thread {
            try {
                val z = 11
                val latSpan = radius / 111320.0
                val lonSpan = radius / (111320.0 * cos(Math.toRadians(origin[0])))
                val t0 = dem.tileOf(origin[0] + latSpan, origin[1] - lonSpan, z)
                val t1 = dem.tileOf(origin[0] - latSpan, origin[1] + lonSpan, z)
                val set = HashSet<Triple<Int, Int, Int>>()
                for (x in t0.first..t1.first) for (y in t0.second..t1.second) set.add(Triple(z, x, y))
                val failed = dem.prefetch(set) { d, t -> say("Terrain tiles $d/$t") }
                val elev = { la: Double, lo: Double ->
                    val e = dem.elev(la, lo, z)
                    if (e.isNaN()) 0.0 else e
                }
                val rays = 180
                val step = max(60.0, radius / 300)
                val cov = Prop.coverage(link, origin[0], origin[1], radius, rays, step, elev, { r ->
                    if (r % 10 == 0) say("Computing coverage ${r * 100 / rays}%")
                }, twoWay)
                val txt = covSummary(cov, link, radius, rays, failed, twoWay, fromA)
                val bmp = overlay(cov, origin[0], radius, step, rays, link.fadeDb)
                val ox = worldX(origin[1], MapView.OZ.toDouble()) - bmp.width / 2.0
                val oy = worldY(origin[0], MapView.OZ.toDouble()) - bmp.height / 2.0
                runOnUiThread {
                    map.setOverlay(bmp, ox, oy)
                    status.text = txt
                }
            } catch (t: Throwable) {
                say("Coverage failed: " + t.message)
            } finally {
                busy = false
            }
        }.start()
    }

    private fun overlay(cov: List<Cov>, lat0: Double, radius: Double, step: Double, rays: Int, fade: Double): Bitmap {
        val mpp = 156543.03392 * cos(Math.toRadians(lat0)) / (1 shl MapView.OZ)
        val size = (2 * radius / mpp + 4).toInt()
        val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val cv = Canvas(bmp)
        val green = Paint().apply { color = Color.rgb(50, 210, 80) }
        val yellow = Paint().apply { color = Color.rgb(245, 215, 40) }
        val path = Path()
        val c0 = size / 2f
        val half = Math.PI / rays * 1.05
        for (c in cov) {
            if (c.margin < 0) continue
            val az = Math.toRadians(c.az)
            val r0 = ((c.r - step / 2) / mpp).toFloat()
            val r1 = ((c.r + step / 2) / mpp).toFloat()
            path.reset()
            path.moveTo(c0 + r0 * sin(az - half).toFloat(), c0 - r0 * cos(az - half).toFloat())
            path.lineTo(c0 + r1 * sin(az - half).toFloat(), c0 - r1 * cos(az - half).toFloat())
            path.lineTo(c0 + r1 * sin(az + half).toFloat(), c0 - r1 * cos(az + half).toFloat())
            path.lineTo(c0 + r0 * sin(az + half).toFloat(), c0 - r0 * cos(az + half).toFloat())
            path.close()
            cv.drawPath(path, if (c.margin >= fade) green else yellow)
        }
        return bmp
    }

    private fun covSummary(cov: List<Cov>, l: Link, radius: Double, rays: Int, failed: Int, twoWay: Boolean, fromA: Boolean): String {
        val solid = DoubleArray(rays) { radius }
        val usable = DoubleArray(rays) { radius }
        val doneS = BooleanArray(rays)
        val doneU = BooleanArray(rays)
        var wAll = 0.0
        var wSolid = 0.0
        var wUse = 0.0
        for (c in cov) {
            val i = Math.round(c.az * rays / 360.0).toInt() % rays
            if (!doneS[i] && c.margin < l.fadeDb) {
                solid[i] = c.r
                doneS[i] = true
            }
            if (!doneU[i] && c.margin < 0) {
                usable[i] = c.r
                doneU[i] = true
            }
            wAll += c.r
            if (c.margin >= l.fadeDb) wSolid += c.r
            if (c.margin >= 0) wUse += c.r
        }
        solid.sort()
        usable.sort()
        val sb = StringBuilder()
        sb.append("Coverage ${if (twoWay) "two-way " else ""}from ${if (fromA) "A" else "B"}: ${l.a.name} on ${freqs[store.fIdx].second}, other end ${l.b.name}.\n")
        sb.append("Reliable (green) out to about ${fd(solid[rays / 2])} in the median direction (best ${fd(solid[rays - 1])}, worst ${fd(solid[0])}).\n")
        sb.append("Usable (yellow) out to about ${fd(usable[rays / 2])} median (best ${fd(usable[rays - 1])}, worst ${fd(usable[0])}).\n")
        sb.append("%.0f%% of the circle is reliable, %.0f%% usable.\n".format(100 * wSolid / wAll, 100 * wUse / wAll))
        sb.append("Terrain only. Trees and buildings are a flat %.0f dB allowance; switch the map to Satellite to judge them yourself.".format(l.extraLossDb))
        if (failed > 0) sb.append("\nWarning: $failed terrain tiles are missing (counted as sea level).")
        return sb.toString()
    }
}
