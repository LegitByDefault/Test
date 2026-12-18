package com.example.radioprobe

import android.Manifest
import android.app.Activity
import android.bluetooth.BluetoothManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.hardware.ConsumerIrManager
import android.location.LocationManager
import android.net.ConnectivityManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Bundle
import android.telephony.CarrierConfigManager
import android.telephony.CellInfo
import android.telephony.SubscriptionManager
import android.telephony.TelephonyManager
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.net.NetworkInterface
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

private fun fmt(v: Any?): String = when (v) {
    is IntArray -> v.joinToString(",", "[", "]")
    is LongArray -> v.joinToString(",", "[", "]")
    is BooleanArray -> v.joinToString(",", "[", "]")
    is Array<*> -> v.joinToString(",", "[", "]")
    else -> v.toString()
}

class MainActivity : Activity() {
    private lateinit var out: TextView
    private lateinit var reportScroll: ScrollView
    private lateinit var monitor: Monitor
    private var monitorOn = false
    private var pendingMonitor = false

    private val wanted = arrayOf(
        Manifest.permission.READ_PHONE_STATE,
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION,
        Manifest.permission.BLUETOOTH_CONNECT,
        Manifest.permission.BLUETOOTH_SCAN
    )

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun half() = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val root = LinearLayout(this)
        root.orientation = LinearLayout.VERTICAL
        root.setPadding(dp(12), dp(40), dp(12), dp(12))

        val bar = LinearLayout(this)
        bar.orientation = LinearLayout.HORIZONTAL
        val run = Button(this)
        run.text = "Probe"
        run.setOnClickListener { pendingMonitor = false; showReport(); start() }
        val copy = Button(this)
        copy.text = "Copy"
        copy.setOnClickListener { copyReport() }
        val mon = Button(this)
        mon.text = "Monitor"
        mon.setOnClickListener {
            if (monitorOn) showReport() else { pendingMonitor = true; start() }
        }
        bar.addView(run, half())
        bar.addView(copy, half())
        bar.addView(mon, half())

        out = TextView(this)
        out.typeface = Typeface.MONOSPACE
        out.textSize = 10f
        out.setTextIsSelectable(true)
        out.text = "Probe: runs the capability test, then tap Copy.\nMonitor: live waterfall displays."

        reportScroll = ScrollView(this)
        reportScroll.addView(out)
        monitor = Monitor(this)
        monitor.view.visibility = View.GONE
        root.addView(bar)
        root.addView(reportScroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        root.addView(monitor.view, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))
        setContentView(root)
    }

    private fun showReport() {
        monitor.stop()
        monitorOn = false
        monitor.view.visibility = View.GONE
        reportScroll.visibility = View.VISIBLE
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun showMonitor() {
        reportScroll.visibility = View.GONE
        monitor.view.visibility = View.VISIBLE
        monitorOn = true
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        monitor.start()
    }

    override fun onPause() {
        super.onPause()
        monitor.stop()
    }

    override fun onResume() {
        super.onResume()
        if (monitorOn) monitor.start()
    }

    private fun start() {
        val missing = wanted.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isEmpty()) go() else requestPermissions(missing.toTypedArray(), 1)
    }

    override fun onRequestPermissionsResult(
        requestCode: Int, permissions: Array<out String>, grantResults: IntArray
    ) {
        go()
    }

    private fun go() {
        if (pendingMonitor) showMonitor() else runProbe()
    }

    private fun runProbe() {
        out.text = "Running... (up to ~10 s)"
        Thread {
            val r = try {
                buildReport()
            } catch (t: Throwable) {
                "FATAL: $t"
            }
            runOnUiThread { out.text = r }
        }.start()
    }

    private fun copyReport() {
        val cm = getSystemService(ClipboardManager::class.java)
        cm.setPrimaryClip(ClipData.newPlainText("report", out.text))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    }

    @Suppress("DEPRECATION", "HardwareIds", "MissingPermission")
    private fun buildReport(): String {
        val sb = StringBuilder()

        fun line(s: String) {
            sb.append(s).append('\n')
        }

        fun sec(name: String, f: () -> Unit) {
            sb.append("\n## ").append(name).append('\n')
            try {
                f()
            } catch (t: Throwable) {
                sb.append("!! section failed: ").append(t.cause ?: t).append('\n')
            }
        }

        fun probe(label: String, f: () -> Any?) {
            val v = try {
                fmt(f())
            } catch (t: Throwable) {
                "ERR " + (t.cause ?: t).javaClass.simpleName
            }
            line("$label = $v")
        }

        fun access(label: String, f: () -> Any?) {
            val v = try {
                f()
                "ACCESSIBLE"
            } catch (t: Throwable) {
                "DENIED(" + (t.cause ?: t).javaClass.simpleName + ")"
            }
            line("$label: $v")
        }

        fun callAll(obj: Any?, names: List<String>) {
            if (obj == null) {
                line("(service not available)")
                return
            }
            for (n in names) probe(n) { obj.javaClass.getMethod(n).invoke(obj) }
        }

        line("RADIO PROBE REPORT v2")
        line("time=" + java.util.Date())
        for (p in wanted) {
            line(p.substringAfterLast('.') + "=" + (checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED))
        }

        sec("DEVICE") {
            line("manufacturer=${Build.MANUFACTURER} brand=${Build.BRAND} model=${Build.MODEL}")
            line("device=${Build.DEVICE} product=${Build.PRODUCT} board=${Build.BOARD} hardware=${Build.HARDWARE}")
            line("android=${Build.VERSION.RELEASE} sdk=${Build.VERSION.SDK_INT} patch=${Build.VERSION.SECURITY_PATCH}")
            line("tags=${Build.TAGS} type=${Build.TYPE}")
            line("fingerprint=${Build.FINGERPRINT}")
            line("abis=${Build.SUPPORTED_ABIS.joinToString(",")}")
            probe("radioVersion") { Build.getRadioVersion() }
            probe("socManufacturer") { Build.SOC_MANUFACTURER }
            probe("socModel") { Build.SOC_MODEL }
        }

        sec("SYSTEM PROPERTIES (radio-related)") {
            val proc = Runtime.getRuntime().exec(arrayOf("getprop"))
            val txt = proc.inputStream.bufferedReader().readText()
            val keys = listOf(
                "radio", "gsm.", "baseband", "telephony", ".ril", "ril.", "modem", "rild",
                ".ims", "ims.", "5g", "ro.soc", "ro.hardware", "ro.board", "ro.boot.hardware",
                "ro.product.board", "mbn", "qti", "mtk", "mediatek", "qcom", "exynos", "unisoc", "spreadtrum"
            )
            val skip = listOf("imei", "serial", "iccid", "imsi", "msisdn")
            val lines = txt.lines().filter { l ->
                keys.any { l.contains(it, true) } && skip.none { l.contains(it, true) }
            }
            line("matched=${lines.size}")
            lines.take(150).forEach { line(it) }
        }

        sec("FEATURES (hardware flags)") {
            val feats = packageManager.systemAvailableFeatures.mapNotNull { it.name }.sorted()
            line("total=${feats.size}")
            val keys = listOf("telephony", "wifi", "bluetooth", "nfc", "uwb", "location", "consumerir", "radio", "sip", "usb", "ethernet")
            feats.filter { f -> keys.any { f.contains(it) } }.forEach { line(it) }
            val check = listOf(
                "android.hardware.telephony", "android.hardware.telephony.data",
                "android.hardware.telephony.euicc", "android.hardware.telephony.ims",
                "android.hardware.telephony.radio.access", "android.hardware.telephony.satellite",
                "android.hardware.uwb", "android.hardware.nfc", "android.hardware.wifi.rtt",
                "android.hardware.wifi.aware", "android.hardware.wifi.direct",
                "android.hardware.bluetooth_le", "android.hardware.location.gps",
                "android.hardware.consumerir"
            )
            line("ABSENT: " + check.filter { !packageManager.hasSystemFeature(it) })
        }

        val tm = getSystemService(TelephonyManager::class.java)

        sec("TELEPHONY") {
            callAll(
                tm, listOf(
                    "getPhoneType", "getNetworkOperatorName", "getNetworkOperator", "getNetworkCountryIso",
                    "getSimOperator", "getSimOperatorName", "getSimState", "getSimCountryIso",
                    "getSimCarrierId", "getSimSpecificCarrierId", "getDataNetworkType", "getVoiceNetworkType",
                    "getDataState", "getDataActivity", "getCallState", "isNetworkRoaming", "isDataEnabled",
                    "isDataCapable", "isVoiceCapable", "isSmsCapable", "isMultiSimSupported",
                    "getActiveModemCount", "getSupportedModemCount", "getPhoneCount",
                    "isConcurrentVoiceAndDataSupported", "isRttSupported", "isWorldPhone",
                    "isTtyModeSupported", "isHearingAidCompatibilitySupported", "hasCarrierPrivileges",
                    "getSupportedRadioAccessFamily", "getSignalStrength", "getServiceState"
                )
            )
            access("IMEI read") { tm.imei }
            access("IMSI read") { tm.subscriberId }
        }

        sec("SUBSCRIPTIONS / SIM SLOTS") {
            val sm = getSystemService(SubscriptionManager::class.java)
            probe("activeSubscriptionInfoCountMax") { sm.activeSubscriptionInfoCountMax }
            probe("activeSubscriptionInfoCount") { sm.activeSubscriptionInfoCount }
            val list = sm.activeSubscriptionInfoList
            if (list == null) line("activeSubscriptionInfoList=null") else for (s in list) {
                line(
                    "sub id=${s.subscriptionId} slot=${s.simSlotIndex} carrier=${s.carrierName} " +
                        "mcc=${s.mccString} mnc=${s.mncString} embedded=${s.isEmbedded} " +
                        "opportunistic=${s.isOpportunistic} carrierId=${s.carrierId}"
                )
            }
        }

        sec("CELL INFO (live)") {
            var fresh: List<CellInfo>? = null
            var err: String? = null
            try {
                val latch = CountDownLatch(1)
                tm.requestCellInfoUpdate(
                    Executors.newSingleThreadExecutor(),
                    object : TelephonyManager.CellInfoCallback() {
                        override fun onCellInfo(cellInfo: MutableList<CellInfo>) {
                            fresh = cellInfo
                            latch.countDown()
                        }

                        override fun onError(errorCode: Int, detail: Throwable?) {
                            err = "code=$errorCode $detail"
                            latch.countDown()
                        }
                    })
                latch.await(6, TimeUnit.SECONDS)
            } catch (t: Throwable) {
                err = "requestCellInfoUpdate: " + (t.cause ?: t)
            }
            line("fresh update: " + (if (fresh != null) "OK" else "FAILED $err"))
            val cells: List<CellInfo> = fresh ?: tm.allCellInfo ?: emptyList()
            line("cells=${cells.size}")
            for (c in cells.take(30)) {
                line("- ${c.cellIdentity.javaClass.simpleName} registered=${c.isRegistered} conn=${c.cellConnectionStatus}")
                line("    id:  ${c.cellIdentity}")
                line("    sig: ${c.cellSignalStrength}")
            }
        }

        sec("CARRIER CONFIG") {
            val cc = getSystemService(CarrierConfigManager::class.java)
            val cfg = cc.config
            line("keys=${cfg?.size()}")
            if (cfg != null) {
                val keys = listOf(
                    "carrier_volte_available_bool", "carrier_wfc_ims_available_bool",
                    "carrier_vt_available_bool", "vonr_enabled_bool",
                    "carrier_nr_availabilities_int_array", "additional_nr_advanced_bands_int_array"
                )
                for (k in keys) line("$k = ${fmt(cfg.get(k))}")
            }
        }

        sec("NETWORK") {
            val cm = getSystemService(ConnectivityManager::class.java)
            val tr = mapOf(
                0 to "CELLULAR", 1 to "WIFI", 2 to "BLUETOOTH", 3 to "ETHERNET",
                4 to "VPN", 5 to "WIFI_AWARE", 6 to "LOWPAN", 8 to "USB"
            )
            val caps = mapOf(
                0 to "MMS", 1 to "SUPL", 2 to "DUN", 3 to "FOTA", 4 to "IMS", 5 to "CBS",
                6 to "WIFI_P2P", 7 to "IA", 8 to "RCS", 9 to "XCAP", 10 to "EIMS",
                11 to "NOT_METERED", 12 to "INTERNET", 13 to "NOT_RESTRICTED", 14 to "TRUSTED",
                15 to "NOT_VPN", 16 to "VALIDATED", 18 to "NOT_ROAMING", 19 to "FOREGROUND",
                20 to "NOT_CONGESTED", 21 to "NOT_SUSPENDED", 30 to "VSIM"
            )
            val net = cm.activeNetwork
            line("activeNetwork=${net != null} iface=${cm.getLinkProperties(net)?.interfaceName}")
            for (n in cm.allNetworks) {
                val nc = cm.getNetworkCapabilities(n) ?: continue
                line("net transports=" + tr.filter { nc.hasTransport(it.key) }.values +
                    " caps=" + caps.filter { nc.hasCapability(it.key) }.values +
                    " down=${nc.linkDownstreamBandwidthKbps}kbps up=${nc.linkUpstreamBandwidthKbps}kbps")
            }
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach {
                line("if ${it.name} up=${it.isUp} mtu=${it.mtu} ptp=${it.isPointToPoint}")
            }
        }

        sec("WIFI") {
            val wm = applicationContext.getSystemService(WifiManager::class.java)
            callAll(
                wm, listOf(
                    "isWifiEnabled", "is5GHzBandSupported", "is6GHzBandSupported", "is60GHzBandSupported",
                    "isP2pSupported", "isTdlsSupported", "isStaApConcurrencySupported",
                    "isWpa3SaeSupported", "isEasyConnectSupported", "isDeviceToApRttSupported",
                    "isPreferredNetworkOffloadSupported", "isScanAlwaysAvailable",
                    "isEnhancedPowerReportingSupported"
                )
            )
            val std = mapOf(1 to "legacy", 4 to "11n", 5 to "11ac", 6 to "11ax", 7 to "11ad", 8 to "11be")
            line("standards: " + std.filter { runCatching { wm.isWifiStandardSupported(it.key) }.getOrDefault(false) }.values)
            probe("scanResultCount") { wm.scanResults.size }
        }

        sec("BLUETOOTH") {
            val ad = getSystemService(BluetoothManager::class.java)?.adapter
            line("adapter=${ad != null}")
            callAll(
                ad, listOf(
                    "isEnabled", "isLe2MPhySupported", "isLeCodedPhySupported",
                    "isLeExtendedAdvertisingSupported", "isLePeriodicAdvertisingSupported",
                    "isMultipleAdvertisementSupported", "isOffloadedFilteringSupported",
                    "isOffloadedScanBatchingSupported", "getLeMaximumAdvertisingDataLength",
                    "isLeAudioSupported", "isLeAudioBroadcastSourceSupported"
                )
            )
        }

        sec("NFC / IR") {
            val nfc = NfcAdapter.getDefaultAdapter(this)
            line("nfc present=${nfc != null} enabled=${nfc?.isEnabled}")
            val ir = getSystemService(Context.CONSUMER_IR_SERVICE) as? ConsumerIrManager
            line("ir emitter present=${ir?.hasIrEmitter()}")
        }

        sec("GNSS / LOCATION") {
            val lm = getSystemService(LocationManager::class.java)
            for (p in lm.allProviders) line("provider $p enabled=${lm.isProviderEnabled(p)}")
            callAll(lm, listOf("isLocationEnabled", "getGnssHardwareModelName", "getGnssYearOfHardware", "getGnssCapabilities"))
        }

        sec("LOW-LEVEL ACCESS (what is locked)") {
            val d = File("/dev").list()
            if (d == null) {
                line("/dev listing: DENIED")
            } else {
                line("/dev entries=${d.size}")
                val k = listOf("diag", "smd", "ccci", "radio", "tty", "mhi", "modem", "umts", "rmnet", "qmi", "cdc-wdm", "ipa", "wwan", "at_")
                d.filter { n -> k.any { n.contains(it) } }.sorted().take(60).forEach { n ->
                    val f = File("/dev/$n")
                    line("/dev/$n r=${f.canRead()} w=${f.canWrite()}")
                }
            }
            val su = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/vendor/bin/su", "/system/app/Superuser.apk")
            line("su-like files visible: " + su.filter { File(it).exists() })
        }

        line("\nEND OF REPORT")
        return Regex("\\b(mCi|mCid|mNci|mTac|mLac|mEci|mBsid|mNetworkId|mSystemId)=\\d+")
            .replace(sb.toString(), "\$1=#")
    }
}
