package com.example.coverageplanner

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.IBinder
import android.os.Looper
import java.util.concurrent.ConcurrentHashMap

class Member(val id: String, val name: String, val lat: Double, val lon: Double, val tMs: Long, val acc: Float, val rf: Boolean = false)

/** Live team positions over a private, encrypted channel on a public MQTT broker. */
object TeamNet {
    @Volatile var status = "Off"
    @Volatile var running = false
    val members = ConcurrentHashMap<String, Member>()
    @Volatile var listener: (() -> Unit)? = null

    private val brokers = listOf(Pair("broker.hivemq.com", 8883), Pair("broker.emqx.io", 8883), Pair("test.mosquitto.org", 8883))
    private var thread: Thread? = null
    private var client: MqttClient? = null
    @Volatile private var lastLoc: Location? = null
    private var locListener: LocationListener? = null
    private var lm: LocationManager? = null
    @Volatile private var ownTopic = ""

    private fun note(s: String) {
        status = s
        listener?.invoke()
    }

    fun start(ctx: Context, code: String, name: String, myId: String, sec: Int) {
        if (running) return
        running = true
        members.clear()
        val key = TeamCrypto.key(code)
        val topic = TeamCrypto.topic(code)
        ownTopic = "$topic/$myId"
        val l = object : LocationListener {
            override fun onLocationChanged(loc: Location) {
                lastLoc = loc
            }
        }
        locListener = l
        lm = ctx.getSystemService(LocationManager::class.java)
        try {
            lm?.requestLocationUpdates(LocationManager.FUSED_PROVIDER, sec * 1000L, 0f, l, Looper.getMainLooper())
        } catch (t: Throwable) {
            note("No location access: " + t.message)
        }
        thread = Thread {
            var backoff = 5000L
            while (running) {
                var c: MqttClient? = null
                try {
                    note("Connecting...")
                    var host = ""
                    for ((h, p) in brokers) {
                        if (!running) break
                        try {
                            val cc = MqttClient(h, p, true, "cp-" + myId + "-" + (System.currentTimeMillis() % 100000),
                                { t, payload -> onMsg(key, topic, myId, t, payload) }, { })
                            cc.connect(8000)
                            c = cc
                            host = h
                            break
                        } catch (t: Throwable) {
                        }
                    }
                    if (c == null) throw java.io.IOException("no broker reachable")
                    client = c
                    c.subscribe("$topic/#")
                    note("Sharing (connected via $host)")
                    backoff = 5000L
                    var lastPub = 0L
                    while (running && c.connected) {
                        val now = System.currentTimeMillis()
                        val loc = lastLoc
                        if (loc != null && now - lastPub >= sec * 1000L - 500) {
                            val msg = TeamCrypto.pack(name, loc.latitude, loc.longitude, now, loc.accuracy)
                            c.publish(ownTopic, TeamCrypto.encrypt(key, msg), true)
                            lastPub = now
                        }
                        Thread.sleep(1000)
                    }
                } catch (t: Throwable) {
                }
                try { c?.close() } catch (t: Throwable) { }
                if (running) {
                    note("Offline, retrying...")
                    var w = 0L
                    while (running && w < backoff) { Thread.sleep(500); w += 500 }
                    backoff = (backoff * 2).coerceAtMost(60000L)
                }
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun onMsg(key: javax.crypto.spec.SecretKeySpec, topic: String, myId: String, t: String, payload: ByteArray) {
        val id = t.substringAfterLast('/')
        if (id == myId || !t.startsWith("$topic/")) return
        if (payload.isEmpty()) {
            members.remove(id)
        } else {
            val pos = TeamCrypto.decrypt(key, payload)?.let { TeamCrypto.unpack(it) } ?: return
            members[id] = Member(id, pos.name, pos.lat, pos.lon, pos.tMs, pos.acc)
        }
        listener?.invoke()
    }

    fun stop() {
        if (!running) return
        running = false
        try { client?.publish(ownTopic, ByteArray(0), true) } catch (t: Throwable) { }
        try { client?.close() } catch (t: Throwable) { }
        try { locListener?.let { lm?.removeUpdates(it) } } catch (t: Throwable) { }
        client = null
        members.clear()
        status = "Off"
        listener?.invoke()
    }
}

class TeamService : Service() {
    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, flags: Int, startId: Int): Int {
        val st = Store(this)
        if (!st.teamOn || !TeamCrypto.validCode(st.teamCode)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("team", "Team sharing", NotificationManager.IMPORTANCE_LOW))
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, "team")
            .setContentTitle("Sharing your position with your team")
            .setContentText("Tap to open Coverage Planner. Stop it in Tools > Team sharing.")
            .setSmallIcon(android.R.drawable.ic_menu_mylocation)
            .setOngoing(true)
            .setContentIntent(open)
            .build()
        startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
        TeamNet.start(applicationContext, st.teamCode, st.teamName.ifBlank { "Anon" }, st.deviceId, st.teamSec)
        return START_STICKY
    }

    override fun onDestroy() {
        TeamNet.stop()
        super.onDestroy()
    }
}
