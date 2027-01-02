package com.example.coverageplanner

import android.app.AlertDialog
import android.graphics.Color
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.ForegroundColorSpan
import android.text.style.StyleSpan
import android.graphics.Typeface
import android.widget.LinearLayout
import android.widget.TextView

private const val QUICK = """QUICK START

1. Map: (top left) switches Terrain, Satellite and Topo.
2. SET GPS puts you (A) on your location. SET RADIO steps through radios not yet placed: pick one, tap the map. SET MK places markers, SET RTE route points.
3. ENTER GPS types or pastes coordinates for the radio shown on SET RADIO.
4. Tap an empty radio button to choose its radio. It then locks. CHANNEL is under MORE.
PATH ANALYSIS draws lines only between the radios you tick (or ALL RADIOS): green solid, yellow marginal, red no path, blue they can talk but not both are in your range.
To remove a radio: tap its spot on the map, or MORE, RESET / CLEAR, Clear a radio. Turning a radio button off also removes its spot.
PATH ANALYSIS with three or more radios lists each pair as good, marginal or no; tap one for its graph.\nTEST LOC (developer code) is a copy of the app to plan in. Nothing changes the real setup unless you tick it on the way out.\nThe N button unlocks the map so it turns with you, and locks it north up again.
5. PATH ANALYSIS shows the ground between two points and a verdict.
6. RUN COVERAGE MAP paints where a radio can be heard. Dark purple is reliable, light purple is usable, for every radio. Tap a radio's spot to see its coverage in pink for 10 seconds."""

private const val FEATURES = """FEATURES

MAPS
\u2022 Shaded-relief terrain worldwide, plus satellite and topo maps for the US.
\u2022 Pinch to zoom, + and - buttons, and a compass strip you can hide.
\u2022 Offline maps: download an area once and everything works with no signal.

LINKS AND COVERAGE
\u2022 Path analysis between two radios with a terrain profile, Fresnel zone, and the blocking ridge marked on the map.
\u2022 Points A to I, each with its own radio. Radio + adds a pair; tap one to remove it. PATH ANALYSIS checks two or more.\n\u2022 Import your radio's code plug as a renamable channel profile.\n\u2022 Coverage maps from ME (your location), any placed point or ALL of them, one-way or two-way. Free radius, with an Auto size based on the radio's horizon.
\u2022 Your radio's power, antenna height and gain are all adjustable. Presets include handheld, pack whip, manpacks, mobile, base and repeater, and you can add your own.
\u2022 GMRS, MURS and 2 m amateur frequencies.

PLANNING TOOLS
\u2022 Relay POS LX: finds spots where a third radio could hear both ends, and shows the paths and coverage for each.
\u2022 Route comms check: draw a hike and see where along it you keep contact with a base, plus distance, climb and walking time.
\u2022 Team link matrix: who can reach whom among all your radios, with link lines on the map and optional coverage for each.
\u2022 Antenna height what-if: slide any radio's antenna up or down and watch the links change live.
\u2022 Trip info: sunrise, sunset, first and last light, and when to start to finish in daylight.

MARKERS AND DATA
\u2022 Markers with colors and symbols (danger, water, camp, extraction and more). A marker can be a radio.
\u2022 Paste coordinates from a text message: decimal, degrees and minutes, DMS, UTM, MGRS, and map links all work. To copy a radio's location, tap its spot on the map.
\u2022 Repeater library with CSV import, and GPX import and export for markers, repeaters and routes.

TEAM POSITIONS
\u2022 Over the internet: a private, encrypted channel shared by a team code.
\u2022 Over the radio: a short burst of tones through your radio that teammates' phones decode, for places with no signal.

TOOLS FOR LEARNING
\u2022 A searchable glossary, a channel chart, and plain-language rules summaries, all in Help."""

private const val HOWTO = """NAMES ON THE MAP
Tap a radio's spot, then Set name (Set my name on your own). The name shows above it.

CODES
Hold SET GPS and enter a code.
1234: a thank-you message.
0000: hold a key, then pick its hold function from the everyday list.
9999: the same, from the full list.
A 0000 or 9999 code also turns on hold for radio keys, so holding one runs its function.

NEARBY AND MESSAGES
TOOLS, Nearby and messages. Nearby shows your exact position to strangers using the app, as it does theirs to you (gray dots). It's off each time you open the app, unless you tick Remember my choice. Tap a dot or a name to message or block. Messages need signal and both apps open; team messages need Team sharing running. Treat nearby messages as public.

SECONDARY KEYS
Tap functions in the order you want, then Save. The function shows in red on the key. A key whose job is on another key's hold leaves the screen until you unassign it.

MULTI-HOP RELAY
Run PATH ANALYSIS with ALL RADIOS. For anyone you can't reach directly, the Paths list shows a chain such as you, Dave, Gary, Joe, and its weakest link. Tap it to show that chain on the map. People pass the message on by voice; the radios don't forward it.

UNDO AND REDO
Each shows the next three steps; tap one to go that far. It remembers 30 steps until the app closes.

FLASHLIGHT
Hold the F at the top right of the map. It pulses green and white while on.

SAVED SETUPS
RESET / CLEAR: Save current setup as..., then Reset to a saved setup...

FILES AND BACKUP
Help, Files & Backup: choose a folder. Settings, markers, code plugs, exports and offline maps are then saved there. After reinstalling, choose the same folder and tap Restore from folder.

REPORT A BUG
Help, Bug Report, Developer Contact: starts a draft in your own email app. Nothing is sent until you press Send.

HOW-TO GUIDES

CAN TWO RADIOS TALK?
1. Tap SET GPS for yourself. Tap SET RADIO, then the map, for the other end.
2. Tap the A: and B: buttons to pick each radio. Radio + adds B and more.
3. Pick a channel or band with CHANNEL under MORE.
4. Tap PATH ANALYSIS. With more than two points, pick the pair. Read the verdict and margins. If a ridge blocks the path, a pulsing red ! appears on the map; tap it for options.

WHERE CAN THIS RADIO BE HEARD?
1. Tap COVERAGE and tick the radios, or ALL RADIOS. ME needs no points or path analysis. Two-way is a tick box in the same popup.
2. Tap RADIUS to choose Auto or a number.
3. Tap RUN COVERAGE MAP. Dark purple is reliable, light purple is usable, for every radio. Tap a radio's spot to see its coverage in pink for 10 seconds. Switch the map to Satellite to judge trees and buildings the model can't see.

HOW DO I FIX A BLOCKED LINK?
1. Analyze the path, then tap Tools \u2192 Relay POS LX.
2. Tap one of the five spots. The app drops a marker, draws both hops, shows the weaker hop's profile, and paints that spot's coverage.
3. Or try Tools \u2192 Antenna height what-if to see whether a mast or higher perch is enough.

PLAN THE COMMS FOR A HIKE
1. Set A where your base is (a vehicle, a camp, a repeater).
2. Tap SET RTE and tap along your path, or import a GPX.
3. Tools \u2192 Route comms check. The route turns green, yellow and red, and the strip shows where contact is lost.
4. Tools \u2192 Trip info for distance, climb, walking time and daylight.

WORK WITH NO SIGNAL
1. In a place with signal, tap Offline maps.
2. Choose what's on screen, or a circle around A. Pick whether to include Satellite and Topo, and the detail level.
3. Tap Download. Terrain, profile and coverage then all work offline. GPS and the compass never need signal.

MARKERS AND RADIOS ON THE MAP
1. Tap SET MK and tap the map. Name it and pick its type.
2. Tick "This marker is a radio" and choose its radio to include it in the team link matrix and what-if.
3. Types, colors and symbols are in Settings \u2192 Marker types.

KEEP YOUR TEAM IN SIGHT
\u2022 With signal: Tools \u2192 Team sharing. Create a code, send it to your team, everyone taps Start sharing.
\u2022 Without signal: Tools \u2192 Position sharing over the radio. Read Radio rules first.

PASTE A LOCATION SOMEONE TEXTED YOU
Copy their message, choose a letter with SET RADIO, tap ENTER GPS, then PASTE and SET.

MAKE THE ESTIMATES MATCH YOUR EXPERIENCE
Settings has three dials: receiver sensitivity (lower hears weaker signals), the tree and building allowance (more in forest or town), and the margin counted as reliable. Test a real link, then nudge them until the app agrees."""

private const val PICKER = """CHANNEL PICKER

WHAT IT DOES
Sets the frequency used for path analysis and coverage. It doesn't program your radio or change the power in the estimate. Power comes from the A: and B: radios.

G = GMRS (licence required)
F = FRS (no licence)
R = GMRS repeater (licence required)

G1-G7: wide (25 kHz), up to 5 W ERP.
G8-G14: narrow (12.5 kHz), up to 0.5 W ERP, handheld only.
G15-G22: wide, up to 50 W.

F1-F7 and F15-F22: narrow, up to 2 W ERP.
F8-F14: narrow, up to 0.5 W ERP.

R550-R725: wide, up to 50 W. The frequency shown is what you receive. You transmit 5 MHz higher (R550: 467.5500). Each repeater sets its own tone, so check with its owner.

YOUR OWN CODE PLUG
Tap MORE, CHANNEL, then Code plugs, then Import file. Use an RT Systems file (tested with KG-935G Plus, FT-65R and RA89), or a CSV or tab-separated export from your programming software. Name the profile, for example by radio and state. Tap a profile there to use, rename or delete it. Profiles stay on this phone."""

private const val CHANNELS = """CHANNEL REFERENCE (US)

FRS / GMRS, 462 and 467 MHz
Channels 1-7: 462.5625, 462.5875, 462.6125, 462.6375, 462.6625, 462.6875, 462.7125 MHz
  FRS 2 W, narrow (12.5 kHz). GMRS up to 5 W, up to 20 kHz wide.
Channels 8-14: 467.5625, 467.5875, 467.6125, 467.6375, 467.6625, 467.6875, 467.7125 MHz
  0.5 W, narrow only. No data allowed on these under the GMRS data rules.
Channels 15-22: 462.5500, 462.5750, 462.6000, 462.6250, 462.6500, 462.6750, 462.7000, 462.7250 MHz
  FRS 2 W narrow. GMRS up to 50 W, up to 20 kHz wide.
Repeater inputs (GMRS only): 467.5500 to 467.7250 MHz, 5 MHz above each channel 15-22 output.
Calling: channel 20 (462.675 MHz, 141.3 Hz tone) is the unofficial GMRS calling channel. Channel 1 is a common informal calling channel.

MURS (no license, 2 W)
151.820, 151.880, 151.940 MHz (narrow, 11.25 kHz) and 154.570, 154.600 MHz (up to 20 kHz).

2 m amateur (license required)
144-148 MHz. 146.520 is the national simplex calling frequency. APRS runs on 144.390.

WIDE AND NARROW
Wide: about 5 kHz deviation, 20 kHz bandwidth. Narrow: about 2.5 kHz deviation, 12.5 kHz bandwidth. Match your radio's setting to the channel and to whoever you're talking to. Unmatched radios still connect, but one sounds quiet or distorted.

Power and bandwidth limits are summarized from the FCC rules and public channel charts. Check current rules before relying on them."""

private const val MODEL = """HOW THE ESTIMATES WORK

The app uses free terrain data at roughly 20 to 40 meters of detail (coarser for big circles) and a standard radio path model:
\u2022 Free-space loss, or ground-reflection loss for low antennas, whichever is larger. How high an antenna really stands above its surroundings counts, not just its height above its own ground.
\u2022 Knife-edge diffraction over ridges that rise above the line of sight (up to three ridges).
\u2022 The earth's curve with the standard 4/3 earth radius.
\u2022 A flat allowance for trees, buildings and your body. SETTINGS, Surroundings: OPEN (6 dB), TOWN (12 dB) or WOODS (16 dB).\n\u2022 Stock handheld antennas are weak: the built-in handheld uses -4 dBi. Use about -4 for your own stock antenna.
\u2022 Your radio's power, antenna gain, cable loss, and the receiver's sensitivity.

The dark shade means at least the reliable margin above the receiver's limit (10 dB to start). The light shade means above the limit but without much cushion.

WHAT IT CAN'T SEE
Trees and buildings beyond the flat allowance, weather, interference, a poor antenna or connector, a radio set to the wrong width, and your radio's real sensitivity. Treat it as a planning aid and test the important links on the air."""

private fun MainActivity.page(title: String, text: String) {
    val c = vbox()
    c.addView(label(text.replace("\\u2194", "\u2194").replace("\\u2192", "\u2192").replace("\\u2022", "\u2022").replace("\\u25ce", "\u25ce"), 13f))
    dialog(title, c, "Close")
}

internal fun MainActivity.showHelp() {
    val items = arrayOf(
        "Quick Start", "Features Overview", "How-To Guides", "Glossary of Radio Terminology (Searchable)",
        "Channel Picker", "Channel Reference (FRS, GMRS, MURS)", "Radio Rules for Position Sharing", "How the Estimates Work",
        "Files & Backup", "Bug Report"
    )
    AlertDialog.Builder(this).setTitle("Help").setItems(items) { _, i ->
        when (i) {
            0 -> page("Quick start", QUICK)
            1 -> page("Features", FEATURES)
            2 -> page("How-to guides", HOWTO)
            3 -> showGlossary()
            4 -> page("Channel picker", PICKER)
            5 -> page("Channel reference", CHANNELS)
            6 -> showRules()
            7 -> page("How the estimates work", MODEL)
            8 -> showFolder()
            else -> reportBug()
        }
    }.setNegativeButton("Close", null).show()
}

internal fun MainActivity.showGlossary() {
    val c = vbox()
    var level = 0
    val search = input("Search terms, e.g. repeater, dB, CQ", "", 0)
    val bLevel = button("") {}
    val list = LinearLayout(this)
    list.orientation = LinearLayout.VERTICAL
    val rows = ArrayList<Triple<TextView, String, String>>()
    for ((term, lv, def) in GLOSSARY.sortedBy { it.first.lowercase() }) {
        val t = TextView(this)
        val sp = SpannableString("$term  ($lv)\n$def")
        sp.setSpan(StyleSpan(Typeface.BOLD), 0, term.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        sp.setSpan(ForegroundColorSpan(Color.LTGRAY), term.length, term.length + lv.length + 4, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        t.text = sp
        t.textSize = 13f
        t.setPadding(0, px(8), 0, px(2))
        list.addView(t)
        rows.add(Triple(t, lv, (term + " " + def).lowercase()))
    }
    fun apply() {
        val q = search.text.toString().trim().lowercase()
        bLevel.text = "Show: " + listOf("All terms", "Basic only", "Advanced only")[level] + "  (tap to change)"
        var n = 0
        for ((t, lv, hay) in rows) {
            val ok = (level == 0 || (level == 1 && lv == "Basic") || (level == 2 && lv == "Advanced")) && (q.isEmpty() || hay.contains(q))
            t.visibility = if (ok) android.view.View.VISIBLE else android.view.View.GONE
            if (ok) n++
        }
        bLevel.append("\n$n shown")
    }
    bLevel.setOnClickListener { level = (level + 1) % 3; apply() }
    search.addTextChangedListener(object : TextWatcher {
        override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
        override fun afterTextChanged(s: Editable?) { apply() }
    })
    apply()
    c.addView(search)
    c.addView(bLevel)
    c.addView(list)
    dialog("Glossary of radio terms", c, "Close")
}
