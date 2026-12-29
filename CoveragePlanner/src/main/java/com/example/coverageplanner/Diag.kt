package com.example.coverageplanner

import android.content.Context
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

// A short on-phone log of button taps and status messages, sent only if the user emails it.
internal object Diag {
    private const val MAX_LINES = 150
    private val coords = Regex("-?\\d{1,3}\\.\\d{4,}\\s*,\\s*-?\\d{1,3}\\.\\d{4,}")

    private fun file(c: Context) = File(c.filesDir, "diag.log")
    private fun prefs(c: Context) = c.getSharedPreferences("diag", Context.MODE_PRIVATE)

    fun on(c: Context) = prefs(c).getBoolean("on", true)

    // Turning logging off also clears what was logged.
    fun set(c: Context, on: Boolean) {
        prefs(c).edit().putBoolean("on", on).apply()
        if (!on) {
            file(c).delete()
            File(c.filesDir, "lastcrash.txt").delete()
        }
    }

    fun add(c: Context, text: String) {
        if (!on(c)) return
        try {
            val line = SimpleDateFormat("MM-dd HH:mm:ss", Locale.US).format(Date()) + " " +
                coords.replace(text, "(location)").replace('\n', ' ').take(200)
            val f = file(c)
            f.appendText(line + "\n")
            if (f.length() > 24000) f.writeText(f.readLines().takeLast(MAX_LINES).joinToString("\n") + "\n")
        } catch (t: Throwable) {
        }
    }

    fun read(c: Context): String = try {
        if (on(c)) file(c).readText() else ""
    } catch (t: Throwable) {
        ""
    }
}
