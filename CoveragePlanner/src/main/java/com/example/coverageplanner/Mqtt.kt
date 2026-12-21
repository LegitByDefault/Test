package com.example.coverageplanner

import java.io.DataInputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/** Minimal MQTT 3.1.1 client: connect, subscribe, publish (QoS 0), keep-alive. No external libraries. */
class MqttClient(
    private val host: String,
    private val port: Int,
    private val tls: Boolean,
    private val clientId: String,
    private val onMessage: (String, ByteArray) -> Unit,
    private val onClosed: () -> Unit
) {
    @Volatile
    private var sock: Socket? = null
    private var out: OutputStream? = null
    @Volatile
    var connected = false
        private set
    @Volatile
    private var closing = false
    private var reader: Thread? = null
    private var pinger: Thread? = null
    private var packetId = 1

    private fun utf(s: String): ByteArray {
        val b = s.toByteArray()
        return byteArrayOf((b.size shr 8).toByte(), b.size.toByte()) + b
    }

    private fun remLen(n: Int): ByteArray {
        var x = n
        val o = java.io.ByteArrayOutputStream()
        do {
            var d = x % 128
            x /= 128
            if (x > 0) d = d or 128
            o.write(d)
        } while (x > 0)
        return o.toByteArray()
    }

    @Synchronized
    private fun send(first: Int, body: ByteArray) {
        val o = out ?: throw java.io.IOException("not connected")
        o.write(byteArrayOf(first.toByte()) + remLen(body.size) + body)
        o.flush()
    }

    private fun readRemLen(i: InputStream): Int {
        var mult = 1
        var v = 0
        while (true) {
            val b = i.read()
            if (b < 0) throw java.io.IOException("closed")
            v += (b and 127) * mult
            if (b and 128 == 0) break
            mult *= 128
            if (mult > 128 * 128 * 128 * 128) throw java.io.IOException("bad length")
        }
        return v
    }

    /** Blocks until the broker accepts the connection. Throws on failure. */
    fun connect(timeoutMs: Int = 10000) {
        val raw = Socket()
        raw.connect(InetSocketAddress(host, port), timeoutMs)
        raw.soTimeout = timeoutMs
        val s: Socket = if (tls) (SSLSocketFactory.getDefault() as SSLSocketFactory).createSocket(raw, host, port, true) else raw
        sock = s
        if (tls) {
            (s as SSLSocket).startHandshake()
            if (!HttpsURLConnection.getDefaultHostnameVerifier().verify(host, s.session)) throw java.io.IOException("TLS name mismatch")
        }
        out = s.getOutputStream()
        val vh = utf("MQTT") + byteArrayOf(4, 0x02, 0, 60)
        send(0x10, vh + utf(clientId))
        val inp = DataInputStream(s.getInputStream())
        val t = inp.read()
        if (t != 0x20) throw java.io.IOException("no CONNACK")
        val len = readRemLen(inp)
        val ack = ByteArray(len)
        inp.readFully(ack)
        if (len < 2 || ack[1].toInt() != 0) throw java.io.IOException("refused (code ${if (len >= 2) ack[1].toInt() else -1})")
        s.soTimeout = 0
        connected = true
        reader = Thread {
            try {
                while (!closing) {
                    val h = inp.read()
                    if (h < 0) break
                    val l = readRemLen(inp)
                    val body = ByteArray(l)
                    inp.readFully(body)
                    if (h shr 4 == 3) {
                        val tl = ((body[0].toInt() and 255) shl 8) or (body[1].toInt() and 255)
                        val topic = String(body, 2, tl)
                        var off = 2 + tl
                        if ((h shr 1) and 3 > 0) off += 2
                        onMessage(topic, body.copyOfRange(off, body.size))
                    }
                }
            } catch (t: Throwable) {
            }
            connected = false
            if (!closing) onClosed()
        }.also { it.isDaemon = true; it.start() }
        pinger = Thread {
            try {
                while (!closing) {
                    Thread.sleep(25000)
                    if (!closing) send(0xC0, ByteArray(0))
                }
            } catch (t: Throwable) {
            }
        }.also { it.isDaemon = true; it.start() }
    }

    fun subscribe(filter: String) {
        val id = packetId++
        send(0x82, byteArrayOf((id shr 8).toByte(), id.toByte()) + utf(filter) + byteArrayOf(0))
    }

    fun publish(topic: String, payload: ByteArray, retain: Boolean) {
        send(if (retain) 0x31 else 0x30, utf(topic) + payload)
    }

    fun close() {
        closing = true
        connected = false
        try {
            send(0xE0, ByteArray(0))
        } catch (t: Throwable) {
        }
        try {
            sock?.close()
        } catch (t: Throwable) {
        }
    }
}
