package com.example.waterfallpainter

import android.Manifest
import android.app.Activity
import android.content.ContentValues
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10
import kotlin.math.max

class MainActivity : Activity() {
    private var drawMode = false
    private var waterfall = false
    private var bandIdx = 0
    private var seconds = 10
    private var loop = false
    private var track: AudioTrack? = null

    @Volatile
    private var listening = false

    private lateinit var input: EditText
    private lateinit var canvasView: DrawView
    private lateinit var specView: SpecView
    private lateinit var status: TextView
    private lateinit var secLabel: TextView
    private lateinit var btnMode: Button
    private lateinit var btnLayout: Button
    private lateinit var btnBand: Button
    private lateinit var btnClear: Button
    private lateinit var btnLoop: Button
    private lateinit var btnPlay: Button
    private lateinit var btnListen: Button

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun btn(onClick: () -> Unit): Button {
        val b = Button(this)
        b.isAllCaps = false
        b.setOnClickListener { onClick() }
        return b
    }

    private fun half() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    private fun row(vararg v: View): LinearLayout {
        val r = LinearLayout(this)
        r.orientation = LinearLayout.HORIZONTAL
        for (x in v) r.addView(x, half())
        return r
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val col = LinearLayout(this)
        col.orientation = LinearLayout.VERTICAL
        col.setPadding(dp(12), dp(36), dp(12), dp(24))

        input = EditText(this)
        input.hint = "Type your message"
        input.setText("HELLO")
        input.setSingleLine(false)
        input.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                if (!drawMode) refreshSource()
            }
        })

        btnMode = btn { drawMode = !drawMode; refreshSource() }
        btnLayout = btn { waterfall = !waterfall; refreshSource() }
        btnBand = btn { bandIdx = (bandIdx + 1) % Synth.bands.size; refreshLabels() }
        btnClear = btn { canvasView.clear() }
        btnLoop = btn { loop = !loop; refreshLabels() }
        btnPlay = btn { if (track != null) stopPlay() else play() }
        btnListen = btn { if (listening) stopListen() else startListen() }
        val btnSave = btn { save() }
        btnSave.text = "Save WAV"

        canvasView = DrawView(this)
        specView = SpecView(this)

        secLabel = TextView(this)
        val seek = SeekBar(this)
        seek.max = 27
        seek.progress = seconds - 3
        seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                seconds = p + 3
                refreshLabels()
            }

            override fun onStartTrackingTouch(sb: SeekBar?) {}
            override fun onStopTrackingTouch(sb: SeekBar?) {}
        })

        status = TextView(this)
        status.setPadding(0, dp(6), 0, dp(6))
        val hint = TextView(this)
        hint.text = "Hidden band: phone speakers and mics fade above ~18 kHz, so turn the volume up. " +
            "SDR waterfall layout draws time downward with the newest on top, like an SDR display."
        hint.textSize = 11f

        col.addView(input)
        col.addView(row(btnMode, btnLayout))
        col.addView(row(btnBand, btnLoop))
        col.addView(canvasView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(150)))
        col.addView(btnClear)
        col.addView(secLabel)
        col.addView(seek)
        col.addView(row(btnPlay, btnSave))
        col.addView(status)
        col.addView(btnListen)
        col.addView(specView, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(220)))
        col.addView(hint)

        val sv = ScrollView(this)
        sv.addView(col)
        setContentView(sv)
        refreshSource()
    }

    private fun refreshLabels() {
        btnMode.text = "Source: " + if (drawMode) "DRAW" else "TEXT"
        btnLayout.text = "Layout: " + if (waterfall) "SDR WATERFALL" else "SPECTROGRAM"
        btnBand.text = "Band: " + Synth.bands[bandIdx].name
        btnLoop.text = "Loop: " + if (loop) "ON" else "OFF"
        btnPlay.text = if (track != null) "Stop" else "Play"
        btnListen.text = "Listen with mic: " + if (listening) "ON" else "OFF"
        secLabel.text = "Length: $seconds s"
    }

    private fun refreshSource() {
        input.visibility = if (drawMode) View.GONE else View.VISIBLE
        btnClear.visibility = if (drawMode) View.VISIBLE else View.GONE
        if (drawMode) {
            if (waterfall) canvasView.blank(Synth.WF_W, 160) else canvasView.blank(240, Synth.SPEC_H)
        } else {
            val t = input.text.toString().ifBlank { " " }
            canvasView.show(Synth.renderText(t, waterfall), false)
        }
        canvasView.layoutParams.height = dp(if (waterfall) 260 else 150)
        canvasView.requestLayout()
        specView.waterfall = waterfall
        specView.clear()
        refreshLabels()
    }

    // ---------- playback ----------
    private fun play() {
        stopPlay()
        val bmp: Bitmap = canvasView.bmp.copy(Bitmap.Config.ARGB_8888, false)
        val band = Synth.bands[bandIdx]
        val wf = waterfall
        val secs = seconds
        status.text = "Generating..."
        Thread {
            val pcm = Synth.synth(bmp, wf, band, secs)
            runOnUiThread { startTrack(pcm) }
        }.start()
    }

    private fun startTrack(pcm: ShortArray) {
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build()
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(Synth.SR)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build()
            )
            .setBufferSizeInBytes(pcm.size * 2)
            .setTransferMode(AudioTrack.MODE_STATIC)
            .build()
        t.write(pcm, 0, pcm.size)
        if (loop) {
            t.setLoopPoints(0, pcm.size, -1)
        } else {
            t.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
                override fun onMarkerReached(tr: AudioTrack?) {
                    runOnUiThread { stopPlay() }
                }

                override fun onPeriodicNotification(tr: AudioTrack?) {}
            })
            t.notificationMarkerPosition = pcm.size - 1
        }
        track = t
        t.play()
        status.text = "Playing " + Synth.bands[bandIdx].name
        refreshLabels()
    }

    private fun stopPlay() {
        track?.let {
            try {
                it.stop()
            } catch (e: Throwable) {
            }
            it.release()
        }
        track = null
        status.text = ""
        refreshLabels()
    }

    // ---------- save ----------
    private fun save() {
        val bmp: Bitmap = canvasView.bmp.copy(Bitmap.Config.ARGB_8888, false)
        val band = Synth.bands[bandIdx]
        val wf = waterfall
        val secs = seconds
        status.text = "Saving..."
        Thread {
            val msg = try {
                val bytes = Synth.wav(Synth.synth(bmp, wf, band, secs))
                val name = "painter_" + System.currentTimeMillis() + ".wav"
                val v = ContentValues()
                v.put(MediaStore.Downloads.DISPLAY_NAME, name)
                v.put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
                v.put(MediaStore.Downloads.RELATIVE_PATH, "Download/WaterfallPainter")
                val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v)!!
                contentResolver.openOutputStream(uri)!!.use { it.write(bytes) }
                "Saved: Downloads/WaterfallPainter/$name"
            } catch (t: Throwable) {
                "Save failed: " + t.message
            }
            runOnUiThread { status.text = msg }
        }.start()
    }

    // ---------- live mic waterfall ----------
    override fun onRequestPermissionsResult(code: Int, perms: Array<out String>, res: IntArray) {
        if (res.isNotEmpty() && res[0] == PackageManager.PERMISSION_GRANTED) startListen()
    }

    private fun startListen() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 7)
            return
        }
        if (listening) return
        listening = true
        refreshLabels()
        Thread {
            val n = 2048
            val minBuf = AudioRecord.getMinBufferSize(Synth.SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            fun open(src: Int): AudioRecord? = try {
                val r = AudioRecord(src, Synth.SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, n * 8))
                if (r.state == AudioRecord.STATE_INITIALIZED) r else {
                    r.release()
                    null
                }
            } catch (t: Throwable) {
                null
            }

            val rec = open(MediaRecorder.AudioSource.UNPROCESSED) ?: open(MediaRecorder.AudioSource.MIC)
            if (rec == null) {
                listening = false
                runOnUiThread { status.text = "Mic unavailable"; refreshLabels() }
                return@Thread
            }
            rec.startRecording()
            val buf = ShortArray(n)
            val re = DoubleArray(n)
            val im = DoubleArray(n)
            val win = DoubleArray(n) { 0.5 - 0.5 * cos(2 * PI * it / (n - 1)) }
            val half = n / 2
            val binHz = Synth.SR.toDouble() / n
            var noise = 0.0
            var first = true
            while (listening) {
                var got = 0
                while (got < n && listening) {
                    val r = rec.read(buf, got, n - got)
                    if (r <= 0) break
                    got += r
                }
                if (got < n) break
                for (i in 0 until n) {
                    re[i] = buf[i] * win[i] / 32768.0
                    im[i] = 0.0
                }
                Fft.fft(re, im)
                val band = Synth.bands[bandIdx]
                val nb = SpecView.BINS
                val out = DoubleArray(nb)
                for (k in 0 until nb) {
                    val f0 = band.lo + (band.hi - band.lo) * k / nb
                    val f1 = band.lo + (band.hi - band.lo) * (k + 1) / nb
                    val i0 = (f0 / binHz).toInt().coerceIn(0, half - 1)
                    val i1 = max(i0, (f1 / binHz).toInt()).coerceIn(0, half - 1)
                    var m = -200.0
                    for (i in i0..i1) {
                        val d = 10 * log10((re[i] * re[i] + im[i] * im[i]) / n + 1e-12)
                        if (d > m) m = d
                    }
                    out[k] = m
                }
                val med = out.sorted()[nb / 2]
                noise = if (first) med else 0.97 * noise + 0.03 * med
                first = false
                val norm = FloatArray(nb) { ((out[it] - noise) / 30.0).toFloat().coerceIn(0f, 1f) }
                runOnUiThread { specView.push(norm) }
            }
            rec.stop()
            rec.release()
        }.start()
    }

    private fun stopListen() {
        listening = false
        refreshLabels()
    }

    override fun onPause() {
        super.onPause()
        stopPlay()
        stopListen()
    }
}
