package com.example.radioprobe

import android.app.Activity
import android.bluetooth.BluetoothManager
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanSettings
import android.location.GnssMeasurementsEvent
import android.location.LocationManager
import android.net.TrafficStats
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.telephony.CellIdentityLte
import android.telephony.CellIdentityNr
import android.telephony.CellInfo
import android.telephony.TelephonyManager
import android.util.TypedValue
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.bluetooth.le.ScanResult as BleResult

/** Read-only monitor. Feeds the waterfalls from public Android APIs only. */
class Monitor(private val act: Activity) {
    private val ui = Handler(Looper.getMainLooper())
    private val exec = act.mainExecutor
    private val wm = act.applicationContext.getSystemService(WifiManager::class.java)
    private val tm = act.getSystemService(TelephonyManager::class.java)
    private val lm = act.getSystemService(LocationManager::class.java)
    private var running = false

    private val wifiCols = 90
    private val cellCols = 12
    private val gnssCols = 235
    private val bleCols = 24

    private val wifiWf = WaterfallView(act, "WI-FI  RX: nearby APs", wifiCols, -100f, -30f)
    private val cellWf = WaterfallView(act, "CELL  RX: RSRP by cell", cellCols, -140f, -60f)
    private val gnssWf = WaterfallView(act, "GNSS  RX: 1176 / 1575 / 1602 MHz", gnssCols, 10f, 50f)
    private val bleWf = WaterfallView(act, "BLUETOOTH LE  RX: RSSI", bleCols, -100f, -40f)
    private val tx = TxScope(act)

    val view = LinearLayout(act)
    private val scroll = ScrollView(act)

    private fun dp(v: Int) = (v * act.resources.displayMetrics.density).toInt()

    private fun header(s: String): TextView {
        val t = TextView(act)
        t.text = s
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
        t.setPadding(dp(4), dp(10), 0, dp(2))
        return t
    }

    init {
        val col = LinearLayout(act)
        col.orientation = LinearLayout.VERTICAL
        col.addView(header("INCOMING (what the phone hears)"))
        for (w in listOf(wifiWf, cellWf, gnssWf, bleWf)) {
            col.addView(w, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(170)).also { it.bottomMargin = dp(6) })
        }
        col.addView(header("TRANSMIT (proxy: data rate, not RF power)"))
        col.addView(tx, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(120)))
        scroll.addView(col)
        view.orientation = LinearLayout.VERTICAL
        view.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        view.addView(LegendView(act), LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(78)))

        wifiWf.ticks = listOf(0.0f to "2.4G", 23f / 90 to "5G ch36", 55f / 90 to "ch100", 79f / 90 to "ch149")
        gnssWf.ticks = listOf((1176.45f - 1150f) / 470f to "L5", (1575.42f - 1150f) / 470f to "L1", (1602f - 1150f) / 470f to "G1")
    }

    // ---------- Wi-Fi ----------
    private var lastWifiTs = 0L
    private var lastWifiRow: FloatArray? = null
    private var lastWifiAt = SystemClock.elapsedRealtime()
    private var wifiN = 0
    private val wifiTick = object : Runnable {
        override fun run() {
            if (!running) return
            if (!gnssReg && lm.isLocationEnabled) startGnss()
            if (!lm.isLocationEnabled) {
                wifiWf.status = "turn Location on"
                ui.postDelayed(this, 3000)
                return
            }
            try {
                if (wifiN % 8 == 0) wm.startScan()
                wifiN++
                val res = wm.scanResults
                val newest = res.maxOfOrNull { it.timestamp } ?: 0L
                val now = SystemClock.elapsedRealtime()
                if (res.isNotEmpty() && newest != lastWifiTs) {
                    lastWifiTs = newest
                    lastWifiRow = wifiRow(res)
                    lastWifiAt = now
                }
                lastWifiRow?.let { wifiWf.push(it) }
                wifiWf.status = "${res.size} APs, scan ${(now - lastWifiAt) / 1000}s old"
            } catch (t: Throwable) {
                wifiWf.status = "no access"
            }
            ui.postDelayed(this, 3000)
        }
    }

    private fun wifiRow(res: List<ScanResult>): FloatArray {
        val row = FloatArray(wifiCols) { Float.NaN }
        val widths = intArrayOf(20, 40, 80, 160, 160)
        for (r in res) {
            val w = widths.getOrElse(r.channelWidth) { 20 }
            val center = if (r.channelWidth > 0 && r.centerFreq0 > 0) r.centerFreq0 else r.frequency
            val lowF = center - w / 2
            val highF = center + w / 2
            for (i in 0 until wifiCols) {
                val f = if (i < 20) 2402.5f + i * 5 else 5155f + (i - 20) * 10
                if (f >= lowF && f <= highF) {
                    val v = r.level.toFloat()
                    if (row[i].isNaN() || v > row[i]) row[i] = v
                }
            }
        }
        return row
    }

    // ---------- Cellular ----------
    private val cellKeys = ArrayList<String>()
    private val cellLabels = ArrayList<String>()
    private val cellTick = object : Runnable {
        override fun run() {
            if (!running) return
            if (!lm.isLocationEnabled) {
                cellWf.status = "turn Location on"
                ui.postDelayed(this, 3000)
                return
            }
            try {
                tm.requestCellInfoUpdate(exec, object : TelephonyManager.CellInfoCallback() {
                    override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                        cellRow(cellInfo)
                    }

                    override fun onError(errorCode: Int, detail: Throwable?) {
                        cellWf.status = "err $errorCode"
                    }
                })
            } catch (t: Throwable) {
                cellWf.status = "no access"
            }
            ui.postDelayed(this, 3000)
        }
    }

    private val lteBands = arrayOf(
        intArrayOf(0, 599, 1), intArrayOf(600, 1199, 2), intArrayOf(1200, 1949, 3), intArrayOf(1950, 2399, 4),
        intArrayOf(2400, 2649, 5), intArrayOf(2750, 3449, 7), intArrayOf(3450, 3799, 8), intArrayOf(5010, 5179, 12),
        intArrayOf(5180, 5279, 13), intArrayOf(5280, 5379, 14), intArrayOf(5730, 5849, 17), intArrayOf(5850, 5999, 18),
        intArrayOf(6000, 6149, 19), intArrayOf(6150, 6449, 20), intArrayOf(8040, 8689, 25), intArrayOf(8690, 9039, 26),
        intArrayOf(9210, 9659, 28), intArrayOf(9770, 9869, 30), intArrayOf(38650, 39649, 40), intArrayOf(39650, 41589, 41),
        intArrayOf(46790, 54539, 46), intArrayOf(55240, 56739, 48), intArrayOf(66436, 67335, 66), intArrayOf(68586, 68935, 71)
    )

    private fun lteBand(earfcn: Int, reported: Int?): String =
        (lteBands.firstOrNull { earfcn in it[0]..it[1] }?.get(2) ?: reported)?.toString() ?: "?"

    private fun cellRow(list: List<CellInfo>) {
        val row = FloatArray(cellCols) { Float.NaN }
        for (c in list) {
            val id = c.cellIdentity
            val key: String
            val label: String
            when (id) {
                is CellIdentityLte -> {
                    val b = lteBand(id.earfcn, id.bands.firstOrNull())
                    key = "L$b/${id.earfcn}/${id.pci}"
                    label = "$b:${id.pci}"
                }
                is CellIdentityNr -> {
                    val b = id.bands.firstOrNull()?.toString() ?: "?"
                    key = "N$b/${id.nrarfcn}/${id.pci}"
                    label = "n$b:${id.pci}"
                }
                else -> {
                    key = id.javaClass.simpleName
                    label = key.removePrefix("CellIdentity").take(4)
                }
            }
            var idx = cellKeys.indexOf(key)
            if (idx < 0 && cellKeys.size < cellCols) {
                cellKeys.add(key)
                cellLabels.add(label)
                idx = cellKeys.size - 1
            }
            if (idx >= 0) {
                val d = c.cellSignalStrength.dbm
                if (d != Int.MAX_VALUE) row[idx] = d.toFloat()
            }
        }
        cellWf.ticks = cellLabels.mapIndexed { i, s -> (i + 0.5f) / cellCols to s }
        cellWf.status = "${list.size} cells"
        cellWf.push(row)
    }

    // ---------- GNSS ----------
    private val gnssCb = object : GnssMeasurementsEvent.Callback() {
        override fun onGnssMeasurementsReceived(e: GnssMeasurementsEvent) {
            val row = FloatArray(gnssCols) { Float.NaN }
            var n = 0
            for (m in e.measurements) {
                val mhz: Float = if (m.hasCarrierFrequencyHz()) {
                    m.carrierFrequencyHz / 1e6f
                } else when (m.constellationType) {
                    3 -> 1602f
                    5 -> 1561.098f
                    else -> 1575.42f
                }
                val center = ((mhz - 1150f) / 2f).toInt()
                val v = m.cn0DbHz.toFloat()
                for (d in -1..1) {
                    val i = center + d
                    if (i in 0 until gnssCols && (row[i].isNaN() || v > row[i])) row[i] = v
                }
                n++
            }
            gnssWf.status = "$n signals"
            gnssWf.push(row)
        }
    }

    private var gnssReg = false

    private fun startGnss() {
        if (!lm.isLocationEnabled) {
            gnssWf.status = "turn Location on"
            return
        }
        try {
            gnssReg = lm.registerGnssMeasurementsCallback(exec, gnssCb)
            gnssWf.status = if (gnssReg) "waiting for fix" else "refused"
        } catch (t: Throwable) {
            gnssWf.status = "no access"
        }
    }

    // ---------- Bluetooth LE ----------
    private class Seen(var rssi: Int, var t: Long, val col: Int)

    private val bleSeen = HashMap<String, Seen>()
    private var bleScanner: android.bluetooth.le.BluetoothLeScanner? = null
    private val bleCb = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: BleResult?) {
            val r = result ?: return
            val addr = r.device.address
            val now = SystemClock.elapsedRealtime()
            val s = bleSeen[addr]
            if (s != null) {
                s.rssi = r.rssi
                s.t = now
                return
            }
            var col = bleSeen.size
            if (col >= bleCols) {
                val oldest = bleSeen.entries.minByOrNull { it.value.t } ?: return
                if (now - oldest.value.t < 5000) return
                col = oldest.value.col
                bleSeen.remove(oldest.key)
            }
            bleSeen[addr] = Seen(r.rssi, now, col)
        }
    }

    private val bleTick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.elapsedRealtime()
            val row = FloatArray(bleCols) { Float.NaN }
            var n = 0
            for (s in bleSeen.values) {
                if (now - s.t < 4000) {
                    row[s.col] = s.rssi.toFloat()
                    n++
                }
            }
            if (bleScanner != null) {
                bleWf.status = "$n devices"
                bleWf.push(row)
            } else {
                startBle()
            }
            ui.postDelayed(this, 1000)
        }
    }

    private fun startBle() {
        try {
            val ad = act.getSystemService(BluetoothManager::class.java)?.adapter
            if (ad == null || !ad.isEnabled) {
                bleWf.status = "Bluetooth off"
                return
            }
            bleScanner = ad.bluetoothLeScanner
            bleScanner?.startScan(null, ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), bleCb)
        } catch (t: Throwable) {
            bleWf.status = "no access"
            bleScanner = null
        }
    }

    // ---------- Transmit proxy ----------
    private var lastMobile = 0L
    private var lastTotal = 0L
    private var lastT = 0L
    private val txTick = object : Runnable {
        override fun run() {
            if (!running) return
            val now = SystemClock.elapsedRealtime()
            val m = maxOf(0L, TrafficStats.getMobileTxBytes())
            val t = maxOf(0L, TrafficStats.getTotalTxBytes())
            if (lastT != 0L) {
                val dt = (now - lastT) / 1000f
                val cell = maxOf(0f, (m - lastMobile) / 1024f / dt)
                val wifi = maxOf(0f, ((t - m) - (lastTotal - lastMobile)) / 1024f / dt)
                tx.push(cell, wifi)
            }
            lastMobile = m
            lastTotal = t
            lastT = now
            try {
                @Suppress("DEPRECATION")
                tx.status = "Wi-Fi link TX ${wm.connectionInfo.txLinkSpeedMbps} Mbps"
            } catch (e: Throwable) {
            }
            ui.postDelayed(this, 1000)
        }
    }

    fun start() {
        if (running) return
        running = true
        lastT = 0L
        ui.post(wifiTick)
        ui.post(cellTick)
        ui.post(txTick)
        ui.post(bleTick)
        startGnss()
        startBle()
    }

    fun stop() {
        if (!running) return
        running = false
        ui.removeCallbacksAndMessages(null)
        try {
            lm.unregisterGnssMeasurementsCallback(gnssCb)
        } catch (t: Throwable) {
        }
        gnssReg = false
        try {
            bleScanner?.stopScan(bleCb)
        } catch (t: Throwable) {
        }
        bleScanner = null
    }
}
