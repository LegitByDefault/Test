package com.example.coverageplanner

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tan

class LL(val lat: Double, val lon: Double, val note: String = "")

object Coords {
    val formatNames = listOf("Decimal degrees", "Degrees + minutes", "Deg min sec", "UTM", "MGRS")

    private const val K0 = 0.9996
    private const val E = 0.00669438
    private const val R = 6378137.0
    private val E2 = E * E
    private val E3 = E2 * E
    private val EP2 = E / (1 - E)
    private val SQRT_E = sqrt(1 - E)
    private val EE = (1 - SQRT_E) / (1 + SQRT_E)
    private val EE2 = EE * EE
    private val EE3 = EE2 * EE
    private val EE4 = EE3 * EE
    private val EE5 = EE4 * EE
    private val M1 = 1 - E / 4 - 3 * E2 / 64 - 5 * E3 / 256
    private val M2 = 3 * E / 8 + 3 * E2 / 32 + 45 * E3 / 1024
    private val M3 = 15 * E2 / 256 + 45 * E3 / 1024
    private val M4 = 35 * E3 / 3072
    private val P2 = 3.0 / 2 * EE - 27.0 / 32 * EE3 + 269.0 / 512 * EE5
    private val P3 = 21.0 / 16 * EE2 - 55.0 / 32 * EE4
    private val P4 = 151.0 / 96 * EE3 - 417.0 / 128 * EE5
    private val P5 = 1097.0 / 512 * EE4
    private const val BANDS = "CDEFGHJKLMNPQRSTUVWXX"

    class Utm(val easting: Double, val northing: Double, val zone: Int, val band: Char)

    // ---------- UTM ----------
    fun toUtm(lat: Double, lon: Double): Utm {
        val latR = Math.toRadians(lat)
        val sinL = sin(latR)
        val cosL = cos(latR)
        val tanL = tan(latR)
        val tan2 = tanL * tanL
        val tan4 = tan2 * tan2
        var zone = floor((lon + 180) / 6).toInt() + 1
        if (zone > 60) zone = 60
        val cLon = (zone - 1) * 6 - 180 + 3.0
        val n = R / sqrt(1 - E * sinL * sinL)
        val c = EP2 * cosL * cosL
        val a = cosL * Math.toRadians(lon - cLon)
        val a2 = a * a
        val a3 = a2 * a
        val a4 = a3 * a
        val a5 = a4 * a
        val a6 = a5 * a
        val m = R * (M1 * latR - M2 * sin(2 * latR) + M3 * sin(4 * latR) - M4 * sin(6 * latR))
        val e = K0 * n * (a + a3 / 6 * (1 - tan2 + c) + a5 / 120 * (5 - 18 * tan2 + tan4 + 72 * c - 58 * EP2)) + 500000
        var nn = K0 * (m + n * tanL * (a2 / 2 + a4 / 24 * (5 - tan2 + 9 * c + 4 * c * c) + a6 / 720 * (61 - 58 * tan2 + tan4 + 600 * c - 330 * EP2)))
        if (lat < 0) nn += 10000000
        val band = BANDS[((lat + 80) / 8).toInt().coerceIn(0, 20)]
        return Utm(e, nn, zone, band)
    }

    fun fromUtm(easting: Double, northing: Double, zone: Int, north: Boolean): DoubleArray {
        val x = easting - 500000
        val y = if (north) northing else northing - 10000000
        val m = y / K0
        val mu = m / (R * M1)
        val pRad = mu + P2 * sin(2 * mu) + P3 * sin(4 * mu) + P4 * sin(6 * mu) + P5 * sin(8 * mu)
        val pSin = sin(pRad)
        val pSin2 = pSin * pSin
        val pCos = cos(pRad)
        val pTan = pSin / pCos
        val pTan2 = pTan * pTan
        val pTan4 = pTan2 * pTan2
        val epSin = 1 - E * pSin2
        val epSinSqrt = sqrt(epSin)
        val n = R / epSinSqrt
        val r = (1 - E) / epSin
        val c = EP2 * pCos * pCos
        val c2 = c * c
        val d = x / (n * K0)
        val d2 = d * d
        val d3 = d2 * d
        val d4 = d3 * d
        val d5 = d4 * d
        val d6 = d5 * d
        val lat = pRad - pTan / r * (d2 / 2 - d4 / 24 * (5 + 3 * pTan2 + 10 * c - 4 * c2 - 9 * EP2)) +
            d6 / 720 * (61 + 90 * pTan2 + 298 * c + 45 * pTan4 - 252 * EP2 - 3 * c2)
        val lon = (d - d3 / 6 * (1 + 2 * pTan2 + c) + d5 / 120 * (5 - 2 * c + 28 * pTan2 - 3 * c2 + 8 * EP2 + 24 * pTan4)) / pCos
        return doubleArrayOf(Math.toDegrees(lat), Math.toDegrees(lon) + (zone - 1) * 6 - 180 + 3.0)
    }

    // ---------- MGRS ----------
    private val colSets = arrayOf("ABCDEFGH", "JKLMNPQR", "STUVWXYZ")
    private const val ROWS = "ABCDEFGHJKLMNPQRSTUV"

    fun toMgrs(lat: Double, lon: Double, digits: Int = 5): String {
        val u = toUtm(lat, lon)
        val e100 = floor(u.easting / 100000).toInt()
        val n100 = floor(u.northing / 100000).toInt()
        val col = colSets[(u.zone - 1) % 3][(e100 - 1).coerceIn(0, 7)]
        val row = ROWS[(n100 + if (u.zone % 2 == 0) 5 else 0) % 20]
        val scale = 10.0.pow(5 - digits)
        val ee = (floor((u.easting % 100000) / scale).toLong()).toString().padStart(digits, '0')
        val nn = (floor((u.northing % 100000) / scale).toLong()).toString().padStart(digits, '0')
        return "%02d%c %c%c %s %s".format(u.zone, u.band, col, row, ee, nn)
    }

    fun fromMgrs(zone: Int, band: Char, col: Char, row: Char, digits: String): LL? {
        if (digits.length % 2 != 0 || digits.length > 10) return null
        val half = digits.length / 2
        val bi = BANDS.indexOf(band)
        if (bi < 0 || zone !in 1..60) return null
        val ci = colSets[(zone - 1) % 3].indexOf(col)
        val ri = ROWS.indexOf(row)
        if (ci < 0 || ri < 0) return null
        val scale = 10.0.pow(5 - half)
        val ePart = if (half == 0) 0.0 else digits.substring(0, half).toDouble() * scale + scale / 2
        val nPart = if (half == 0) 0.0 else digits.substring(half).toDouble() * scale + scale / 2
        val easting = (ci + 1) * 100000 + ePart
        val rowIdx = ((ri - if (zone % 2 == 0) 5 else 0) % 20 + 20) % 20
        var northing = rowIdx * 100000 + nPart
        val lat0 = bi * 8 - 80.0
        val cLon = (zone - 1) * 6 - 180 + 3.0
        val minN = floor(toUtm(lat0.coerceAtLeast(-79.9), cLon).northing / 100000) * 100000
        while (northing < minN) northing += 2000000
        val p = fromUtm(easting, northing, zone, band >= 'N')
        return LL(p[0], p[1])
    }

    // ---------- formatting ----------
    private fun hemi(v: Double, pos: Char, neg: Char) = if (v >= 0) pos else neg

    fun format(lat: Double, lon: Double, fmt: Int): String = when (fmt) {
        1 -> {
            val a = abs(lat)
            val b = abs(lon)
            "%d\u00b0 %.4f' %c, %d\u00b0 %.4f' %c".format(
                a.toInt(), (a - a.toInt()) * 60, hemi(lat, 'N', 'S'), b.toInt(), (b - b.toInt()) * 60, hemi(lon, 'E', 'W')
            )
        }
        2 -> {
            fun dms(v: Double): String {
                val a = abs(v)
                val d = a.toInt()
                val mm = (a - d) * 60
                val m = mm.toInt()
                return "%d\u00b0 %d' %.1f\"".format(d, m, (mm - m) * 60)
            }
            "${dms(lat)} ${hemi(lat, 'N', 'S')}, ${dms(lon)} ${hemi(lon, 'E', 'W')}"
        }
        3 -> {
            val u = toUtm(lat, lon)
            "%d%c %d %d".format(u.zone, u.band, Math.round(u.easting), Math.round(u.northing))
        }
        4 -> toMgrs(lat, lon)
        else -> "%.5f, %.5f".format(lat, lon)
    }

    fun mapsLink(lat: Double, lon: Double) = "https://maps.google.com/?q=%.5f,%.5f".format(lat, lon)

    /** Text for sharing by SMS: readable coordinates plus a tappable link. */
    fun shareText(lat: Double, lon: Double, fmt: Int) = format(lat, lon, fmt) + "\n" + mapsLink(lat, lon)

    // ---------- parsing ----------
    private fun clean(s: String): String = s
        .replace('\u00b0', '\u00b0').replace('\u00ba', '\u00b0').replace('\u02da', '\u00b0')
        .replace('\u2032', '\'').replace('\u2019', '\'').replace('\u2018', '\'').replace('`', '\'')
        .replace('\u2033', '"').replace('\u201d', '"').replace('\u201c', '"').replace("''", "\"")
        .replace('\u2212', '-').replace('\u2013', '-')
        .replace("\u00a0", " ")
        .replace(Regex("\\b(lat(?:itude)?|lon(?:g|gitude)?|lng)\\b\\s*[:=]?", RegexOption.IGNORE_CASE), " ")
        .replace(Regex("\\bnorth\\b", RegexOption.IGNORE_CASE), "N")
        .replace(Regex("\\bsouth\\b", RegexOption.IGNORE_CASE), "S")
        .replace(Regex("\\beast\\b", RegexOption.IGNORE_CASE), "E")
        .replace(Regex("\\bwest\\b", RegexOption.IGNORE_CASE), "W")

    private val num = "-?\\d+(?:\\.\\d+)?"

    private fun valid(lat: Double, lon: Double) = lat in -90.0..90.0 && lon in -180.0..180.0

    private fun fromLink(t: String): LL? {
        val pats = listOf(
            "@($num),($num)",
            "!3d($num)!4d($num)",
            "[?&](?:q|ll|query|center|destination|daddr|saddr|sll)=($num)(?:,|%2C)\\s*($num)",
            "geo:($num),($num)",
            "mlat=($num)&mlon=($num)",
            "#map=\\d+/($num)/($num)"
        )
        for (p in pats) {
            val m = Regex(p).find(t) ?: continue
            val la = m.groupValues[1].toDouble()
            val lo = m.groupValues[2].toDouble()
            if (valid(la, lo)) return LL(la, lo)
        }
        return null
    }

    private val mgrsRe = Regex("(?<![\\w.])(\\d{1,2})\\s*([C-HJ-NP-X])\\s*([A-HJ-NP-Z])\\s*([A-HJ-NP-V])\\s*((?:\\d\\s*){2,10})(?![\\w])", RegexOption.IGNORE_CASE)
    private val utmRe = Regex("(?<![\\w.])(\\d{1,2})\\s*([C-HJ-NP-X])\\s+(\\d{5,7})(?:\\.\\d+)?\\s*(?:m\\s*)?E?[,;\\s]+(\\d{6,8})(?:\\.\\d+)?\\s*m?\\s*N?(?![\\w.])", RegexOption.IGNORE_CASE)

    private fun comp(hemiPre: String, deg: String, min: String, sec: String, hemiSuf: String): Pair<Double, Char?>? {
        var v = abs(deg.toDouble())
        if (min.isNotEmpty()) v += min.toDouble() / 60
        if (sec.isNotEmpty()) v += sec.toDouble() / 3600
        val h = (hemiPre + hemiSuf).uppercase().firstOrNull()
        val neg = deg.trim().startsWith("-")
        return when (h) {
            'S', 'W' -> Pair(-v, h)
            'N', 'E' -> Pair(v, h)
            else -> Pair(if (neg) -v else v, null)
        }
    }

    private val one = "(?:([NSEW])\\s*)?(-?\\d{1,3}(?:\\.\\d+)?)\\s*(?:[\u00b0d])?\\s*(?:(\\d{1,2}(?:\\.\\d+)?)\\s*(?:'|m)?\\s*)?(?:(\\d{1,2}(?:\\.\\d+)?)\\s*(?:\"|s)?\\s*)?([NSEW])?"
    private val pairRe = Regex("(?<![\\w.])$one\\s*[,;/\\s]\\s*$one(?![\\w.])", RegexOption.IGNORE_CASE)

    /**
     * Finds the first coordinate in free text. hintLat/hintLon (map centre) is used only to fix a
     * longitude pasted without a sign or W, e.g. "61.2181 149.9003" in Alaska.
     */
    fun parse(text: String, hintLat: Double? = null, hintLon: Double? = null): LL? {
        val t = clean(text.trim())
        if (t.isEmpty()) return null
        fromLink(t)?.let { return it }
        mgrsRe.find(t)?.let { m ->
            val g = m.groupValues
            val p = fromMgrs(g[1].toInt(), g[2].uppercase()[0], g[3].uppercase()[0], g[4].uppercase()[0], g[5].replace(Regex("\\s"), ""))
            if (p != null) return LL(p.lat, p.lon, "MGRS")
        }
        utmRe.find(t)?.let { m ->
            val g = m.groupValues
            val zone = g[1].toInt()
            val band = g[2].uppercase()[0]
            if (zone in 1..60) {
                val p = fromUtm(g[3].toDouble(), g[4].toDouble(), zone, band >= 'N')
                if (valid(p[0], p[1])) return LL(p[0], p[1], "UTM")
            }
        }
        for (m in pairRe.findAll(t)) {
            val g = m.groupValues.toMutableList()
            // "N 61.2 W 149.9": the W is the second number's prefix, not the first one's suffix
            if (g[1].isNotEmpty() && g[5].isNotEmpty() && g[6].isEmpty()) {
                g[6] = g[5]
                g[5] = ""
            }
            val c1 = comp(g[1], g[2], g[3], g[4], g[5]) ?: continue
            val c2 = comp(g[6], g[7], g[8], g[9], g[10]) ?: continue
            var lat = c1.first
            var lon = c2.first
            val h1 = c1.second
            val h2 = c2.second
            if (h1 == 'E' || h1 == 'W' || h2 == 'N' || h2 == 'S') {
                lat = c2.first
                lon = c1.first
            } else if (h1 == null && h2 == null && abs(c1.first) > 90 && abs(c2.first) <= 90) {
                lat = c2.first
                lon = c1.first
            }
            if (!valid(lat, lon)) continue
            var note = ""
            val explicit = (h1 != null || h2 != null) || (g[2].startsWith("-") || g[7].startsWith("-"))
            if (!explicit && hintLat != null && hintLon != null && lon > 0) {
                val d1 = Geo.dist(hintLat, hintLon, lat, lon)
                val d2 = Geo.dist(hintLat, hintLon, lat, -lon)
                if (d2 < d1 / 2 && d2 < 3000000) {
                    lon = -lon
                    note = "No W or minus sign, so I assumed West longitude."
                }
            }
            return LL(lat, lon, note)
        }
        return null
    }
}
