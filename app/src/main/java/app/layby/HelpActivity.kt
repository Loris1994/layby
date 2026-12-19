package app.layby

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Help & settings: setting Layby up for Android Auto (with a check of how it was installed), reporting a
 * problem with the details we need, beta versions, and backing up / restoring your settings.
 */
class HelpActivity : AppCompatActivity() {
    private companion object { const val KOFI = "https://ko-fi.com/macchinina" }
    private lateinit var ui: PhoneUi
    private lateinit var page: android.widget.LinearLayout

    private val saveBackup = registerForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) toast(if (Backup.export(this, uri)) tr("Settings saved") else tr("Couldn't save the backup"))
    }
    private val openBackup = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) confirmRestore(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = tr("Help & settings")
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        ui = PhoneUi(this)
        page = ui.page()
        render()
        // Debug shortcut from the PC: adb shell am start -n app.layby/.HelpActivity --ez aa_fix true
        if (savedInstanceState == null && intent.getBooleanExtra("aa_fix", false)) AaFix.start(this)
    }

    // Back from Android's notification-access screen: show the new On/Off
    override fun onResume() { super.onResume(); render() }

    private fun chooseLanguage() {
        val codes = L10n.LANGUAGES.keys.toList()
        val names = codes.map { L10n.LANGUAGES[it].takeUnless { n -> n.isNullOrEmpty() } ?: tr("Phone's language") }.toTypedArray()
        AlertDialog.Builder(this).setTitle(tr("Language"))
            .setSingleChoiceItems(names, codes.indexOf(L10n.chosen(this))) { d, i ->
                d.dismiss()
                if (codes[i] == L10n.chosen(this)) return@setSingleChoiceItems
                L10n.set(this, codes[i])
                toast(tr("Restarting Layby…"))
                Backup.restart(this) // every screen, on the phone and in the car, picks up the new language
            }.setNegativeButton(tr("Cancel"), null).show()
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    private fun render() {
        page.removeAllViews()
        val u = ui

        // ---- Settings ----
        page.addView(u.section(tr("Settings")))
        val st = u.card()
        u.addRow(st, u.row(u.icon(res = R.drawable.ms_rocket, bg = if (Premium.unlocked(this)) PhoneUi.GREEN else 0xFF5A1050.toInt()), tr("Layby Premium"),
            if (Premium.unlocked(this)) tr("On · thank you!") else tr("Games, Spaceship mode, lyrics and music videos, for a contribution of any amount"),
            { startActivity(Intent(this, PremiumActivity::class.java)) }, u.chevron()))
        val langName = L10n.LANGUAGES[L10n.chosen(this)].takeUnless { it.isNullOrEmpty() } ?: tr("Phone's language")
        u.addRow(st, u.row(u.icon(res = R.drawable.ms_web, bg = 0xFF3949AB.toInt()), tr("Language"), tr("%1\$s · English, Italiano, Español, Deutsch, Polski", langName),
            { chooseLanguage() }, u.chevron()))
        u.addRow(st, u.row(u.icon(res = R.drawable.ms_shield, bg = if (Vpn.active != null) PhoneUi.GREEN else 0xFF2A3F5F.toInt()), tr("VPN for Layby · beta"),
            Vpn.summary(this), { startActivity(Intent(this, VpnActivity::class.java)) }, u.chevron()))
        val lyricsOn = NowPlaying.hasAccess(this)
        u.addRow(st, u.row(u.icon(res = R.drawable.ms_lyrics, bg = 0xFF1DB954.toInt()), tr("Spotify lyrics on the car"),
            if (lyricsOn) tr("On · the Spotify tile shows lyrics in time with the song")
            else tr("Tap to allow “notification access”, so Layby can follow what Spotify plays"),
            { if (!NowPlaying.openAccessSettings(this)) toast(tr("Open Settings › Notifications › Notification access")) },
            u.pill(if (lyricsOn) tr("On") else tr("Off"), if (lyricsOn) PhoneUi.GREEN else PhoneUi.MUTED, filled = lyricsOn) {
                if (!NowPlaying.openAccessSettings(this)) toast(tr("Open Settings › Notifications › Notification access"))
            }))
        val delay = Prefs.sp(this).getInt("audio_delay_ms", 0)
        u.addRow(st, u.row(u.icon(res = R.drawable.ms_lyrics, bg = 0xFF00897B.toInt()), tr("Sound and picture in sync"),
            if (delay > 0) tr("Sound held back by %1\$s ms on websites", delay) else tr("Off · if the sound on the car comes before the picture, set a delay"),
            { audioDelayDialog() }, u.pill(if (delay > 0) "$delay ms" else tr("Off"), if (delay > 0) PhoneUi.GREEN else PhoneUi.MUTED, filled = delay > 0) { audioDelayDialog() }))
        u.addRow(st, u.row(u.icon(res = R.drawable.ms_shield, bg = 0xFF455A64.toInt()), tr("Block ads and trackers on websites"),
            if (AdBlock.enabled) tr("On · uses a public list of ad and tracking sites") else tr("Off · some sites may look different when on"),
            null,
            u.pill(if (AdBlock.enabled) tr("On") else tr("Off"), if (AdBlock.enabled) PhoneUi.GREEN else PhoneUi.MUTED, filled = AdBlock.enabled) {
                val on = !AdBlock.enabled
                if (on) toast(tr("Downloading the block list…"))
                AdBlock.setEnabled(this, on) { ok ->
                    if (on && !ok) toast(tr("Couldn't download the block list. Check the connection and try again."))
                    else if (on) toast(tr("Ad blocking on (%1\$s sites)", AdBlock.count()))
                    render()
                }
                render()
            }))
        page.addView(st)

        // ---- Setting up ----
        page.addView(u.section(tr("Set up Layby for Android Auto")))
        val inst = Diagnostics.installer(this)
        val okInstall = AaFix.carWillShow(this)
        val check = u.card()
        val checkIcon = u.icon(res = R.drawable.ms_shield, bg = if (okInstall) PhoneUi.GREEN else PhoneUi.RED)
        if (okInstall) {
            u.addRow(check, u.row(checkIcon, tr("Installed the right way"),
                tr("Installed by %1\$s. Android Auto should list Layby.", Diagnostics.installerName(inst))))
        } else {
            u.addRow(check, u.row(checkIcon, tr("Android Auto may hide Layby"),
                tr("Layby was installed from a computer or file, so a real car hides it (the car emulator doesn't). Tap Fix, then Install."),
                { AaFix.start(this) }, u.pill(tr("Fix"), PhoneUi.ACCENT, filled = true) { AaFix.start(this) }))
        }
        page.addView(check)
        val steps = u.card()
        listOf(
            "1. Install with the right app" to "Use AA Enabler, UnknownAuto or KingInstaller to install the Layby APK. Installing it by tapping the file isn't enough: Android Auto hides it.",
            "2. Turn on unknown sources" to "Android Auto settings › tap Version 10 times › ⋮ › Developer settings › Unknown sources: on.",
            "3. Still not on the car?" to "Uninstall Layby, clear Android Auto's storage (Settings › Apps › Android Auto › Storage › Clear cache), then install again with step 1.",
            "\"Android could not parse this APK\"" to "The file was incomplete or the wrong one. Download it again, wait until it's finished (about 8 MB), and pick it from Downloads.",
            "Sound but no picture?" to "Layby draws with Android Auto's own screen, so it works on Android 15 and 16. If the screen stays black, open Layby on the phone once, then reconnect the car.",
            "Picture hidden while driving" to "That's on purpose: the picture only shows when the car is parked. Sound and the steering-wheel buttons keep working.",
        ).forEach { (t, d) -> u.addRow(steps, u.row(null, tr(t), tr(d))) }
        page.addView(steps)

        // ---- Problems ----
        page.addView(u.section(tr("Something not working?")))
        val rep = u.card()
        u.addRow(rep, u.row(u.icon(res = R.drawable.ms_web, bg = PhoneUi.BLUE), tr("Report a problem"),
            tr("Opens a GitHub issue with your Layby version, phone, Android and browser details filled in. Add what happened and a screenshot."),
            { openLink(Diagnostics.reportUrl(this)) }, u.chevron()))
        page.addView(rep)

        // ---- Updates ----
        page.addView(u.section(tr("Updates")))
        val up = u.card()
        val beta = Updates.beta(this)
        u.addRow(up, u.row(u.icon(res = R.drawable.ms_update, bg = 0xFF8E44AD.toInt()), tr("Beta versions"),
            if (beta) tr("On · you get test versions first. They can have bugs: report them with the button above.")
            else tr("Off · you only get finished versions"), null,
            u.pill(if (beta) tr("On") else tr("Off"), if (beta) PhoneUi.GREEN else PhoneUi.MUTED, filled = beta) {
                Updates.setBeta(this, !beta)
                Updates.check(this, force = true) { toast(tr("Layby %1\$s is available", it.version)) }
                render()
            }))
        u.addRow(up, u.row(u.icon(res = R.drawable.ms_order), tr("All versions"), tr("Release notes and downloads on GitHub"),
            { openLink(Updates.ALL_PAGE) }, u.chevron()))
        page.addView(up)

        // ---- Backup ----
        page.addView(u.section(tr("Backup")))
        val bk = u.card()
        u.addRow(bk, u.row(u.icon(res = R.drawable.ms_folder), tr("Back up my settings"),
            tr("Services, tiles, teams, TV sources and the rest, in one file. Sign-ins aren't included."),
            { saveBackup.launch("Layby-settings.zip") }, u.chevron()))
        u.addRow(bk, u.row(u.icon(res = R.drawable.ms_folder), tr("Restore settings"), tr("From a backup file. Layby restarts afterwards."),
            { openBackup.launch(arrayOf("application/zip", "application/octet-stream")) }, u.chevron()))
        page.addView(bk)
        // ---- About ----
        page.addView(u.section(tr("About")))
        val about = u.card()
        u.addRow(about, u.row(u.icon(res = R.drawable.ms_favorite, bg = 0xFFFF5E5B.toInt()), tr("Free, no ads"),
            tr("Layby is free, with no ads of its own and no advertising tracking. It sends anonymous usage statistics (which features are used, ") +
            tr("never what you watch or anything personal) that you can turn off below. ") +
            tr("If you'd like to say thanks, you can buy me a coffee."),
            { openLink(KOFI) }, u.pill(tr("Buy me a coffee"), PhoneUi.ACCENT, filled = true) { openLink(KOFI) }))
        val on = Stats.isOn(this)
        u.addRow(about, u.row(u.icon(res = R.drawable.ms_shield, bg = 0xFF455A64.toInt()), tr("Anonymous usage statistics"),
            if (on) tr("On · which features and built-in services are used, car sessions, crashes, versions. No web addresses, titles, sign-ins or location.")
            else tr("Off · nothing is sent"), null,
            u.pill(if (on) tr("On") else tr("Off"), if (on) PhoneUi.GREEN else PhoneUi.MUTED, filled = on) {
                Stats.setOn(this, !on); Stats.setNoticeShown(this); render()
            }))
        u.addRow(about, u.row(u.icon(res = R.drawable.ms_web), tr("Privacy details"), tr("Exactly what is and isn't collected"),
            { openLink("https://github.com/macchinina/layby/blob/main/docs/PRIVACY.md") }, u.chevron()))
        page.addView(about)
        page.addView(u.note(tr("Layby %1\$s · Android %2\$s · %3\$s %4\$s", Updates.current(this), Build.VERSION.RELEASE, Build.MANUFACTURER, Build.MODEL)))
    }

    private fun confirmRestore(uri: Uri) {
        AlertDialog.Builder(this).setTitle(tr("Restore these settings?"))
            .setMessage(tr("Your current settings are replaced by the ones in the file. Sign-ins stay as they are."))
            .setPositiveButton(tr("Restore")) { _, _ ->
                if (Backup.import(this, uri)) {
                    toast(tr("Restored. Layby is restarting…"))
                    Backup.restart(this)
                } else toast(tr("That file isn't a Layby backup"))
            }
            .setNegativeButton(tr("Cancel"), null).show()
    }

    private fun openLink(url: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url))) } catch (e: Exception) { toast(tr("Open %1\$s in your browser", url)) }
    }

    private fun toast(t: String) = Toast.makeText(this, t, Toast.LENGTH_LONG).show()
    /** Audio delay: 0–1000 ms in 20 ms steps, applied live to the car screen while you adjust it. */
    private fun audioDelayDialog() {
        val sp = Prefs.sp(this); val start = sp.getInt("audio_delay_ms", 0)
        val label = android.widget.TextView(this).apply { textSize = 22f; gravity = android.view.Gravity.CENTER }
        fun show(ms: Int) { label.text = if (ms == 0) tr("Off") else "$ms ms" }
        val bar = android.widget.SeekBar(this).apply { max = 50; progress = start / 20
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: android.widget.SeekBar, p: Int, user: Boolean) { val ms = p * 20; show(ms); sp.edit().putInt("audio_delay_ms", ms).apply(); CarController.applyAudioDelay(ms) }
                override fun onStartTrackingTouch(b: android.widget.SeekBar) {}
                override fun onStopTrackingTouch(b: android.widget.SeekBar) {}
            }) }
        show(start)
        val pad = (20 * resources.displayMetrics.density).toInt()
        val box = android.widget.LinearLayout(this).apply { orientation = android.widget.LinearLayout.VERTICAL; setPadding(pad, pad / 2, pad, 0); addView(label); addView(bar) }
        AlertDialog.Builder(this).setTitle(tr("Sound and picture in sync"))
            .setMessage(tr("On the car the picture often arrives a little after the sound. Play a video with people talking and slide until their lips match. Works on websites like YouTube; most people need 100–300 ms."))
            .setView(box).setPositiveButton(tr("Done")) { _, _ -> recreate() }
            .setOnCancelListener { recreate() }.show()
    }
}

/** Details for "Report a problem" and the install check. */
object Diagnostics {
    private const val NEW_ISSUE = "https://github.com/macchinina/layby/issues/new"

    fun installer(c: Context): String? = try {
        if (Build.VERSION.SDK_INT >= 30) c.packageManager.getInstallSourceInfo(c.packageName).installingPackageName
        else @Suppress("DEPRECATION") c.packageManager.getInstallerPackageName(c.packageName)
    } catch (e: Exception) { null }

    /** Android Auto lists sideloaded apps only when they look installed by Google Play (what AA Enabler & co. do). */
    fun installerLooksOk(pkg: String?) = pkg == "com.android.vending" || pkg == "com.google.android.feedback"

    fun installerName(pkg: String?) = when (pkg) {
        null -> tr("an unknown app")
        "com.android.vending" -> tr("Google Play (as Android Auto expects)")
        "com.google.android.packageinstaller", "com.android.packageinstaller" -> tr("Android's file installer")
        else -> pkg
    }

    private fun versionOf(c: Context, pkg: String) = try { c.packageManager.getPackageInfo(pkg, 0).versionName ?: "?" } catch (e: Exception) { tr("not installed") }

    fun webViewVersion(): String = try {
        if (Build.VERSION.SDK_INT >= 26) android.webkit.WebView.getCurrentWebViewPackage()?.versionName ?: "?" else "?"
    } catch (e: Exception) { "?" }

    fun text(c: Context): String = buildString {
        appendLine("- Layby: ${Updates.current(c)}${if (Updates.beta(c)) " (beta versions on)" else ""}")
        appendLine("- Phone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        appendLine("- Android Auto: ${versionOf(c, "com.google.android.projection.gearhead")}")
        appendLine("- Browser engine (WebView): ${webViewVersion()}")
        appendLine("- Installed by: ${installerName(installer(c))}")
        appendLine("- Services: ${Sites.load(c).joinToString { it.name + if (it.desktop) " (computer)" else " (phone)" }.ifBlank { "none" }}")
        CrashLog.last(c)?.let { appendLine("- Last crash: ${it.lines().firstOrNull()?.take(200)}") }
    }

    fun reportUrl(c: Context): String {
        val body = "**What happened?**\n\n\n**What did you expect?**\n\n\n**Screenshots** (drag them here)\n\n\n**Details** (filled in by Layby)\n" + text(c)
        return Uri.parse(NEW_ISSUE).buildUpon()
            .appendQueryParameter("title", "")
            .appendQueryParameter("body", body)
            .build().toString()
    }
}

/** Backup of every setting file as one zip. Sign-ins (cookies) live elsewhere and stay out. */
object Backup {
    private const val PREFS_FILE = "carhub.xml"
    private val SERVERS = Regex("""<string name="media_servers">[^<]*</string>""")
    private fun esc(s: String) = s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
    private fun dir(c: Context) = File(c.applicationInfo.dataDir, "shared_prefs")

    /** Layby's own settings only: not the update check, nor files Android's browser or Google libraries keep. */
    // Not the anonymous statistics ID (each phone counts once) and not the VPN logins.
    private fun keep(name: String) = name.endsWith(".xml") && name != "updates.xml" && name != "vpn.xml" && name != "stats.xml" &&
        !name.startsWith("WebView") && !name.startsWith("com.google") && !name.startsWith("androidx")

    fun export(c: Context, uri: Uri): Boolean = try {
        c.contentResolver.openOutputStream(uri)!!.use { out ->
            ZipOutputStream(out).use { zip ->
                zip.putNextEntry(ZipEntry("layby-backup.txt")); zip.write("Layby ${Updates.current(c)}".toByteArray()); zip.closeEntry()
                dir(c).listFiles { f -> keep(f.name) }?.forEach { f ->
                    zip.putNextEntry(ZipEntry("prefs/" + f.name))
                    // My media sign-ins (tokens, Kodi's password) stay on the phone, like the VPN logins.
                    if (f.name == PREFS_FILE) zip.write(f.readText().replace(SERVERS, "").toByteArray()) else f.inputStream().use { it.copyTo(zip) }
                    zip.closeEntry()
                }
            }
        }
        true
    } catch (e: Exception) { false }

    fun import(c: Context, uri: Uri): Boolean = try {
        val files = HashMap<String, ByteArray>()
        var marked = false
        c.contentResolver.openInputStream(uri)!!.use { inp ->
            ZipInputStream(inp).use { zip ->
                while (true) {
                    val e = zip.nextEntry ?: break
                    if (e.name == "layby-backup.txt") marked = true
                    val name = e.name.removePrefix("prefs/")
                    // Only plain setting files: no folders, no "../" tricks.
                    if (e.name.startsWith("prefs/") && keep(name) && '/' !in name && !name.startsWith(".")) files[name] = zip.readBytes()
                }
            }
        }
        if (!marked || files.isEmpty()) false else {
            dir(c).mkdirs()
            // Each phone keeps its own online player ID (friend code): two phones with the same one could never see each other.
            val myId = Prefs.sp(c).getString("online_id", null)
            val myServers = Prefs.sp(c).getString("media_servers", null)
            files.forEach { (n, b) ->
                var bytes = b
                if (n == PREFS_FILE) {
                    val xml = String(b, Charsets.UTF_8)
                    var cleaned = xml.replace(Regex("""<string name="online_id">[^<]*</string>"""), if (myId != null) "<string name=\"online_id\">$myId</string>" else "")
                    // Keep the servers already added on this phone.
                    cleaned = cleaned.replace(SERVERS, "")
                    if (myServers != null) {
                        cleaned = cleaned.replace(Regex("<map\\s*/>"), "<map></map>") // an empty settings file has no </map> to add to
                        cleaned = cleaned.replace("</map>", "    <string name=\"media_servers\">${esc(myServers)}</string>\n</map>")
                    }
                    bytes = cleaned.toByteArray(Charsets.UTF_8)
                }
                File(dir(c), n).writeBytes(bytes)
            }
            true
        }
    } catch (e: Exception) { false }

    /** Settings are kept in memory while Layby runs: start it again so it reads the restored files. */
    fun restart(c: Context) {
        // Ask Android to open Layby's home screen, then end this process: Android starts a fresh one for it.
        val i = c.packageManager.getLaunchIntentForPackage(c.packageName)!!.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        c.startActivity(i)
        Runtime.getRuntime().exit(0)
    }
}
