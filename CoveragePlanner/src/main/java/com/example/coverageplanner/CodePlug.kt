package com.example.coverageplanner

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.Toast
import org.json.JSONArray
import org.json.JSONObject

// Imported code plugs, kept on this phone only.
internal class Profile(var name: String, val channels: List<Channel>)

private fun Context.plugPrefs() = getSharedPreferences("codeplugs", Context.MODE_PRIVATE)

internal fun Context.profiles(): MutableList<Profile> = try {
    val a = JSONArray(plugPrefs().getString("list", "[]"))
    MutableList(a.length()) { i ->
        val o = a.getJSONObject(i)
        val c = o.getJSONArray("ch")
        Profile(o.getString("name"), List(c.length()) { j -> c.getJSONArray(j).let { Channel(it.getString(0), it.getDouble(1)) } })
    }
} catch (t: Throwable) {
    mutableListOf()
}

private fun Context.saveProfiles(l: List<Profile>, active: String) {
    val removed = profiles().map { it.name } - l.map { it.name }.toSet()
    val a = JSONArray()
    for (p in l) a.put(JSONObject().put("name", p.name).put("ch", JSONArray(p.channels.map { JSONArray().put(it.name).put(it.rx) })))
    plugPrefs().edit().putString("list", a.toString()).putString("active", active).apply()
    savePlugs(l, removed)
    autoSave()
}

internal fun Context.activeName(): String = plugPrefs().getString("active", "") ?: ""

internal fun Context.activeChannels(): List<Channel> = profiles().firstOrNull { it.name == activeName() }?.channels ?: CHANNEL_LIST

private fun splitLine(line: String, sep: Char): List<String> {
    val out = ArrayList<String>()
    val cell = StringBuilder()
    var quoted = false
    for (ch in line) {
        if (ch == '"') quoted = !quoted
        else if (ch == sep && !quoted) {
            out.add(cell.toString().trim())
            cell.setLength(0)
        } else cell.append(ch)
    }
    out.add(cell.toString().trim())
    return out
}

// Reads an RT Systems native file. The header gives where the channel table starts and how
// many slots it has. Each slot is 295 bytes: used flag, RX Hz, TX Hz, then a UTF-16BE name.
// Worked out from KG-935G Plus, FT-65R and RA89 files; returns nothing for anything else.
internal fun parseRtSystems(b: ByteArray): List<Channel> {
    if (b.size < 0x38 || b[0] != '^'.code.toByte()) return emptyList()
    fun u32(o: Int): Long = (0..3).fold(0L) { v, i -> v or ((b[o + i].toLong() and 0xFF) shl (8 * i)) }
    val start = u32(0x30)
    val count = u32(0x34)
    if (start < 0x38 || count < 1 || count > 10000 || start + count * 295 > b.size) return emptyList()
    val out = ArrayList<Channel>()
    for (k in 0 until count.toInt()) {
        val o = start.toInt() + k * 295
        val rx = u32(o + 1) / 1e6
        if (b[o].toInt() != 1 || rx < 25.0 || rx > 1300.0) continue
        val name = StringBuilder()
        for (j in 0 until 32) {
            var c = ((b[o + 14 + 2 * j].toInt() and 0xFF) shl 8) or (b[o + 15 + 2 * j].toInt() and 0xFF)
            if (c == 0) break
            if (c in 0x300..0x3FF) c = c and 0xFF
            name.append(c.toChar())
        }
        out.add(Channel(name.toString().ifBlank { "%.4f".format(rx) }, rx))
    }
    return out
}

// Reads a CSV or tab-separated export that has a header row.
internal fun parseCodePlug(text: String): List<Channel> {
    val lines = text.removePrefix("\uFEFF").lines().filter { it.isNotBlank() }
    if (lines.isEmpty()) return emptyList()
    val sep = listOf('\t', ',', ';').maxByOrNull { s -> lines[0].count { it == s } }!!
    val head = splitLine(lines[0], sep).map { h -> h.lowercase().filter { it.isLetterOrDigit() } }
    fun col(vararg names: String): Int = names.map { head.indexOf(it) }.firstOrNull { it >= 0 } ?: -1
    val f = col("receivefrequency", "rxfrequency", "rxfreq", "rxfrequencymhz", "frequency", "frequencymhz", "receive")
    val n = col("name", "channelname", "alias", "alphatag")
    if (f < 0) return emptyList()
    return lines.drop(1).mapNotNull { line ->
        val c = splitLine(line, sep)
        val rx = c.getOrNull(f)?.replace(',', '.')?.toDoubleOrNull()
        if (rx == null || rx < 25.0 || rx > 1300.0) null
        else Channel(c.getOrNull(n)?.ifBlank { null } ?: "%.4f".format(rx), rx)
    }
}

internal fun MainActivity.pickCodePlugFile() {
    startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), 43)
}

internal fun MainActivity.importCodePlug(uri: Uri) {
    try {
        val bytes = contentResolver.openInputStream(uri)!!.use { it.readBytes() }
        val utf16 = bytes.size > 1 && (bytes[0] == 0xFF.toByte() || bytes[0] == 0xFE.toByte())
        val channels = parseRtSystems(bytes).ifEmpty { parseCodePlug(String(bytes, if (utf16) Charsets.UTF_16 else Charsets.UTF_8)) }
        if (channels.isEmpty()) {
            dialog("Couldn't read that file", label("Use an RT Systems file, or a CSV or tab-separated export with a header row and a frequency column."), "OK")
            return
        }
        var file = "Code plug"
        contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) {
                saveToFolder(it.getString(0), bytes)
                file = it.getString(0).substringBeforeLast('.')
            }
        }
        askName("Name this profile (${channels.size} channels)", eq(store.eqA).name + " - " + file, null) { name ->
            val l = profiles()
            l.add(Profile(name, channels))
            useProfile(l, name)
        }
    } catch (t: Throwable) {
        status.text = "Import failed: " + t.message
    }
}

private fun MainActivity.askName(title: String, start: String, old: String?, done: (String) -> Unit) {
    val e = input("Profile name", start, 0)
    val d = dialog(title, e, "Save", null, "Cancel")
    d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
        val name = e.text.toString().trim()
        if (name.isEmpty() || (name != old && profiles().any { it.name == name })) {
            Toast.makeText(this, "Give it a new, unique name", Toast.LENGTH_SHORT).show()
        } else {
            d.dismiss()
            done(name)
        }
    }
}

// Saves the list, makes this profile active ("" = standard) and selects a channel from it.
private fun MainActivity.useProfile(l: List<Profile>, name: String) {
    saveProfiles(l, name)
    loadChannels()
    store.fIdx = freqs.size - activeChannels().size
    refresh()
}

internal fun MainActivity.showProfiles() {
    val l = profiles()
    val items = (listOf("Standard channels") + l.map { it.name }).toTypedArray()
    AlertDialog.Builder(this)
        .setTitle("Code plugs")
        .setItems(items) { _, i ->
            if (i == 0) useProfile(l, "")
            else {
                val p = l[i - 1]
                AlertDialog.Builder(this).setTitle(p.name).setItems(arrayOf("Use", "Rename", "Delete")) { _, k ->
                    when (k) {
                        0 -> useProfile(l, p.name)
                        1 -> askName("Rename profile", p.name, p.name) { n ->
                            val wasActive = activeName() == p.name
                            p.name = n
                            saveProfiles(l, if (wasActive) n else activeName())
                            showProfiles()
                        }
                        else -> dialog("Delete ${p.name}?", label("This removes it from the app. Your file isn't touched."), "Delete", {
                            l.remove(p)
                            if (activeName() == p.name) useProfile(l, "") else saveProfiles(l, activeName())
                        }, "Cancel")
                    }
                }.show()
            }
        }
        .setPositiveButton("Import file") { _, _ -> pickCodePlugFile() }
        .setNegativeButton("Close", null)
        .show()
}
