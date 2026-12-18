package com.example.waterfallpainter

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.text.StaticLayout
import android.text.TextPaint
import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

object Heat {
    fun color(t0: Float): Int {
        val t = t0.coerceIn(0f, 1f)
        fun c(x: Float) = (x.coerceIn(0f, 1f) * 255).toInt()
        return when {
            t < 0.25f -> Color.rgb(0, 0, c(0.2f + t / 0.25f * 0.8f))
            t < 0.5f -> Color.rgb(0, c((t - 0.25f) / 0.25f), 255)
            t < 0.75f -> Color.rgb(c((t - 0.5f) / 0.25f), 255, c(1f - (t - 0.5f) / 0.25f))
            else -> Color.rgb(255, c(1f - (t - 0.75f) / 0.25f), 0)
        }
    }
}

object Synth {
    const val SR = 48000
    const val SPEC_H = 64   // spectrogram layout: frequency rows
    const val WF_W = 96     // waterfall layout: frequency columns

    class Band(val name: String, val lo: Float, val hi: Float)

    val bands = listOf(
        Band("Hidden 17-22 kHz", 17000f, 22000f),
        Band("Radio audio 0.3-3 kHz", 300f, 3000f),
        Band("Wide 1-20 kHz", 1000f, 20000f)
    )

    /** Text to white-on-black bitmap. Spectrogram: one line, fixed height. Waterfall: wrapped, fixed width. */
    fun renderText(text: String, waterfall: Boolean): Bitmap {
        val p = TextPaint(Paint.ANTI_ALIAS_FLAG)
        p.color = Color.WHITE
        p.typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
        if (!waterfall) {
            val t = text.replace('\n', ' ')
            p.textSize = SPEC_H * 0.8f
            val w = max(48, ceil(p.measureText(t)).toInt() + 20)
            val bmp = Bitmap.createBitmap(w, SPEC_H, Bitmap.Config.ARGB_8888)
            val c = Canvas(bmp)
            c.drawColor(Color.BLACK)
            val fm = p.fontMetrics
            c.drawText(t, 10f, SPEC_H / 2f - (fm.ascent + fm.descent) / 2f, p)
            return bmp
        }
        p.textSize = 17f
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, p, WF_W - 8).build()
        val h = max(48, layout.height + 16)
        val bmp = Bitmap.createBitmap(WF_W, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        c.drawColor(Color.BLACK)
        c.translate(4f, 8f)
        layout.draw(c)
        return bmp
    }

    /**
     * Inverse spectrogram: every bright pixel becomes a sine at that pixel's frequency for that moment in time.
     * Spectrogram layout: x = time (left to right), y = frequency (top = high).
     * Waterfall layout: y = time (bottom row first, so newest ends on top like an SDR), x = frequency (left = low).
     */
    fun synth(bmp: Bitmap, waterfall: Boolean, band: Band, seconds: Int): ShortArray {
        val w = bmp.width
        val h = bmp.height
        val px = IntArray(w * h)
        bmp.getPixels(px, 0, w, 0, 0, w, h)
        val steps = if (waterfall) h else w
        val bins = if (waterfall) w else h
        val amp = Array(bins) { FloatArray(steps + 1) }
        for (t in 0 until steps) {
            for (k in 0 until bins) {
                val col: Int
                val row: Int
                if (waterfall) {
                    row = h - 1 - t
                    col = k
                } else {
                    col = t
                    row = h - 1 - k
                }
                val p = px[row * w + col]
                amp[k][t] = max(Color.red(p), max(Color.green(p), Color.blue(p))) / 255f
            }
        }
        val n = seconds * SR
        val out = FloatArray(n)
        val perStep = n.toDouble() / steps
        val rnd = java.util.Random(42)
        for (k in 0 until bins) {
            val a = amp[k]
            var any = false
            for (v in a) if (v > 0.02f) {
                any = true
                break
            }
            if (!any) continue
            val f = band.lo + (band.hi - band.lo) * (k + 0.5) / bins
            val step = 2 * PI * f / SR
            val ph0 = rnd.nextDouble() * 2 * PI
            for (i in 0 until n) {
                val s = i / perStep
                val i0 = s.toInt().coerceAtMost(steps - 1)
                val fr = (s - i0).toFloat()
                val v = a[i0] * (1 - fr) + a[i0 + 1] * fr
                if (v > 0.001f) out[i] += v * sin(ph0 + step * i).toFloat()
            }
        }
        var peak = 0f
        for (v in out) if (abs(v) > peak) peak = abs(v)
        val scale = if (peak > 1e-6f) 0.85f / peak else 0f
        val pcm = ShortArray(n)
        for (i in 0 until n) {
            val fade = minOf(1f, i / 1200f, (n - 1 - i) / 1200f)
            pcm[i] = (out[i] * scale * fade * 32767f).toInt().coerceIn(-32768, 32767).toShort()
        }
        return pcm
    }

    fun wav(pcm: ShortArray): ByteArray {
        val bo = ByteArrayOutputStream()
        fun i32(v: Int) { for (s in 0..24 step 8) bo.write((v shr s) and 0xff) }
        fun i16(v: Int) { bo.write(v and 0xff); bo.write((v shr 8) and 0xff) }
        val dataLen = pcm.size * 2
        bo.write("RIFF".toByteArray()); i32(36 + dataLen)
        bo.write("WAVEfmt ".toByteArray()); i32(16); i16(1); i16(1); i32(SR); i32(SR * 2); i16(2); i16(16)
        bo.write("data".toByteArray()); i32(dataLen)
        for (s in pcm) i16(s.toInt())
        return bo.toByteArray()
    }
}

object Fft {
    fun fft(re: DoubleArray, im: DoubleArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while ((j and bit) != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val ang = -2 * PI / len
            val wr = cos(ang)
            val wi = sin(ang)
            var i = 0
            while (i < n) {
                var cr = 1.0
                var ci = 0.0
                for (k in 0 until len / 2) {
                    val a = i + k
                    val b = a + len / 2
                    val vr = re[b] * cr - im[b] * ci
                    val vi = re[b] * ci + im[b] * cr
                    re[b] = re[a] - vr
                    im[b] = im[a] - vi
                    re[a] += vr
                    im[a] += vi
                    val ncr = cr * wr - ci * wi
                    ci = cr * wi + ci * wr
                    cr = ncr
                }
                i += len
            }
            len = len shl 1
        }
    }
}
