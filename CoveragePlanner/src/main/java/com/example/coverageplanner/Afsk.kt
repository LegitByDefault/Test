package com.example.coverageplanner

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/**
 * 1200 baud Bell 202 style AFSK with HDLC framing and CRC-16, the same physical layer packet radio and APRS use.
 * Plain data only: nothing here encrypts or hides anything.
 */
object Afsk {
    const val SR = 48000
    const val BAUD = 1200
    const val SPB = SR / BAUD // 40 samples per bit
    private const val MARK = 1200.0
    private const val SPACE = 2200.0

    fun crc16(d: ByteArray, len: Int = d.size): Int {
        var crc = 0xFFFF
        for (i in 0 until len) {
            crc = crc xor (d[i].toInt() and 0xFF)
            for (b in 0 until 8) crc = if (crc and 1 != 0) (crc ushr 1) xor 0x8408 else crc ushr 1
        }
        return crc.inv() and 0xFFFF
    }

    /** Raw channel bits: flags, bit-stuffed frame plus CRC, closing flags. LSB first. */
    fun frameBits(payload: ByteArray, preambleFlags: Int, tailFlags: Int): List<Boolean> {
        val bits = ArrayList<Boolean>()
        fun flag() { for (i in 0 until 8) bits.add(i in 1..6) }
        repeat(preambleFlags) { flag() }
        val crc = crc16(payload)
        val data = payload + byteArrayOf((crc and 0xFF).toByte(), (crc ushr 8).toByte())
        var ones = 0
        for (b in data) {
            for (i in 0 until 8) {
                val bit = (b.toInt() shr i) and 1 == 1
                bits.add(bit)
                if (bit) {
                    ones++
                    if (ones == 5) { bits.add(false); ones = 0 }
                } else ones = 0
            }
        }
        repeat(tailFlags) { flag() }
        return bits
    }

    /** Tones for the bits (NRZI), after leadMs of steady mark tone. Peak about 0.8 of full scale. */
    fun modulate(bits: List<Boolean>, leadMs: Int): ShortArray {
        val lead = SR * leadMs / 1000
        val out = ShortArray(lead + bits.size * SPB)
        var phase = 0.0
        var mark = true
        var n = 0
        fun tone(count: Int) {
            val inc = 2 * PI * (if (mark) MARK else SPACE) / SR
            for (i in 0 until count) {
                out[n++] = (sin(phase) * 0.8 * 32767).toInt().toShort()
                phase += inc
                if (phase > 2 * PI) phase -= 2 * PI
            }
        }
        tone(lead)
        for (b in bits) {
            if (!b) mark = !mark
            tone(SPB)
        }
        // short fade in and out so the radio doesn't click
        val ramp = SR / 200
        for (i in 0 until ramp) {
            val g = i / ramp.toDouble()
            out[i] = (out[i] * g).toInt().toShort()
            out[out.size - 1 - i] = (out[out.size - 1 - i] * g).toInt().toShort()
        }
        return out
    }

    fun burst(payload: ByteArray, leadMs: Int = 120): ShortArray = modulate(frameBits(payload, 14, 2), leadMs)
}

class AfskDemod(private val onFrame: (ByteArray) -> Unit) {
    private val n = Afsk.SPB
    private val bmI = DoubleArray(n)
    private val bmQ = DoubleArray(n)
    private val bsI = DoubleArray(n)
    private val bsQ = DoubleArray(n)
    private var sMI = 0.0
    private var sMQ = 0.0
    private var sSI = 0.0
    private var sSQ = 0.0
    private var idx = 0
    private var phM = 0.0
    private var phS = 0.0
    private val incM = 2 * PI * 1200.0 / Afsk.SR
    private val incS = 2 * PI * 2200.0 / Afsk.SR
    private var prevSign = true
    private var phase = 0.0
    private var prevLevel = true
    private var raw = 0
    private var inFrame = false
    private var ones = 0
    private val bits = ArrayList<Boolean>()

    fun feed(x: ShortArray, count: Int) {
        for (i in 0 until count) sample(x[i] / 32768.0)
    }

    private fun sample(x: Double) {
        val a = x * cos(phM)
        val b = x * sin(phM)
        val c = x * cos(phS)
        val d = x * sin(phS)
        phM += incM
        phS += incS
        if (phM > 2 * PI) phM -= 2 * PI
        if (phS > 2 * PI) phS -= 2 * PI
        sMI += a - bmI[idx]; bmI[idx] = a
        sMQ += b - bmQ[idx]; bmQ[idx] = b
        sSI += c - bsI[idx]; bsI[idx] = c
        sSQ += d - bsQ[idx]; bsQ[idx] = d
        idx = (idx + 1) % n
        val sign = (sMI * sMI + sMQ * sMQ) > (sSI * sSI + sSQ * sSQ)
        if (sign != prevSign) {
            // a tone change shows up half a window after the symbol boundary
            var err = n / 2.0 - phase
            if (err > n / 2.0) err -= n
            if (err < -n / 2.0) err += n
            phase += err * 0.3
        }
        prevSign = sign
        phase += 1.0
        if (phase >= n) {
            phase -= n
            bit(sign)
        }
    }

    private fun bit(level: Boolean) {
        val b = level == prevLevel // NRZI: no change = 1
        prevLevel = level
        raw = (raw ushr 1) or (if (b) 0x80 else 0)
        if (raw == 0x7E) {
            if (inFrame) finish()
            inFrame = true
            bits.clear()
            ones = 0
            return
        }
        if (!inFrame) return
        if (b) {
            ones++
            if (ones >= 7) {
                inFrame = false
                return
            }
            if (ones <= 5) bits.add(true)
        } else {
            if (ones == 5) {
                ones = 0
                return
            }
            ones = 0
            bits.add(false)
        }
        if (bits.size > 8 * 300) inFrame = false
    }

    private fun finish() {
        val nb = bits.size - 6
        if (nb < 24 || nb % 8 != 0) return
        val bytes = ByteArray(nb / 8)
        for (i in 0 until nb) if (bits[i]) bytes[i / 8] = (bytes[i / 8].toInt() or (1 shl (i % 8))).toByte()
        val len = bytes.size - 2
        val crc = (bytes[len].toInt() and 0xFF) or ((bytes[len + 1].toInt() and 0xFF) shl 8)
        if (Afsk.crc16(bytes, len) == crc) onFrame(bytes.copyOfRange(0, len))
    }
}

/** 18-byte position beacon: type, 8-char name or call sign, latitude, longitude, spare. */
object Beacon {
    class Pos(val name: String, val lat: Double, val lon: Double)

    fun clean(name: String) = name.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' || it == '-' }.take(8)

    fun encode(name: String, lat: Double, lon: Double): ByteArray {
        val b = ByteArray(18)
        b[0] = 0xA1.toByte()
        val nm = clean(name).padEnd(8, ' ')
        for (i in 0 until 8) b[1 + i] = nm[i].code.toByte()
        fun put(off: Int, v: Int) { for (i in 0 until 4) b[off + i] = (v ushr (24 - 8 * i)).toByte() }
        put(9, Math.round(lat * 1e5).toInt())
        put(13, Math.round(lon * 1e5).toInt())
        return b
    }

    fun decode(b: ByteArray): Pos? {
        if (b.size != 18 || (b[0].toInt() and 0xFF) != 0xA1) return null
        fun get(off: Int): Int { var v = 0; for (i in 0 until 4) v = (v shl 8) or (b[off + i].toInt() and 0xFF); return v }
        val lat = get(9) / 1e5
        val lon = get(13) / 1e5
        if (abs(lat) > 90 || abs(lon) > 180) return null
        return Pos(String(b, 1, 8).trim(), lat, lon)
    }
}
