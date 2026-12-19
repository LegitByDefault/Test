package com.example.coverageplanner

import android.util.Xml
import org.xmlpull.v1.XmlPullParser
import java.io.InputStream

class Wpt(val name: String, val lat: Double, val lon: Double, val type: String, val desc: String)
class GpxData(val wpts: List<Wpt>, val route: List<DoubleArray>)

object Gpx {
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")

    fun write(marks: List<Mark>, types: Map<Int, MType>, route: List<DoubleArray>, reps: List<Rep>): String {
        val sb = StringBuilder()
        sb.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n")
        sb.append("<gpx version=\"1.1\" creator=\"Coverage Planner\" xmlns=\"http://www.topografix.com/GPX/1/1\">\n")
        for (m in marks) {
            sb.append("<wpt lat=\"%.6f\" lon=\"%.6f\"><name>%s</name>".format(m.lat, m.lon, esc(m.name)))
            if (m.note.isNotEmpty()) sb.append("<desc>${esc(m.note)}</desc>")
            sb.append("<type>${esc(types[m.typeId]?.name ?: "Waypoint")}</type></wpt>\n")
        }
        for (r in reps) {
            val d = "%.4f MHz, tone %s".format(r.outMhz, r.tone.ifEmpty { "none" })
            sb.append("<wpt lat=\"%.6f\" lon=\"%.6f\"><name>%s</name><desc>%s</desc><type>Repeater</type></wpt>\n".format(r.lat, r.lon, esc(r.call.ifEmpty { r.name }), esc(d)))
        }
        if (route.size > 1) {
            sb.append("<rte><name>Route</name>\n")
            for (p in route) sb.append("<rtept lat=\"%.6f\" lon=\"%.6f\"/>\n".format(p[0], p[1]))
            sb.append("</rte>\n")
        }
        sb.append("</gpx>\n")
        return sb.toString()
    }

    private fun thin(l: List<DoubleArray>, max: Int): List<DoubleArray> {
        if (l.size <= max) return l
        val step = l.size.toDouble() / (max - 1)
        val out = ArrayList<DoubleArray>()
        var i = 0.0
        while (out.size < max - 1) {
            out.add(l[i.toInt()])
            i += step
        }
        out.add(l.last())
        return out
    }

    fun parse(inp: InputStream): GpxData {
        val p = Xml.newPullParser()
        p.setInput(inp, null)
        val w = ArrayList<Wpt>()
        val rte = ArrayList<DoubleArray>()
        val trk = ArrayList<DoubleArray>()
        var inW = false
        var lat = 0.0
        var lon = 0.0
        var name = ""
        var type = ""
        var desc = ""
        var ev = p.eventType
        while (ev != XmlPullParser.END_DOCUMENT) {
            if (ev == XmlPullParser.START_TAG) {
                when (p.name) {
                    "wpt" -> {
                        inW = true
                        lat = p.getAttributeValue(null, "lat")?.toDoubleOrNull() ?: 0.0
                        lon = p.getAttributeValue(null, "lon")?.toDoubleOrNull() ?: 0.0
                        name = ""
                        type = ""
                        desc = ""
                    }
                    "rtept" -> rte.add(doubleArrayOf(p.getAttributeValue(null, "lat").toDouble(), p.getAttributeValue(null, "lon").toDouble()))
                    "trkpt" -> trk.add(doubleArrayOf(p.getAttributeValue(null, "lat").toDouble(), p.getAttributeValue(null, "lon").toDouble()))
                    "name" -> if (inW) name = p.nextText()
                    "type" -> if (inW) type = p.nextText()
                    "desc", "cmt" -> if (inW) desc = p.nextText()
                }
            } else if (ev == XmlPullParser.END_TAG && p.name == "wpt") {
                w.add(Wpt(name, lat, lon, type, desc))
                inW = false
            }
            ev = p.next()
        }
        return GpxData(w, thin(if (rte.size > 1) rte else trk, 400))
    }
}
