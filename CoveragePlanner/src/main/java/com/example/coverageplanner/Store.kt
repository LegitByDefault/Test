package com.example.coverageplanner

import android.content.Context
import android.graphics.Color
import org.json.JSONArray
import org.json.JSONObject

class MType(val id: Int, var name: String, var color: Int)
class Mark(val id: Long, var name: String, var typeId: Int, val lat: Double, val lon: Double, var note: String, var radio: String = "Handheld 5 W")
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
                out.add(MType(o.getInt("i"), o.getString("n"), o.getInt("c")))
            }
        } catch (t: Throwable) {
        }
        if (out.isEmpty()) {
            out.add(MType(1, "Waypoint", Color.rgb(255, 152, 0)))
            out.add(MType(2, "Camp", Color.rgb(46, 160, 67)))
            out.add(MType(3, "Station / repeater", Color.rgb(156, 39, 176)))
            out.add(MType(4, "Hazard", Color.rgb(211, 47, 47)))
            out.add(MType(5, "Water", Color.rgb(33, 150, 243)))
            out.add(MType(6, "Trailhead", Color.rgb(121, 85, 72)))
            saveTypes(out)
        }
        return out
    }

    fun saveTypes(l: List<MType>) {
        val a = JSONArray()
        for (t in l) a.put(JSONObject().put("i", t.id).put("n", t.name).put("c", t.color))
        sp.edit().putString("types", a.toString()).apply()
    }

    // ---------- markers ----------
    fun marks(): MutableList<Mark> {
        val out = ArrayList<Mark>()
        try {
            val a = JSONArray(sp.getString("marks", "[]"))
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                out.add(Mark(o.getLong("i"), o.getString("n"), o.getInt("t"), o.getDouble("la"), o.getDouble("lo"), o.optString("o", ""), o.optString("r", "Handheld 5 W")))
            }
        } catch (t: Throwable) {
        }
        return out
    }

    fun saveMarks(l: List<Mark>) {
        val a = JSONArray()
        for (m in l) a.put(JSONObject().put("i", m.id).put("n", m.name).put("t", m.typeId).put("la", m.lat).put("lo", m.lon).put("o", m.note).put("r", m.radio))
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
