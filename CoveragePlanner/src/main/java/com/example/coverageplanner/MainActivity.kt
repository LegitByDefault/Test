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
import kotlin.math.min
import kotlin.math.sin

class MainActivity : Activity() {
    internal lateinit var store: Store
    internal lateinit var dem: Dem
    internal lateinit var tiles: Tiles
    internal lateinit var map: MapView
    internal lateinit var profile: ProfileView
    internal lateinit var compass: CompassView
    internal lateinit var status: TextView
    private lateinit var btnRadius: Button
    private lateinit var btnCovMode: Button
    private lateinit var btnBase: Button

    internal val builtin = listOf(
        Equip("Handheld 5 W", 5.0, 1.8, -4.0),
        Equip("5 W + pack whip", 5.0, 1.5, 2.0),
        Equip("Manpack 20 W, pack whip", 20.0, 1.9, 2.0),
        Equip("Manpack 50 W, tall whip", 50.0, 2.4, 3.0),
        Equip("Mobile 50 W, roof", 50.0, 2.0, 3.0),
        Equip("Base 25 W, 10 m mast", 25.0, 10.0, 6.0),
        Equip("Repeater 50 W, 30 m", 50.0, 30.0, 6.0)
    )
    internal var freqs: List<Pair<Double, String>> = emptyList()
    private var channels: List<Channel> = emptyList()

    // Other bands first, then the channels of the active code plug.
    internal fun loadChannels() {
        channels = activeChannels()
        freqs = listOf(462.6 to "GMRS 462/467 MHz", 151.9 to "MURS 151/154 MHz", 146.5 to "2 m ham 144-148 MHz") +
            channels.map { it.rx to "${it.name} (%.4f MHz)".format(it.rx) }
    }

    internal var target = ' '
    private var waitBox: View? = null
    private var waitText: TextView? = null
    internal var picked = 'A'
    internal lateinit var pathBox: LinearLayout
    internal lateinit var covBox: LinearLayout
    private lateinit var btnChannel: Button
    private var mapRotate = false
    internal var pathSpots: List<Spot> = emptyList()
    internal var busy = false
        set(v) {
            field = v
            runOnUiThread {
                if (busy) waitText?.text = ""
                waitBox?.visibility = if (busy) View.VISIBLE else View.GONE
            }
        }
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
    internal val ovMark = HashMap<Long, Double>()
    internal val ovRep = HashMap<Long, Double>()
    internal var blockerInfo = ""
    internal val rfMembers = java.util.concurrent.ConcurrentHashMap<String, Member>()
    internal var rfListening = false
    internal var beaconAuto = false
    internal val ui = android.os.Handler(android.os.Looper.getMainLooper())

    internal fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    internal fun equips(): List<Equip> = builtin + store.customs().map { Equip(it.name, it.power, it.height, it.gain) }
    internal fun eq(name: String): Equip = equips().firstOrNull { it.name == name } ?: builtin[0]

    internal fun btn(onClick: () -> Unit): Button {
        val b = Key(this)
        b.isAllCaps = false
        b.textSize = 12f
        b.minHeight = 0
        b.minimumHeight = dp(52)
        // radio keys: dark face, glowing light blue lettering
        b.textSize = 13f
        b.maxLines = 2
        b.gravity = Gravity.CENTER
        b.setTypeface(null, android.graphics.Typeface.BOLD)
        b.setTextColor(Color.rgb(204, 236, 255))
        b.setShadowLayer(dp(6).toFloat(), 0f, 0f, Color.rgb(64, 180, 255))
        b.setPadding(dp(4), dp(2), dp(4), dp(2))
        // two faint rings around each key read as its light reflecting off the black
        fun plate(color: Int, radius: Int) = GradientDrawable().also {
            it.setColor(color)
            it.cornerRadius = dp(radius).toFloat()
        }
        val face = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(Color.rgb(52, 56, 62), Color.rgb(16, 17, 20)))
        face.cornerRadius = dp(8).toFloat()
        face.setStroke(dp(1), Color.rgb(96, 130, 156))
        b.background = android.graphics.drawable.LayerDrawable(arrayOf(plate(Color.argb(16, 64, 180, 255), 12), plate(Color.argb(30, 64, 180, 255), 10), face)).also {
            it.setLayerInset(1, dp(2), dp(2), dp(2), dp(2))
            it.setLayerInset(2, dp(4), dp(4), dp(4), dp(4))
        }
        b.stateListAnimator = null
        b.setOnClickListener {
            Diag.add(this, "Tap: " + b.text)
            onClick()
        }
        return b
    }

    private fun bigArrows(s: String) = android.text.SpannableString(s).also {
        for (i in s.indices) if (s[i] == '\u2192' || s[i] == '\u2194') {
            it.setSpan(android.text.style.RelativeSizeSpan(1.8f), i, i + 1, 0)
        }
    }

    internal fun row(vararg v: Button): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        for (x in v) r.addView(x, LinearLayout.LayoutParams(0, dp(58), 1f))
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

    internal fun link(c1: Char = 'A', c2: Char = 'B'): Link {
        val a = eq(radioName(c1))
        val b = eq(radioName(c2))
        return Link(
            freqs[store.fIdx].first,
            ovHA?.takeIf { c1 == 'A' }?.let { Equip(a.name, a.powerW, it, a.gainDbi) } ?: a,
            ovHB?.takeIf { c2 == 'B' }?.let { Equip(b.name, b.powerW, it, b.gainDbi) } ?: b,
            extraLossDb = store.clutter, sensDbm = store.sens, fadeDb = store.fade
        )
    }

    // ---------- units ----------
    internal fun fd(m: Double) = if (store.units == 0) "%.1f km".format(m / 1000) else "%.1f mi".format(m / 1609.344)
    internal fun fh(m: Double) = if (store.units == 0) "%.0f m".format(m) else "%.0f ft".format(m * 3.28084)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        installCrashLogger()
        Net.start(this)
        restoreSandbox()
        testLoc = false
        store = Store(this)
        loadChannels()
        val sp0 = getSharedPreferences("planner", MODE_PRIVATE)
        if (!sp0.getBoolean("freqMig", false)) {
            store.fIdx = when (store.fIdx) { 1 -> 0; 2 -> 2; 3 -> 1; else -> 0 }
            sp0.edit().putBoolean("freqMig", true).apply()
        }
        if (store.fIdx >= freqs.size) store.fIdx = 0
        dem = Dem(this)
        tiles = Tiles(this)
        if (savedInstanceState == null) clearTempMaps()
        // Older versions saved browsed and downloaded maps together, so clear them once.
        if (!sp0.getBoolean("mapSplit", false)) {
            dem.dir.listFiles()?.forEach { it.deleteRecursively() }
            tiles.root.listFiles()?.forEach { it.deleteRecursively() }
            sp0.edit().putBoolean("mapSplit", true).apply()
        }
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
        map.onPickBlocker = { showBlockerDialog() }
        map.onPickMember = { showMemberDialog(it) }
        TeamNet.listener = { runOnUiThread { pushMembers() } }
        map.base = Base.values()[store.base.coerceIn(0, 2)]
        pushMarks()
        profile = ProfileView(this)
        routeView = RouteView(this)
        compass = CompassView(this)
        compass.visibility = if (store.compassOn) View.VISIBLE else View.GONE
        status = TextView(this)
        status.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) = Diag.add(this@MainActivity, s.toString())
        })
        status.textSize = 12f
        status.setPadding(dp(8), dp(4), dp(8), dp(4))
        status.text = "Tap the map to place A, then B. Pinch or use + / - to zoom, drag to pan. Tap Help for a quick guide."

        map.onTap = label@{ lat, lon ->
            if (target == ' ') return@label
            when (target) {
                'A' -> {
                    map.a = doubleArrayOf(lat, lon)
                }
                'B' -> map.b = doubleArrayOf(lat, lon)
                in 'C'..'I' -> setExtra(target, lat, lon)
                'R' -> {
                    route.add(doubleArrayOf(lat, lon))
                    store.saveRoute(route)
                    routeChanged()
                }
                else -> showMarkerEditor(null, lat, lon)
            }
            if (target != 'M' && target != 'R') {
                picked = target
                target = nextUnplaced(target)
            }
            pointsChanged()
            renderPath()
        }
        map.onPick = { kind, m ->
            if (kind != null) {
                picked = kind[0]
                showRadioMarker(kind[0])
            } else if (m != null) showMarkerEditor(m, m.lat, m.lon)
        }

        btnRadius = btn { showRadius() }
        btnCovMode = btn { showCoverageMode() }
        val btnCov = btn { coverage() }
        btnCov.text = "RUN COVERAGE MAP"
        val btnTools = btn { showTools() }
        btnTools.text = "TOOLS"
        val btnReps = btn { showRepeaters() }
        btnReps.text = "REPEATERS"
        val btnMarks = btn { showMarkerList() }
        btnMarks.text = "MARKERS"
        val btnOffline = btn { showOffline() }
        btnOffline.text = "OFFLINE MAPS"
        val btnSettings = btn { showSettings() }
        btnSettings.text = "SETTINGS"
        val btnHelp = btn { showHelp() }
        btnHelp.text = "HELP"
        val btnReset = btn { showReset() }
        btnReset.text = "RESET / CLEAR"

        val controls = LinearLayout(this)
        controls.orientation = LinearLayout.VERTICAL
        fun heading(t: String) = controls.addView(TextView(this).also {
            it.text = t
            it.textSize = 13f
            it.setTypeface(null, android.graphics.Typeface.BOLD)
            it.setTextColor(Color.rgb(255, 152, 0))
            it.setPadding(dp(8), dp(12), dp(8), dp(2))
        })
        heading("LOCATIONS & USERS")
        pathBox = LinearLayout(this)
        pathBox.orientation = LinearLayout.VERTICAL
        controls.addView(pathBox)
        covBox = LinearLayout(this)
        covBox.orientation = LinearLayout.VERTICAL
        val at = controls.childCount
        heading("COVERAGE")
        controls.getChildAt(at).let { controls.removeView(it); covBox.addView(it) }
        controls.addView(covBox)
        val path = btn { choosePath() }
        path.text = "PATH ANALYSIS"
        covBox.addView(row(path))
        covBox.addView(row(btnCovMode, btnRadius))
        covBox.addView(row(btnCov))
        // the other keys live in a drop-down
        val more = LinearLayout(this)
        more.orientation = LinearLayout.VERTICAL
        more.visibility = View.GONE
        val toggle = btn {}
        toggle.text = "MORE \u25bc"
        toggle.setOnClickListener {
            val open = more.visibility == View.GONE
            more.visibility = if (open) View.VISIBLE else View.GONE
            toggle.text = if (open) "LESS \u25b2" else "MORE \u25bc"
        }
        controls.addView(row(toggle))
        val channel = btn { pickChannel() }
        btnChannel = channel
        more.addView(row(channel))
        more.addView(row(btnTools, btnMarks, btnReps))
        more.addView(row(btnOffline, btnSettings))
        more.addView(row(btnHelp, btnReset))
        controls.addView(more)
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
        side.addView(fab("N") {
            mapRotate = !mapRotate
            store.compassOn = mapRotate
            if (!mapRotate) map.heading = 0f
            Toast.makeText(this, if (mapRotate) "Map rotation unlocked" else "Map locked north up", Toast.LENGTH_SHORT).show()
            compass.visibility = if (store.compassOn) View.VISIBLE else View.GONE
            if (store.compassOn) startCompass() else stopCompass()
        }.also { it.background = CompassDial(resources.displayMetrics.density) }, lp())
        side.post { (side.parent as? FrameLayout)?.let { addTorch(it) } }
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
        // The graph panel stays short until there's something to show in it.
        root.viewTreeObserver.addOnPreDrawListener {
            val want = if (profile.res != null || routeView.visibility == View.VISIBLE) dp(130) else dp(44)
            val lp = profileHost.layoutParams
            if (lp.height != want) {
                lp.height = want
                profileHost.layoutParams = lp
            }
            true
        }
        root.addView(sv, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 2f))
        val screen = FrameLayout(this)
        screen.addView(root)
        screen.addView(buildWaitBox())
        root.setBackgroundColor(Color.BLACK)
        setContentView(screen)
        loadExtras()
        renderPath()
        watchChanges()
        if (savedInstanceState == null) showSplash()
        refresh()
        root.post { showLastCrash() }
    }

    internal fun cycleEq(a: Boolean) {
        val names = equips().map { it.name }
        val cur = if (a) store.eqA else store.eqB
        val next = names[(names.indexOf(cur) + 1) % names.size]
        if (a) store.eqA = next else store.eqB = next
        refresh()
    }

    internal fun refresh() {
        btnChannel.text = "CHANNEL: " + freqs[store.fIdx].second
        imperialUnits = store.units != 0
        renderPath()
        btnRadius.text = "RADIUS: " + radiusLabel().uppercase()
        btnCovMode.text = "COVERAGE: " + covLabel()
        btnBase.text = "Map: " + map.base.label
        updateBearings()
    }

    internal fun pickChannel() {
        val generic = freqs.size - channels.size
        // channels first, other bands at the bottom
        val order = (generic until freqs.size) + (0 until generic)
        val items = order.map { i ->
            if (i < generic) freqs[i].second
            else channels[i - generic].let { "%s     %.4f MHz".format(it.name, it.rx) }
        }.toTypedArray()
        val dlg = android.app.AlertDialog.Builder(this)
            .setTitle("Pick a channel")
            .setNeutralButton("Code plugs") { _, _ -> showProfiles() }
            .setSingleChoiceItems(items, order.indexOf(store.fIdx)) { d, n ->
                store.fIdx = order[n]
                refresh()
                d.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
        dlg.listView.divider = android.graphics.drawable.ColorDrawable(Color.GRAY)
        dlg.listView.dividerHeight = dp(1)
    }

    internal fun stillWorking() {
        waitBox?.visibility = View.VISIBLE
        Toast.makeText(this, "Still working on the last job. Try again when it's done.", Toast.LENGTH_LONG).show()
    }

    internal fun say(s: String) = runOnUiThread {
        status.text = s
        waitText?.text = s
    }

    // Dims the screen and blocks taps while a long job runs.
    private fun buildWaitBox(): View {
        val box = LinearLayout(this)
        box.orientation = LinearLayout.VERTICAL
        box.gravity = Gravity.CENTER
        box.setBackgroundColor(Color.argb(90, 0, 0, 0))
        box.isClickable = true
        box.visibility = View.GONE
        fun text(size: Float) = TextView(this).also {
            it.textSize = size
            it.setTextColor(Color.rgb(255, 152, 0))
            it.gravity = Gravity.CENTER
            it.setPadding(dp(24), dp(8), dp(24), dp(8))
        }
        val panel = LinearLayout(this)
        panel.orientation = LinearLayout.VERTICAL
        panel.gravity = Gravity.CENTER
        panel.setPadding(dp(16), dp(16), dp(16), dp(16))
        panel.background = android.graphics.drawable.GradientDrawable().also {
            it.setColor(Color.argb(200, 20, 20, 24))
            it.cornerRadius = dp(12).toFloat()
        }
        box.addView(panel, LinearLayout.LayoutParams(dp(280), ViewGroup.LayoutParams.WRAP_CONTENT))
        panel.addView(android.widget.ProgressBar(this))
        panel.addView(text(20f).also { it.text = "Please wait..." })
        val detail = text(14f)
        panel.addView(detail)
        val hide = Button(this)
        hide.text = "Hide"
        hide.isAllCaps = false
        hide.setOnClickListener { box.visibility = View.GONE }
        panel.addView(hide, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        waitText = detail
        waitBox = box
        return box
    }

    internal fun pushMembers() {
        map.members = TeamNet.members.values.toList() + rfMembers.values.toList() + Chat.others()
        map.invalidate()
    }

    internal fun resumeTeam() {
        if (store.teamOn && !TeamNet.running && checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
            try {
                startForegroundService(Intent(this, TeamService::class.java))
            } catch (t: Throwable) {
            }
        }
        pushMembers()
    }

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
        map.blocker = null
        map.invalidate()
        refresh()
    }

    internal fun setPoint(which: Char, lat: Double, lon: Double, center: Boolean) {
        picked = which
        if (which > 'B') setExtra(which, lat, lon)
        else if (which == 'A') {
            map.a = doubleArrayOf(lat, lon)
            if (map.b == null) target = 'B'
        } else {
            map.b = doubleArrayOf(lat, lon)
        }
        if (center) map.centerOn(lat, lon, max(map.zoom, 11.0))
        pointsChanged()
        renderPath()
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
        val p = pointOf(which)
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
                    map.me = doubleArrayOf(loc.latitude, loc.longitude)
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
        if (code == 9 && res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) {
            startRfListen()
            return
        }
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
            map.me = doubleArrayOf(loc.latitude, loc.longitude)
            updateBearings()
        }
    }

    internal fun startLocUpdates() {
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
            if (mapRotate) map.heading = compass.heading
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
    }

    override fun onResume() {
        super.onResume()
        startCompass()
        startLocUpdates()
        resumeTeam()
        Chat.sync(this)
    }

    // The map loads underneath while the logo shows.
    private fun showSplash() {
        val logo = android.widget.ImageView(this)
        logo.setImageResource(R.drawable.splash_logo)
        logo.scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        logo.setBackgroundColor(Color.rgb(22, 27, 35))
        logo.setPadding(dp(16), dp(16), dp(16), dp(16))
        logo.isClickable = true
        logo.elevation = dp(30).toFloat()
        addContentView(logo, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        logo.postDelayed({ (logo.parent as? ViewGroup)?.removeView(logo) }, 3000)
    }

    private fun clearTempMaps() {
        dem.temp.deleteRecursively()
        tiles.temp.deleteRecursively()
    }

    override fun onDestroy() {
        if (isFinishing) {
            clearTempMaps()
            Chat.stopNearby()
            Chat.app = null
        }
        super.onDestroy()
    }

    override fun onStop() {
        autoSave()
        super.onStop()
    }

    override fun onPause() {
        super.onPause()
        stopRadio()
        stopCompass()
        try {
            getSystemService(LocationManager::class.java).removeUpdates(locListener)
        } catch (t: Throwable) {
        }
        store.mapLat = map.cLat
        store.mapLon = map.cLon
        store.mapZoom = map.zoom
    }

    // ---------- reset ----------
    internal fun clearCoverage() {
        map.overlays = emptyList()
        map.links = emptyList()
    }

    internal fun clearPoints() {
        map.a = null
        map.b = null
        target = ' '
        clearExtras()
        pointsChanged()
    }

    // ---------- path analysis ----------
    internal fun analyze(c1: Char = 'A', c2: Char = 'B') {
        val a = pointOf(c1)
        val b = pointOf(c2)
        if (a == null || b == null) {
            status.text = "Set both $c1 and $c2 first."
            return
        }
        if (busy) return stillWorking()
        busy = true
        val link = link(c1, c2)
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
                val named = summary(res, link).replace("A\u2192B", "$c1\u2192$c2").replace("B\u2192A", "$c2\u2192$c1")
                val txt = "Radios: " + (if (pathSpots.size >= 2) pathSpots.joinToString(", ") { it.label } else "$c1, $c2") + "\n" + named + if (failed > 0) "\nWarning: $failed terrain tiles are missing (counted as sea level). Connect once, or download this area in Offline maps." else ""
                val pairLinks = pairLines(if (pathSpots.size >= 2) pathSpots else spots().filter { it.key == c1.toString() || it.key == c2.toString() })
                runOnUiThread {
                    profile.res = res
                    showProfileView()
                    setBlocker(a, b, res, z)
                    map.links = pairLinks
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
        val worst = min(r.marginAB, r.marginBA)
        if (worst < 0 && r.worstObstructionM <= 0) {
            sb.append("The path is clear, but these radios fall %.0f dB short over this distance. More power, a better or higher antenna, or a relay would close it.\n".format(-worst))
        } else if (worst < 0) {
            sb.append("Blocked by terrain and short on signal. Try raising an antenna (Tools > height what-if) or Tools > Relay POS LX.\n")
        }
        sb.append("Path loss %.0f dB (distance %.0f, terrain %.0f). ".format(r.baseLoss + r.diffLoss, r.baseLoss, r.diffLoss))
        sb.append("Assumes %.0f dB for trees/body, receiver %.0f dBm, %.0f dB wanted for reliable.".format(l.extraLossDb, l.sensDbm, l.fadeDb))
        return sb.toString()
    }
}
