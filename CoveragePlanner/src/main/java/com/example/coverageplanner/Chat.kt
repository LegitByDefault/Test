package com.example.coverageplanner

import android.app.AlertDialog
import android.content.Context
import android.widget.EditText
import android.widget.Toast
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

// Nearby (people outside your team) and short messages, over the same public relays as team sharing.
internal object Chat {
    private const val PUBLIC = "COVERAGEPLANNERNEARBY"
    private val brokers = listOf("broker.hivemq.com", "broker.emqx.io", "test.mosquitto.org")
    @Volatile var nearby = false
    @Volatile var app: MainActivity? = null
    val near = ConcurrentHashMap<String, Member>()
    private var thread: Thread? = null
    @Volatile private var client: MqttClient? = null
    private val sender = Executors.newSingleThreadExecutor()

    private fun blocked(c: Context) = c.getSharedPreferences("chat", Context.MODE_PRIVATE).getStringSet("blocked", emptySet())!!
    fun block(c: Context, id: String) {
        val next = blocked(c) + id.removePrefix("near:")
        c.getSharedPreferences("chat", Context.MODE_PRIVATE).edit().putStringSet("blocked", next).apply()
        near.remove(id.removePrefix("near:"))
    }
    fun unblockAll(c: Context) = c.getSharedPreferences("chat", Context.MODE_PRIVATE).edit().remove("blocked").apply()
    private var loaded = false

    fun others(): List<Member> = near.values.filter { !TeamNet.members.containsKey(it.id.removePrefix("near:")) }

    private fun wanted() = nearby || TeamNet.running

    // Runs while there's a team connection or Nearby is on.
    fun sync(a: MainActivity) {
        app = a
        if (!loaded) {
            loaded = true
            val p = a.getSharedPreferences("chat", Context.MODE_PRIVATE)
            if (p.getBoolean("keep", false) && p.getBoolean("on", false)) nearby = true
        }
        if (!wanted() || thread?.isAlive == true) return
        val st = Store(a)
        val me = st.deviceId
        thread = Thread {
            try {
                val pubKey = TeamCrypto.key(PUBLIC)
                val pub = TeamCrypto.topic(PUBLIC)
                val code = st.teamCode
                val team = if (TeamCrypto.validCode(code)) TeamCrypto.topic(code) else null
                val teamKey = team?.let { TeamCrypto.key(code) }
                while (wanted()) {
                    var c: MqttClient? = null
                    for (h in brokers) {
                        try {
                            val next = MqttClient(h, 8883, true, "cpc-" + me + "-" + (System.currentTimeMillis() % 100000), { t, bytes ->
                                when {
                                    nearby && t.startsWith("$pub-p/") -> position(pubKey, me, t.substringAfterLast('/'), bytes)
                                    nearby && t.startsWith("$pub-m/$me/") -> message(pubKey, "near:" + t.substringAfterLast('/'), bytes)
                                    team != null && t.startsWith("$team-m/$me/") -> message(teamKey!!, t.substringAfterLast('/'), bytes)
                                }
                            }, { })
                            next.connect(8000)
                            c = next
                            break
                        } catch (t: Throwable) {
                        }
                    }
                    if (c == null) {
                        Thread.sleep(10000)
                        continue
                    }
                    client = c
                    var listening = false
                    if (team != null) c.subscribe("$team-m/$me/#")
                    var last = 0L
                    while (wanted() && c.connected) {
                        if (nearby && !listening) {
                            c.subscribe("$pub-p/#")
                            c.subscribe("$pub-m/$me/#")
                            listening = true
                        }
                        val loc = app?.lastLoc
                        if (nearby && loc != null && System.currentTimeMillis() - last > 15000) {
                            last = System.currentTimeMillis()
                            val msg = TeamCrypto.pack(st.teamName.ifBlank { "Anon" }, loc.latitude, loc.longitude, last, loc.accuracy)
                            c.publish("$pub-p/$me", TeamCrypto.encrypt(pubKey, msg), false)
                        }
                        if (near.values.removeIf { System.currentTimeMillis() - it.tMs > 120000 }) redraw()
                        Thread.sleep(1000)
                    }
                    try { c.close() } catch (t: Throwable) { }
                    client = null
                }
            } catch (t: Throwable) {
            }
        }.also { it.isDaemon = true; it.start() }
    }

    private fun position(key: javax.crypto.spec.SecretKeySpec, me: String, id: String, bytes: ByteArray) {
        val a = app ?: return
        if (id == me || id in blocked(a)) return
        if (bytes.isEmpty()) near.remove(id)
        else {
            val p = TeamCrypto.decrypt(key, bytes)?.let { TeamCrypto.unpack(it) } ?: return
            near[id] = Member("near:$id", p.name.take(20), p.lat, p.lon, p.tMs, p.acc)
        }
        redraw()
    }

    private fun redraw() {
        val a = app ?: return
        a.runOnUiThread { a.map.members = TeamNet.members.values.toList() + a.rfMembers.values.toList() + others() }
    }

    private fun message(key: javax.crypto.spec.SecretKeySpec, from: String, bytes: ByteArray) {
        val a = app ?: return
        if (from.removePrefix("near:") in blocked(a)) return
        val o = JSONObject(String(TeamCrypto.decrypt(key, bytes) ?: return))
        val name = o.optString("n", "Someone").take(20)
        a.runOnUiThread {
            if (a.isFinishing) return@runOnUiThread
            AlertDialog.Builder(a)
                .setTitle("Message from $name" + if (from.startsWith("near:")) " (not on your team)" else "")
                .setMessage(o.optString("m").take(300))
                .setPositiveButton("Reply") { _, _ -> a.writeMessage(from, name) }
                .setNeutralButton("Block") { _, _ -> block(a, from) }
                .setNegativeButton("Close", null)
                .show()
        }
    }

    fun send(a: MainActivity, to: String, text: String) {
        sync(a)
        sender.execute {
            val st = Store(a)
            val near = to.startsWith("near:")
            val code = if (near) PUBLIC else st.teamCode
            var ok = false
            try {
                var waited = 0
                while (client?.connected != true && waited < 10000) {
                    Thread.sleep(500)
                    waited += 500
                }
                val body = JSONObject().put("n", st.teamName.ifBlank { "Anon" }).put("m", text).toString().toByteArray()
                client!!.publish(TeamCrypto.topic(code) + "-m/" + to.removePrefix("near:") + "/" + st.deviceId, TeamCrypto.encrypt(TeamCrypto.key(code), body), false)
                ok = true
            } catch (t: Throwable) {
            }
            a.runOnUiThread { Toast.makeText(a, if (ok) "Sent. They only get it if their app is open." else "Not sent. Check your signal and sharing.", Toast.LENGTH_LONG).show() }
        }
    }

    fun stopNearby() {
        nearby = false
        val c = client
        val a = app
        if (c != null && a != null) sender.execute {
            try { c.publish(TeamCrypto.topic(PUBLIC) + "-p/" + Store(a).deviceId, ByteArray(0), false) } catch (t: Throwable) { }
        }
        near.clear()
        redraw()
    }
}

internal fun MainActivity.writeMessage(to: String, name: String) {
    val e = EditText(this)
    e.hint = "Message"
    dialog("To $name", e, "Send", {
        val text = e.text.toString().trim()
        if (text.isNotEmpty()) Chat.send(this, to, text.take(300))
    }, "Cancel")
}

internal fun MainActivity.showNearby() {
    if (testLoc) {
        Toast.makeText(this, "Nearby is off in TEST LOC", Toast.LENGTH_SHORT).show()
        return
    }
    val c = vbox()
    lateinit var d: AlertDialog
    c.addView(label(if (Chat.nearby) "Nearby is ON. Anyone using this app can see exactly where you are."
        else "Turning Nearby on lets strangers who use this app see exactly where you are and message you. It starts off each time unless you tick Remember."))
    c.addView(button(if (Chat.nearby) "Turn Nearby OFF" else "Turn Nearby ON") {
        d.dismiss()
        getSharedPreferences("chat", Context.MODE_PRIVATE).edit().putBoolean("on", !Chat.nearby).apply()
        if (Chat.nearby) Chat.stopNearby() else {
            Chat.nearby = true
            Chat.sync(this)
            locate { }
        }
        showNearby()
    })
    val prefs = getSharedPreferences("chat", Context.MODE_PRIVATE)
    val keep = android.widget.CheckBox(this)
    keep.text = "Remember my choice next time"
    keep.isChecked = prefs.getBoolean("keep", false)
    keep.setOnCheckedChangeListener { _, v -> prefs.edit().putBoolean("keep", v).putBoolean("on", Chat.nearby).apply() }
    c.addView(keep)
    val people = TeamNet.members.values.toList() + Chat.others()
    for (m in people.sortedBy { it.name.lowercase() }) c.addView(button("Message " + m.name + if (m.id.startsWith("near:")) " (nearby)" else "") { d.dismiss(); writeMessage(m.id, m.name) })
    c.addView(button("Unblock everyone") { Chat.unblockAll(this) })
    d = dialog("Nearby and messages", c, "Close")
}
