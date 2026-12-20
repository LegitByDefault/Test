package com.example.coverageplanner

import android.content.ClipData
import android.content.ClipboardManager
import android.widget.Toast
import java.io.File
import java.util.Date

internal fun MainActivity.installCrashLogger() {
    val f = File(filesDir, "crash.txt")
    val prev = Thread.getDefaultUncaughtExceptionHandler()
    Thread.setDefaultUncaughtExceptionHandler { t, e ->
        try {
            f.writeText("${Date()}\nthread ${t.name}\n" + android.util.Log.getStackTraceString(e))
        } catch (x: Throwable) {
        }
        prev?.uncaughtException(t, e)
    }
}

internal fun MainActivity.showLastCrash() {
    val f = File(filesDir, "crash.txt")
    if (!f.exists()) return
    val txt = f.readText().take(3500)
    f.delete()
    val c = vbox()
    c.addView(label("The app closed unexpectedly last time. Tap Copy and paste it to me, and I can fix it."))
    c.addView(button("Copy details") {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("crash", txt))
        Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
    })
    c.addView(label(txt, 10f))
    dialog("Crash report", c, "Dismiss")
}
