package com.example.coverageplanner

/** CSV import for repeater lists (RepeaterBook-style exports, hand-made sheets). Rows without coordinates are skipped. */
object RepCsv {
    fun splitLine(line: String): List<String> {
        val out = ArrayList<String>()
        val sb = StringBuilder()
        var q = false
        var i = 0
        while (i < line.length) {
            val c = line[i]
            if (q) {
                if (c == '"' && i + 1 < line.length && line[i + 1] == '"') {
                    sb.append('"')
                    i++
                } else if (c == '"') q = false else sb.append(c)
            } else when (c) {
                '"' -> q = true
                ',' -> { out.add(sb.toString().trim()); sb.setLength(0) }
                else -> sb.append(c)
            }
            i++
        }
        out.add(sb.toString().trim())
        return out
    }

    private fun idx(h: List<String>, vararg names: String): Int {
        for (n in names) { val i = h.indexOf(n); if (i >= 0) return i }
        for (n in names) { val i = h.indexOfFirst { it.contains(n) }; if (i >= 0) return i }
        return -1
    }

    private fun num(s: String?): Double? = s?.replace(Regex("[^0-9.+-]"), "")?.toDoubleOrNull()

    fun parse(text: String, source: String): Pair<List<Rep>, Int> {
        val lines = text.lines().filter { it.isNotBlank() }
        if (lines.size < 2) return Pair(emptyList(), 0)
        val h = splitLine(lines[0]).map { it.lowercase().trim() }
        val cName = idx(h, "name", "repeater name", "landmark", "description")
        val cCall = idx(h, "callsign", "call sign", "call")
        val cOut = idx(h, "output", "output freq", "frequency", "freq", "rx freq")
        val cIn = idx(h, "input", "input freq", "tx freq")
        val cOff = idx(h, "offset")
        val cTone = idx(h, "uplink tone", "pl tone", "pl", "ctcss", "tone")
        val cLat = idx(h, "latitude", "lat")
        val cLon = idx(h, "longitude", "long", "lon", "lng")
        val cCity = idx(h, "nearest city", "city", "location")
        val cNote = idx(h, "notes", "note", "comment")
        val out = ArrayList<Rep>()
        var skipped = 0
        var id = System.currentTimeMillis()
        for (ln in lines.drop(1)) {
            val f = splitLine(ln)
            fun g(i: Int) = if (i >= 0 && i < f.size) f[i] else ""
            val lat = num(g(cLat))
            val lon = num(g(cLon))
            val fo = num(g(cOut))
            if (lat == null || lon == null || fo == null || lat !in -90.0..90.0 || lon !in -180.0..180.0 || (lat == 0.0 && lon == 0.0)) {
                skipped++
                continue
            }
            var fi = num(g(cIn)) ?: 0.0
            if (fi == 0.0) {
                val off = num(g(cOff))
                fi = if (off != null && off != 0.0) fo + (if (kotlin.math.abs(off) < 0.001) 0.0 else off) else if (fo in 462.5..462.75) fo + 5.0 else 0.0
            }
            val call = g(cCall)
            val city = g(cCity)
            val name = g(cName).ifEmpty { call.ifEmpty { city.ifEmpty { "Repeater" } } }
            out.add(Rep(id++, name, call, fo, fi, g(cTone), lat, lon, city, g(cNote), source))
        }
        return Pair(out, skipped)
    }
}
