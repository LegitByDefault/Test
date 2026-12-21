package com.example.coverageplanner

import android.Manifest
import android.app.AlertDialog
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.Toast
import kotlin.math.max

private val SVC = listOf("GMRS (462 MHz channels only)", "MURS", "2 m amateur")
private val SVC_RULE = listOf(
    "GMRS: handhelds may send position data. Each burst must be 1 second or less and no more than one every 30 seconds. 462 MHz channels only, never the 467 MHz main channels. Plain data only. Your radio's VOX hang time can keep it transmitting longer than 1 second, so for automatic beacons use a PTT cable, or send by hand with the PTT button. See Radio rules.",
    "MURS: no license needed. The rules allow data. 2 W limit.",
    "2 m amateur: you need an amateur license and must use your call sign. Keep beacons off 146.52. Nothing is encrypted."
)

private fun MainActivity.freshLoc(): android.location.Location? {
    val l = lastLoc ?: return null
    return if (System.currentTimeMillis() - l.time < 150000) l else null
}

private fun MainActivity.ready(): Boolean {
    if (Beacon.clean(store.beaconName).isEmpty()) {
        Toast.makeText(this, "Enter the name or call sign to send first", Toast.LENGTH_LONG).show()
        return false
    }
    if (store.beaconSvc == 2 && !store.hamOk) {
        Toast.makeText(this, "Amateur use needs your license confirmation", Toast.LENGTH_LONG).show()
        return false
    }
    if (checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
        locate { }
        Toast.makeText(this, "Allow location, then try again", Toast.LENGTH_LONG).show()
        return false
    }
    startLocUpdates()
    if (freshLoc() == null) {
        locate { }
        Toast.makeText(this, "Getting a GPS fix. Try again in a few seconds.", Toast.LENGTH_LONG).show()
        return false
    }
    return true
}

private fun MainActivity.play(pcm: ShortArray, done: () -> Unit) {
    val t = AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT).setSampleRate(Afsk.SR).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
        .setBufferSizeInBytes(pcm.size * 2)
        .setTransferMode(AudioTrack.MODE_STATIC)
        .build()
    t.write(pcm, 0, pcm.size)
    t.setPlaybackPositionUpdateListener(object : AudioTrack.OnPlaybackPositionUpdateListener {
        override fun onMarkerReached(tr: AudioTrack?) {
            runOnUiThread { done() }
            try { t.release() } catch (e: Throwable) { }
        }

        override fun onPeriodicNotification(tr: AudioTrack?) {}
    })
    t.notificationMarkerPosition = pcm.size - 1
    t.play()
}

private fun MainActivity.burstNow(): ShortArray? {
    val l = freshLoc() ?: return null
    return Afsk.burst(Beacon.encode(store.beaconName, l.latitude, l.longitude), 120)
}

internal fun MainActivity.sendOnce(countdown: Boolean) {
    if (!ready()) return
    if (!countdown) {
        burstNow()?.let { play(it) { } }
        return
    }
    var n = 3
    lateinit var tick: Runnable
    tick = Runnable {
        if (n > 0) {
            status.text = "Press and HOLD the radio's PTT now. Sending in $n..."
            n--
            ui.postDelayed(tick, 1000)
        } else {
            val pcm = burstNow()
            if (pcm == null) {
                status.text = "No GPS fix yet."
            } else {
                status.text = "Sending..."
                play(pcm) { status.text = "Sent. Release PTT." }
            }
        }
    }
    tick.run()
}

internal fun MainActivity.startAuto() {
    if (!ready()) return
    beaconAuto = true
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    val sec = max(store.beaconSec, 30)
    lateinit var loop: Runnable
    loop = Runnable {
        if (!beaconAuto) return@Runnable
        burstNow()?.let { play(it) { } }
        status.text = "Auto beacon on: sent ${java.text.SimpleDateFormat("h:mm:ss a", java.util.Locale.US).format(java.util.Date())}, next in $sec s."
        ui.postDelayed(loop, sec * 1000L)
    }
    loop.run()
}

internal fun MainActivity.startRfListen() {
    if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
        requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), 9)
        return
    }
    if (rfListening) return
    rfListening = true
    window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    status.text = "Listening for position beacons. Hold the phone's microphone next to the radio's speaker."
    val own = Beacon.clean(store.beaconName)
    Thread {
        val minBuf = AudioRecord.getMinBufferSize(Afsk.SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        fun open(src: Int): AudioRecord? = try {
            val r = AudioRecord(src, Afsk.SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, max(minBuf, 16384))
            if (r.state == AudioRecord.STATE_INITIALIZED) r else { r.release(); null }
        } catch (t: Throwable) { null }
        val rec = open(MediaRecorder.AudioSource.UNPROCESSED) ?: open(MediaRecorder.AudioSource.MIC)
        if (rec == null) {
            rfListening = false
            say("Microphone unavailable")
            return@Thread
        }
        val dm = AfskDemod { f ->
            val p = Beacon.decode(f)
            if (p != null && p.name != own) {
                rfMembers["rf-" + p.name] = Member("rf-" + p.name, p.name, p.lat, p.lon, System.currentTimeMillis(), 0f, true)
                runOnUiThread {
                    pushMembers()
                    status.text = "Heard ${p.name} at ${Coords.format(p.lat, p.lon, store.coordFmt)}"
                }
            }
        }
        rec.startRecording()
        val buf = ShortArray(2048)
        while (rfListening) {
            val n = rec.read(buf, 0, buf.size)
            if (n <= 0) break
            dm.feed(buf, n)
        }
        rec.stop()
        rec.release()
    }.start()
}

internal fun MainActivity.stopRadio() {
    beaconAuto = false
    rfListening = false
    ui.removeCallbacksAndMessages(null)
    window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
}

internal fun MainActivity.showBeacon() {
    val c = vbox()
    lateinit var d: AlertDialog
    c.addView(label("Share your position over the radio. Your phone makes a short burst of tones (about a third of a second) that a teammate's phone decodes from their radio's speaker. Nothing is encrypted. Works while this app is open with the screen on."))
    val rule = label(SVC_RULE[store.beaconSvc], 12f)
    val bSvc = button("") {}
    val ham = CheckBox(this)
    ham.text = "I hold an amateur license and this is my call sign"
    ham.isChecked = store.hamOk
    ham.setOnCheckedChangeListener { _, v -> store.hamOk = v }
    val bInt = button("") {}
    val intervals = intArrayOf(30, 60, 120, 300)
    fun upd() {
        bSvc.text = "Radio service: ${SVC[store.beaconSvc]}  (tap to change)"
        rule.text = SVC_RULE[store.beaconSvc]
        ham.visibility = if (store.beaconSvc == 2) android.view.View.VISIBLE else android.view.View.GONE
        bInt.text = "Auto beacon every ${max(store.beaconSec, 30)} s  (tap to change; 30 s is the shortest)"
    }
    bSvc.setOnClickListener { store.beaconSvc = (store.beaconSvc + 1) % SVC.size; upd() }
    bInt.setOnClickListener {
        val i = intervals.indexOf(store.beaconSec)
        store.beaconSec = intervals[(i + 1) % intervals.size]
        upd()
    }
    upd()
    val name = input("Name or call sign (letters and numbers, up to 8)", store.beaconName, 0)
    c.addView(bSvc)
    c.addView(rule)
    c.addView(ham)
    c.addView(label("Name or call sign sent with each beacon"))
    c.addView(name)
    c.addView(bInt)
    c.addView(button("Send my position once (you hold the radio's PTT)") {
        store.beaconName = Beacon.clean(name.text.toString())
        d.dismiss()
        sendOnce(true)
    })
    c.addView(button(if (beaconAuto) "Stop auto beacon" else "Start auto beacon (needs VOX or a PTT cable)") {
        store.beaconName = Beacon.clean(name.text.toString())
        d.dismiss()
        if (beaconAuto) {
            beaconAuto = false
            ui.removeCallbacksAndMessages(null)
            status.text = "Auto beacon stopped."
        } else startAuto()
    })
    c.addView(button(if (rfListening) "Stop listening" else "Listen for beacons from teammates") {
        store.beaconName = Beacon.clean(name.text.toString())
        d.dismiss()
        if (rfListening) {
            rfListening = false
            status.text = "Stopped listening."
        } else startRfListen()
    })
    c.addView(button("Radio rules in detail") { d.dismiss(); showRules() })
    c.addView(label("Connecting phone and radio: the simple way is acoustic. To send, hold the phone's speaker next to the radio's microphone (volume about half). To listen, hold the phone's microphone next to the radio's speaker. A cable works better if you have one. Turn the radio's squelch on, and expect the sender's position to show on your map as a name with a radio symbol."))
    d = dialog("Position sharing over radio", c, "Close")
}
