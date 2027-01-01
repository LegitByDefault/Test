package com.example.coverageplanner

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.DocumentsContract
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

// A folder the user picks. It survives uninstalling the app.
private const val SETTINGS = "settings.json"
private const val MAPS = "offline-maps.zip"
private val PREFS = listOf("planner", "codeplugs", "layout", "keys")

private fun Context.folderPrefs() = getSharedPreferences("folder", Context.MODE_PRIVATE)
private fun Context.folder(): Uri? = folderPrefs().getString("uri", null)?.let { Uri.parse(it) }

private fun Context.find(tree: Uri, name: String): Uri? {
    val kids = DocumentsContract.buildChildDocumentsUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
    val cols = arrayOf(DocumentsContract.Document.COLUMN_DOCUMENT_ID, DocumentsContract.Document.COLUMN_DISPLAY_NAME)
    contentResolver.query(kids, cols, null, null, null)?.use {
        while (it.moveToNext()) if (it.getString(1) == name) return DocumentsContract.buildDocumentUriUsingTree(tree, it.getString(0))
    }
    return null
}

private fun Context.out(name: String): java.io.OutputStream {
    val tree = folder()!!
    val doc = find(tree, name) ?: DocumentsContract.createDocument(
        contentResolver,
        DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree)),
        "application/octet-stream", name
    )!!
    return contentResolver.openOutputStream(doc, "wt")!!
}

private val saver = java.util.concurrent.Executors.newSingleThreadExecutor()
// Off while the folder holds a backup the user hasn't restored, so an empty new install can't overwrite it.
private fun Context.autoOn() = !testLoc && folder() != null && folderPrefs().getBoolean("auto", true)

internal fun Context.autoSave(maps: Boolean = false) {
    if (!autoOn() || testLoc) return
    saver.execute {
        try {
            writeSettings()
            if (maps) writeMaps()
        } catch (t: Throwable) {
            android.util.Log.w("CoveragePlanner", "folder save failed", t)
        }
    }
}

private fun plugFile(name: String) = name.replace(Regex("[\\\\/:*?\"<>|]"), "_") + ".csv"

// One CSV per code plug profile, named after the profile. It can be imported again.
internal fun Context.savePlugs(all: List<Profile>, removed: List<String>) {
    if (!autoOn()) return
    try {
        for (n in removed) find(folder()!!, plugFile(n))?.let { DocumentsContract.deleteDocument(contentResolver, it) }
    } catch (t: Throwable) {
    }
    for (p in all) {
        val csv = "Name,Receive Frequency\n" + p.channels.joinToString("\n") { "\"" + it.name.replace("\"", "") + "\"," + "%.5f".format(java.util.Locale.US, it.rx) }
        saveToFolder(plugFile(p.name), csv.toByteArray())
    }
}

// Saves a file into the chosen folder, if there is one.
internal fun Context.saveToFolder(name: String, bytes: ByteArray) {
    if (folder() == null) return
    try {
        out(name).use { it.write(bytes) }
    } catch (t: Throwable) {
        Toast.makeText(this, "Couldn't save to your folder. Choose it again in Help.", Toast.LENGTH_LONG).show()
    }
}

internal fun MainActivity.folderChosen(uri: Uri) {
    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    folderPrefs().edit().putString("uri", uri.toString()).apply()
    val old = find(uri, SETTINGS) != null
    folderPrefs().edit().putBoolean("auto", !old).apply()
    if (old) say("That folder has a backup. Tap Restore, or Back up now to replace it.")
    else {
        savePlugs(profiles(), emptyList())
        autoSave(true)
    }
    showFolder()
}

internal fun MainActivity.showFolder() {
    val choose = { startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), 44) }
    val c = vbox()
    val tree = folder()
    c.addView(label(if (tree == null) "No folder yet. Pick or make one, for example Documents/CoveragePlanner."
        else "Folder: " + DocumentsContract.getTreeDocumentId(tree).substringAfter(':') +
            "\nSettings, markers, code plugs, exports and offline maps are saved here automatically. Temporary maps are never saved."))
    c.addView(button(if (tree == null) "Choose folder" else "Change folder") { choose() })
    if (tree != null) {
        c.addView(button("Back up now") { job("Backup") { backUp() } })
        c.addView(button("Restore from folder") { job("Restore") { restore() } })
    }
    dialog("Files & Backup", c, "Close")
}

private fun MainActivity.job(what: String, work: () -> Unit) {
    if (busy) return stillWorking()
    busy = true
    say("$what in progress...")
    Thread {
        try {
            work()
            folderPrefs().edit().putBoolean("auto", true).apply()
            say("$what finished.")
            if (what == "Restore") runOnUiThread { loadChannels(); recreate() }
        } catch (t: Throwable) {
            say("$what failed: " + t.message)
        } finally {
            busy = false
        }
    }.start()
}

private fun MainActivity.backUp() {
    folderPrefs().edit().putBoolean("auto", true).apply()
    savePlugs(profiles(), emptyList())
    writeSettings()
    writeMaps()
}

private fun Context.writeSettings() {
    val all = JSONObject()
    for (p in PREFS) {
        val o = JSONObject()
        for ((k, v) in getSharedPreferences(p, Context.MODE_PRIVATE).all) {
            val type = when (v) { is Boolean -> "b"; is Int -> "i"; is Long -> "l"; is Float -> "f"; is String -> "s"; else -> "set" }
            o.put(k, JSONArray().put(type).put(if (v is Set<*>) JSONArray(v.toList()) else v))
        }
        all.put(p, o)
    }
    out(SETTINGS).use { it.write(all.toString().toByteArray()) }
}

private fun Context.writeMaps() {
    ZipOutputStream(out(MAPS)).use { zip ->
        for (dir in listOf("dem", "tiles")) File(filesDir, dir).walk().filter { it.isFile && it.extension != "tmp" }.forEach { f ->
            zip.putNextEntry(ZipEntry(f.relativeTo(filesDir).path))
            f.inputStream().use { it.copyTo(zip) }
            zip.closeEntry()
        }
    }
}

private fun MainActivity.restore() {
    val tree = folder()!!
    val settings = find(tree, SETTINGS) ?: throw Exception("no backup in this folder")
    val all = JSONObject(contentResolver.openInputStream(settings)!!.use { String(it.readBytes()) })
    for (p in PREFS) {
        val o = all.optJSONObject(p) ?: continue
        val e = getSharedPreferences(p, Context.MODE_PRIVATE).edit()
        for (k in o.keys()) {
            val a = o.getJSONArray(k)
            when (a.getString(0)) {
                "b" -> e.putBoolean(k, a.getBoolean(1))
                "i" -> e.putInt(k, a.getInt(1))
                "l" -> e.putLong(k, a.getLong(1))
                "f" -> e.putFloat(k, a.getDouble(1).toFloat())
                "s" -> e.putString(k, a.getString(1))
                else -> a.getJSONArray(1).let { s -> e.putStringSet(k, (0 until s.length()).map { s.getString(it) }.toSet()) }
            }
        }
        e.commit()
    }
    val maps = find(tree, MAPS) ?: return
    ZipInputStream(contentResolver.openInputStream(maps)!!).use { zip ->
        while (true) {
            val entry = zip.nextEntry ?: break
            val n = entry.name
            if ((n.startsWith("dem/") || n.startsWith("tiles/")) && !n.contains("..")) {
                val f = File(filesDir, n)
                f.parentFile?.mkdirs()
                f.outputStream().use { zip.copyTo(it) }
            }
        }
    }
}

internal fun MainActivity.reportBug() {
    val c = vbox()
    c.addView(label("Found a problem? Developer Contact starts a draft in your own email app. This app can't read your email or send anything. Nothing goes until you press Send."))
    val log = android.widget.CheckBox(this)
    log.text = "Log Diagnostics"
    log.isChecked = Diag.on(this)
    log.setOnCheckedChangeListener { _, on -> Diag.set(this, on) }
    c.addView(log)
    c.addView(label("A short list of button taps and app messages, kept on this phone and added to the draft, where you can read or delete it. Unticking clears it."))
    c.addView(button("Developer Contact") { emailDeveloper() })
    dialog("Bug Report", c, "Close")
}

private fun MainActivity.emailDeveloper() {
    val info = packageManager.getPackageInfo(packageName, 0)
    @Suppress("DEPRECATION")
    val build = info.versionCode
    val crash = File(filesDir, "lastcrash.txt")
    val log = Diag.read(this).takeLast(4000)
    val body = "\n\n\n---\nApp version ${info.versionName}\n${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE}" +
        (if (crash.exists() && Diag.on(this)) "\nLast crash:\n" + crash.readText().take(1500) else "") +
        (if (log.isEmpty()) "" else "\n\nDiagnostic log:\n$log")
    val to = "LegitByDefault@gmail.com"
    val link = "mailto:$to?subject=" + Uri.encode("Bug Report Version $build") + "&body=" + Uri.encode(body)
    try {
        startActivity(Intent(Intent.ACTION_SENDTO, Uri.parse(link)))
    } catch (t: Throwable) {
        Toast.makeText(this, "No email app found. Write to $to", Toast.LENGTH_LONG).show()
    }
}
