package com.example.coverageplanner

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

class MType(val id: Int, var name: String, var color: Int, var symbol: String = "dot")

val SYMBOLS = listOf(
    "dot" to "", "danger" to "\u26A0\uFE0F", "water" to "\uD83D\uDCA7", "camp" to "\u26FA", "extraction" to "\uD83D\uDE81",
    "radio" to "\uD83D\uDCFB", "repeater" to "\uD83D\uDCE1", "vehicle" to "\uD83D\uDE97", "peak" to "\u26F0\uFE0F",
    "trailhead" to "\uD83D\uDEA9", "medical" to "\uD83C\uDFE5", "cache" to "\uD83D\uDCE6", "lookout" to "\uD83D\uDD2D", "star" to "\u2B50"
)

fun glyph(sym: String): String = SYMBOLS.firstOrNull { it.first == sym }?.second ?: ""
class Mark(val id: Long, var name: String, var typeId: Int, val lat: Double, val lon: Double, var note: String, var radio: String = "Handheld 5 W", var isRadio: Boolean = false)
class Rep(val id: Long, var name: String, var call: String, var outMhz: Double, var inMhz: Double, var tone: String, val lat: Double, val lon: Double, var city: String, var note: String, val source: String)
class Custom(val name: String, val power: Double, val height: Double, val gain: Double)

class Store(ctx: Context) {
    private val sp = ctx.getSharedPreferences("planner", Context.MODE_PRIVATE)

    private fun gi(k: String, d: Int) = sp.getInt(k, d)
    private fun pi(k: String, v: Int) = sp.edit().putInt(k, v).apply()
    private fun gd(k: String, d: Double) = sp.getString(k, null)?.toDoubleOrNull() ?: d
    private fun pd(k: String, v: Double) = sp.edit().putString(k, v.toString()).apply()
    private fun gb(k: String, d: Boolean) = sp.getBoolean(k, d)
    private fun pb(k: String, v: Boolean) = sp.edit().putBoolean(k, v).apply()

    var units: Int
        get() = gi("units", 0)
        set(v) = pi("units", v)
    var sens: Double
        get() = gd("sens", -115.0)
        set(v) = pd("sens", v)
    var clutter: Double
        get() = gd("clutter", 6.0)
        set(v) = pd("clutter", v)
    var fade: Double
        get() = gd("fade", 10.0)
        set(v) = pd("fade", v)
    var trueNorth: Boolean
        get() = gb("trueNorth", true)
        set(v) = pb("trueNorth", v)
    var coordFmt: Int
        get() = gi("coordFmt", 0)
        set(v) = pi("coordFmt", v)
    var base: Int
        get() = gi("base", 0)
        set(v) = pi("base", v)
    var compassOn: Boolean
        get() = gb("compassOn", true)
        set(v) = pb("compassOn", v)
    var covMode: Int
        get() = gi("covMode", 0)
        set(v) = pi("covMode", v)
    var fIdx: Int
        get() = gi("fIdx", 0)
        set(v) = pi("fIdx", v)
    var rIdx: Int
        get() = gi("rIdx", 1)
        set(v) = pi("rIdx", v)
    var eqA: String
        get() = sp.getString("eqA", "Handheld 5 W") ?: "Handheld 5 W"
        set(v) = sp.edit().putString("eqA", v).apply()
    var eqB: String
        get() = sp.getString("eqB", "Handheld 5 W") ?: "Handheld 5 W"
        set(v) = sp.edit().putString("eqB", v).apply()
    var mapLat: Double
        get() = gd("mapLat", 61.6)
        set(v) = pd("mapLat", v)
    var mapLon: Double
        get() = gd("mapLon", -149.4)
        set(v) = pd("mapLon", v)
    var mapZoom: Double
        get() = gd("mapZoom", 9.0)
        set(v) = pd("mapZoom", v)
    val hasView: Boolean get() = sp.contains("mapLat")
    var radiusKm: Double
        get() = gd("radiusKm", 0.0)
        set(v) = pd("radiusKm", v)
    var teamName: String
        get() = sp.getString("teamName", "") ?: ""
        set(v) = sp.edit().putString("teamName", v).apply()
    var teamCode: String
        get() = sp.getString("teamCode", "") ?: ""
        set(v) = sp.edit().putString("teamCode", v).apply()
    var teamSec: Int
        get() = gi("teamSec", 60)
        set(v) = pi("teamSec", v)
    var teamOn: Boolean
        get() = gb("teamOn", false)
        set(v) = pb("teamOn", v)
    val deviceId: String
        get() {
            var v = sp.getString("devId", null)
            if (v == null) {
                v = java.util.UUID.randomUUID().toString().replace("-", "").take(10)
                sp.edit().putString("devId", v).apply()
            }
            return v
        }
    var beaconName: String
        get() = sp.getString("beaconName", "") ?: ""
        set(v) = sp.edit().putString("beaconName", v).apply()
    var beaconSvc: Int
        get() = gi("beaconSvc", 1)
        set(v) = pi("beaconSvc", v)
    var beaconSec: Int
        get() = gi("beaconSec", 60)
        set(v) = pi("beaconSec", v)
    var hamOk: Boolean
        get() = gb("hamOk", false)
        set(v) = pb("hamOk", v)
    var lastType: Int
        get() = gi("lastType", 1)
        set(v) = pi("lastType", v)

    fun resetSettings() {
        for (k in listOf("units", "sens", "clutter", "fade", "trueNorth", "coordFmt")) sp.edit().remove(k).apply()
    }

    // ---------- custom radios ----------
    fun customs(): MutableList<Custom> {
        val out = ArrayList<Custom>()
        try {
            val a = JSONArray(sp.getString("customs", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Custom(o.getString("n"), o.getDouble("p"), o.getDouble("h"), o.getDouble("g")))
            }
        } catch (t: Throwable) {
        }
        return out
    }

    fun saveCustoms(l: List<Custom>) {
        val a = JSONArray()
        for (c in l) a.put(JSONObject().put("n", c.name).put("p", c.power).put("h", c.height).put("g", c.gain))
        sp.edit().putString("customs", a.toString()).apply()
    }

    // ---------- marker types ----------
    fun types(): MutableList<MType> {
        val out = ArrayList<MType>()
        try {
            val a = JSONArray(sp.getString("types", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(MType(o.getInt("i"), o.getString("n"), o.getInt("c"), o.optString("s", "dot")))
            }
        } catch (t: Throwable) {
        }
        if (out.isEmpty()) {
            out.add(MType(1, "Waypoint", Color.rgb(255, 152, 0), "dot"))
            out.add(MType(2, "Camp", Color.rgb(46, 160, 67), "camp"))
            out.add(MType(3, "Station / repeater", Color.rgb(156, 39, 176), "repeater"))
            out.add(MType(4, "Hazard", Color.rgb(211, 47, 47), "danger"))
            out.add(MType(5, "Water", Color.rgb(33, 150, 243), "water"))
            out.add(MType(6, "Trailhead", Color.rgb(121, 85, 72), "trailhead"))
            out.add(MType(7, "Extraction", Color.rgb(0, 150, 136), "extraction"))
            out.add(MType(8, "Radio", Color.rgb(63, 81, 181), "radio"))
            sp.edit().putBoolean("symMig", true).apply()
            saveTypes(out)
        } else if (!sp.getBoolean("symMig", false)) {
            // older installs: give the original types their symbols and add the new ones
            val bySym = mapOf("Camp" to "camp", "Station / repeater" to "repeater", "Hazard" to "danger", "Water" to "water", "Trailhead" to "trailhead")
            for (t in out) if (t.symbol == "dot") t.symbol = bySym[t.name] ?: "dot"
            var next = (out.maxOfOrNull { it.id } ?: 0) + 1
            if (out.none { it.name == "Extraction" }) out.add(MType(next++, "Extraction", Color.rgb(0, 150, 136), "extraction"))
            if (out.none { it.name == "Radio" }) out.add(MType(next, "Radio", Color.rgb(63, 81, 181), "radio"))
            sp.edit().putBoolean("symMig", true).apply()
            saveTypes(out)
        }
        return out
    }

    fun saveTypes(l: List<MType>) {
        val a = JSONArray()
        for (t in l) a.put(JSONObject().put("i", t.id).put("n", t.name).put("c", t.color).put("s", t.symbol))
        sp.edit().putString("types", a.toString()).apply()
    }

    // ---------- markers ----------
    fun marks(): MutableList<Mark> {
        val out = ArrayList<Mark>()
        try {
            val a = JSONArray(sp.getString("marks", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Mark(o.getLong("i"), o.getString("n"), o.getInt("t"), o.getDouble("la"), o.getDouble("lo"), o.optString("o", ""), o.optString("r", "Handheld 5 W"), o.optBoolean("q", false)))
            }
        } catch (t: Throwable) {
        }
        return out
    }

    fun saveMarks(l: List<Mark>) {
        val a = JSONArray()
        for (m in l) a.put(JSONObject().put("i", m.id).put("n", m.name).put("t", m.typeId).put("la", m.lat).put("lo", m.lon).put("o", m.note).put("r", m.radio).put("q", m.isRadio))
        sp.edit().putString("marks", a.toString()).apply()
    }

    // ---------- route ----------
    fun route(): MutableList<DoubleArray> {
        val out = ArrayList<DoubleArray>()
        try {
            val a = JSONArray(sp.getString("route", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONArray(i)
                out.add(doubleArrayOf(o.getDouble(0), o.getDouble(1)))
            }
        } catch (t: Throwable) {
        }
        return out
    }

    fun saveRoute(l: List<DoubleArray>) {
        val a = JSONArray()
        for (p in l) a.put(JSONArray().put(p[0]).put(p[1]))
        sp.edit().putString("route", a.toString()).apply()
    }

    // ---------- repeaters ----------
    fun reps(): MutableList<Rep> {
        val out = ArrayList<Rep>()
        try {
            val a = JSONArray(sp.getString("reps", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Rep(o.getLong("i"), o.getString("n"), o.optString("c", ""), o.getDouble("o"), o.optDouble("p", 0.0), o.optString("t", ""),
                    o.getDouble("la"), o.getDouble("lo"), o.optString("y", ""), o.optString("x", ""), o.optString("s", "")))
            }
        } catch (t: Throwable) {
        }
        return out
    }

    fun saveReps(l: List<Rep>) {
        val a = JSONArray()
        for (r in l) a.put(JSONObject().put("i", r.id).put("n", r.name).put("c", r.call).put("o", r.outMhz).put("p", r.inMhz).put("t", r.tone)
            .put("la", r.lat).put("lo", r.lon).put("y", r.city).put("x", r.note).put("s", r.source))
        sp.edit().putString("reps", a.toString()).apply()
    }
}
