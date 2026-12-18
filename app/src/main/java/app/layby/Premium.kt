package app.layby

import android.content.Context
import android.provider.Settings
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Layby Premium: Games, the Spaceship cockpit, and Spotify lyrics and music videos are a thank-you for a contribution of any amount.
 * A contribution on Ko-fi gets a code; the code is checked once with Layby's server and then remembered on the phone.
 * It is a symbolic gesture, not a lock: Layby stays open source. Everything that was free before stays free:
 *  - phones that already had Layby before 3.0 keep Spaceship mode, lyrics and music videos,
 *  - Spotify's player in the car (play, pause, queue, library) is never locked,
 *  - the drive view (speed, heading, odometer while moving) is never locked,
 *  - one free game a day, so anyone can try the games.
 */
object Premium {
    const val KOFI = "https://ko-fi.com/macchinina"
    private const val REDEEM = "https://lbxoiugztewxuozsrwda.supabase.co/rest/v1/rpc/redeem_premium"
    private const val KEY = "sb_publishable_zKf-Ah1pA7b2AJJQQk-iZw_IglNZfkS" // publishable: can only call redeem_premium

    /** Once, on the first start of a version with Premium: was Layby already set up on this phone? */
    fun init(c: Context) {
        val sp = Prefs.sp(c)
        if (sp.contains("premium_checked")) return
        val existing = sp.all.keys.any { it != "language" }
        sp.edit().putBoolean("premium_checked", true).putBoolean("legacy_ship", existing).apply()
    }

    // Nel nostro fork tutto è sbloccato: nessun codice Premium da inserire (licenza MIT, avviso di copyright mantenuto in LICENSE).
    @Suppress("UNUSED_PARAMETER")
    fun unlocked(c: Context) = true

    /** Spaceship mode (the parked cockpit): with Premium, or for anyone who had Layby before it became Premium. */
    fun shipIncluded(c: Context) = unlocked(c) || Prefs.sp(c).getBoolean("legacy_ship", false)

    private fun today() = SimpleDateFormat("yyyyMMdd", Locale.ROOT).format(Date())

    /** Song lyrics and music videos in the Spotify screen: with Premium, or for anyone who had Layby before 3.0. The player itself is free. */
    fun spotifyExtrasIncluded(c: Context) = shipIncluded(c)

    /** Games: with Premium, or the one free game of the day. */
    fun canPlay(c: Context) = unlocked(c) || Prefs.sp(c).getString("free_game_day", "") != today()

    /** Counts the free game of the day (no effect with Premium). True if this game is the free one. */
    fun useFreeGame(c: Context): Boolean {
        if (unlocked(c)) return false
        Prefs.sp(c).edit().putString("free_game_day", today()).apply()
        return true
    }

    private fun device(c: Context): String {
        val id = Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: "unknown"
        val d = MessageDigest.getInstance("SHA-256").digest("layby-premium:$id".toByteArray())
        return d.take(16).joinToString("") { "%02x".format(it) } // not the ID itself: only a fingerprint of it
    }

    /** Checks [code] with the server, off the main thread. [done] runs on the main thread with (ok, message). */
    fun redeem(c: Context, code: String, done: (Boolean, String) -> Unit) {
        val app = c.applicationContext
        Net.io.execute {
            val (ok, msg) = try {
                val conn = URL(REDEEM).openConnection() as HttpURLConnection
                conn.requestMethod = "POST"; conn.doOutput = true
                conn.connectTimeout = 12000; conn.readTimeout = 12000
                conn.setRequestProperty("apikey", KEY)
                conn.setRequestProperty("Content-Type", "application/json")
                conn.outputStream.use { it.write(JSONObject().put("p_code", code.trim()).put("p_device", device(app)).toString().toByteArray()) }
                val body = (if (conn.responseCode in 200..299) conn.inputStream else conn.errorStream).bufferedReader().readText()
                val j = JSONObject(body)
                when {
                    j.optBoolean("ok") -> { Prefs.sp(app).edit().putBoolean("premium", true).apply(); true to tr("Thank you! Games, Spaceship mode, lyrics and music videos are unlocked.") }
                    j.optString("reason") == "used" -> false to tr("This code is already used on the maximum number of phones.")
                    else -> false to tr("That code isn't valid. Check it and try again.")
                }
            } catch (e: Exception) { false to tr("Couldn't check the code. Check the connection and try again.") }
            Net.main.post { done(ok, msg) }
        }
    }
}
