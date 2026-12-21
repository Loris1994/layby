package app.layby

import android.annotation.SuppressLint
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.app.NotificationCompat

/** A game shown on the car screen and played with the phone as the controller. */
data class Game(val id: String, val title: String, val blurb: String, val mode: String, val color: Int, val icon: String = "🎮", val genre: String = ARCADE) {
    companion object {
        /** Controller layouts on the phone. */
        const val DPAD = "dpad"     // D-pad + A/B
        const val STICK = "stick"   // analogue stick + A/B
        const val TILT = "tilt"     // hold the phone like a wheel + A/B
        const val CARDS = "cards"   // your hand of cards on the phone, the table on the car
        const val RETRO = "retro"   // a console pad: D-pad, A/B, L/R, Start/Select

        /** Groups on the phone's game picker, in this order. */
        const val ONLINE = "online"; const val CARD = "card"; const val ARCADE = "arcade"; const val BOARD = "board"; const val CONSOLE = "console"
        val GENRES = listOf(ONLINE, CARD, ARCADE, BOARD, CONSOLE)
        fun genreTitle(g: String) = when (g) { ONLINE -> tr("Play online"); CARD -> tr("Card games"); BOARD -> tr("Board games"); CONSOLE -> tr("Retro console"); else -> tr("Arcade") }
    }
}

object Games {
    val ALL = listOf(
        // The flagship: first on the list and shown big at the top of the phone's game picker.
        Game("kart", tr("Layby Grand Prix"), tr("Kart racing on 5 circuits. Cup, computer rivals, or online with up to 4 phones."), Game.TILT, 0xFFE4372E.toInt(), "🏁", Game.ARCADE),
        Game("online", tr("Online · Four in a row"), tr("Challenge Layby players anywhere, live."), Game.DPAD, 0xFF5A1050.toInt(), "🔴", Game.ONLINE),
        Game("onlinebriscola", tr("Online · Briscola"), tr("Briscola against a real person. Each hand on its own phone."), Game.CARDS, 0xFF2D6A4F.toInt(), "🃏", Game.ONLINE),
        Game("burraco", tr("Burraco"), tr("The Italian rummy, for 2 or 4. Against the computer or online."), Game.CARDS, 0xFF7A1F3D.toInt(), "♠️", Game.CARD),
        Game("briscola", tr("Briscola"), tr("The Italian card game. Your hand is on the phone."), Game.CARDS, 0xFF1E6B3A.toInt(), "🪙", Game.CARD),
        Game("racer", tr("Tilt racer"), tr("Steer by turning the phone. A boost, B brake."), Game.TILT, 0xFFE94560.toInt(), "🏎️", Game.ARCADE),
        Game("tanks", tr("Tank duel"), tr("Stick to drive, A to fire. First to 5."), Game.STICK, 0xFF3C7A3A.toInt(), "💥", Game.ARCADE),
        Game("fourrow", tr("Four in a row"), tr("Beat the computer. ◀ ▶ and A."), Game.DPAD, 0xFF1F3FA8.toInt(), "🟡", Game.BOARD),
        Game("snake", "Snake", tr("The classic. D-pad to turn."), Game.DPAD, 0xFF1D8A4A.toInt(), "🐍", Game.ARCADE),
        Game("scores", tr("High scores"), tr("The world's best at Snake and Tilt racer: today, this week, month and year."), Game.DPAD, 0xFF8A6D00.toInt(), "🏆", Game.ARCADE),
        Game("retro", tr("Retro console"), tr("Your own NES, Game Boy and GBA games."), Game.RETRO, 0xFF4B2A8A.toInt(), "👾", Game.CONSOLE),
    )
    fun byId(id: String?) = ALL.firstOrNull { it.id == id }
    /** Games a friend can be asked to play (online). */
    val PINGABLE = listOf("onlinebriscola", "online", "burraco", "kart")

    /** Your name in the online lobby (letters, numbers and spaces, 3–16), and a random id that never changes. */
    fun onlineName(c: Context): String = Prefs.sp(c).getString("online_name", null) ?: ("Player " + onlineId(c).takeLast(3).uppercase())
    fun setOnlineName(c: Context, n: String) { Prefs.sp(c).edit().putString("online_name", n).apply(); Hub.nameChanged() }
    fun cleanName(n: String): String? = n.trim().replace(Regex("\\s+"), " ").takeIf { it.length in 3..16 && it.all { ch -> ch.isLetterOrDigit() || ch == ' ' } }
    fun onlineId(c: Context): String {
        val sp = Prefs.sp(c)
        return sp.getString("online_id", null) ?: ("p" + java.util.UUID.randomUUID().toString().replace("-", "").take(12)).also { sp.edit().putString("online_id", it).apply() }
    }
}

/**
 * What the phone's controller is doing right now, and which game is on the car. The phone and the car screen
 * are the same app on the same phone, so this is shared directly: no pairing, no network.
 */
object GameInput {
    @Volatile var x = 0f; @Volatile var y = 0f
    @Volatile var a = false; @Volatile var b = false
    /** Retro pad's other buttons: X 1, Y 2, L 4, R 8, Start 16, Select 32. */
    @Volatile var k = 0
    /** The game on the car screen (null = none). The controller follows it. */
    @Volatile var current: Game? = null
        private set
    val listeners = mutableSetOf<() -> Unit>()      // input changed
    val gameListeners = mutableSetOf<() -> Unit>()  // game started / stopped
    /** Set by the controller screen: vibrate the phone. */
    var rumble: ((Int) -> Unit)? = null
    /** Set by the car screen: start a game chosen on the phone. False if Layby isn't on the car. */
    var startOnCar: ((Game) -> Boolean)? = null

    /** Card games: what the game wants the phone to show (JSON), and the way to answer it. */
    @Volatile var phoneState: String? = null
        private set
    val stateListeners = mutableSetOf<() -> Unit>()
    var sendToCar: ((String) -> Unit)? = null
    /** Set just before an online game starts with a friend: their online id, and whether we invite (true) or wait for their invite. */
    var playWith: Pair<String, Boolean>? = null

    fun setPhoneState(json: String?) { phoneState = json; stateListeners.toList().forEach { it() } }

    fun set(x: Float = this.x, y: Float = this.y, a: Boolean = this.a, b: Boolean = this.b, k: Int = this.k) {
        this.x = x.coerceIn(-1f, 1f); this.y = y.coerceIn(-1f, 1f); this.a = a; this.b = b; this.k = k
        listeners.toList().forEach { it() }
    }

    fun setGame(g: Game?) {
        current = g; set(0f, 0f, false, false, 0)
        gameListeners.toList().forEach { it() }
    }
}

/** "Your phone is the controller": a notification that opens the controller when a game starts on the car. */
object GameNotify {
    private const val CH = "games"
    fun show(c: Context, g: Game) {
        val nm = c.getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) nm.createNotificationChannel(NotificationChannel(CH, tr("Games controller"), NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(c, 3, Intent(c, ControllerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(c, CH)
            .setSmallIcon(R.drawable.ms_games)
            .setContentTitle(tr("%1\$s is on the car screen", g.title))
            .setContentText(tr("Tap to use your phone as the controller"))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi).setAutoCancel(true)
            .build()
        try { nm.notify(31, n) } catch (_: SecurityException) {}
    }
    fun hide(c: Context) { try { c.getSystemService(NotificationManager::class.java).cancel(31) } catch (_: Exception) {} }
}

/** Car screen: the list of games, and the game itself (an HTML5 game in a web view, fed by the phone controller). */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
class GamesView(ctx: Context) : FrameLayout(ctx) {
    private val list = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL; setPadding(dp(20), dp(14), dp(20), dp(14)) }
    private var web: WebView? = null
    private var lastPush = 0L
    private val push = Runnable { sendInput() }
    private val inputListener: () -> Unit = {
        // At most ~60 updates a second to the game; the last value always gets through.
        val now = System.currentTimeMillis()
        removeCallbacks(push)
        if (now - lastPush > 16) post(push) else postDelayed(push, 16)
    }

    init {
        setBackgroundColor(0xFF070A14.toInt())
        addView(android.widget.ScrollView(ctx).apply { addView(list) }, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        GameInput.startOnCar = { g -> post { play(g) }; true }
        renderList()
    }

    val playing: Boolean get() = web?.visibility == VISIBLE

    private fun renderList() {
        list.removeAllViews()
        list.addView(TextView(context).apply { text = tr("Games"); textSize = 24f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) })
        lockMsg?.let { m ->
            list.addView(TextView(context).apply {
                text = "🔒  $m"; textSize = 16f; setTextColor(Color.WHITE)
                setPadding(dp(16), dp(14), dp(16), dp(14))
                background = GradientDrawable().apply { setColor(0xFF5A1050.toInt()); cornerRadius = dp(14).toFloat() }
            }, LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply { setMargins(dp(5), dp(8), dp(5), dp(8)) })
        }
        list.addView(TextView(context).apply {
            text = tr("Your phone is the controller: pick a game here, then tap the notification on the phone (or open Layby › Games on the phone).")
            textSize = 13f; setTextColor(0xFF9C9EAD.toInt()); setPadding(0, dp(4), 0, dp(10))
        })
        Games.ALL.chunked(2).forEach { pair ->
            val row = LinearLayout(context)
            pair.forEach { g ->
                row.addView(LinearLayout(context).apply {
                    orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL
                    setPadding(dp(16), dp(12), dp(16), dp(12))
                    background = GradientDrawable().apply { setColor(g.color); cornerRadius = dp(14).toFloat() }
                    addView(TextView(context).apply { text = g.title; textSize = 18f; setTextColor(Color.WHITE); setTypeface(typeface, Typeface.BOLD) })
                    addView(TextView(context).apply { text = g.blurb; textSize = 12f; setTextColor(0xDDFFFFFF.toInt()) })
                    setOnClickListener { play(g) }
                }, LinearLayout.LayoutParams(0, dp(86), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) })
            }
            if (pair.size == 1) row.addView(android.view.View(context), LinearLayout.LayoutParams(0, dp(86), 1f))
            list.addView(row)
        }
    }

    /** Shown instead of the list when a game can't start (Premium), until the list is opened again. */
    private var lockMsg: String? = null

    fun clearLock() { if (lockMsg != null) { lockMsg = null; renderList() } }

    fun showLocked(msg: String) {
        stopGame()
        lockMsg = msg
        renderList()
    }

    fun play(g: Game) {
        val retro = g.mode == Game.RETRO
        val free = g.id == "scores" // looking at the boards isn't a game
        if (retro && !Premium.unlocked(context)) {
            showLocked(tr("The retro console is a thank-you for supporting Layby: on your phone, open Layby › Help & settings › Layby Premium."))
            return
        }
        if (!retro && !free && !Premium.canPlay(context)) {
            showLocked(tr("You've played today's free game.") + "\n\n" + tr("Games are a thank-you for supporting Layby: on your phone, open Layby › Help & settings › Layby Premium."))
            return
        }
        lockMsg = null
        // The free game of the day counts only once you've really played (a minute), not for opening a game and leaving.
        removeCallbacks(chargeFree); if (!retro && !free) postDelayed(chargeFree, 60_000)
        val w = web ?: WebView(context).also { v ->
            v.settings.javaScriptEnabled = true
            v.settings.domStorageEnabled = true
            v.settings.mediaPlaybackRequiresUserGesture = false
            v.webViewClient = RetroClient(context); v.webChromeClient = WebChromeClient()
            v.addJavascriptInterface(Bridge, "LaybyGame")
            v.setBackgroundColor(Color.BLACK)
            addView(v, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            web = v
        }
        w.visibility = VISIBLE
        GameInput.setPhoneState(null)
        GameInput.sendToCar = { json -> post { web?.evaluateJavascript("typeof L!=='undefined'&&L.fromPhone($json)", null) } }
        val enc = { s: String -> java.net.URLEncoder.encode(s, "UTF-8") }
        val with = GameInput.playWith?.let { (id, host) -> "&with=${enc(id)}&host=${if (host) 1 else 0}" } ?: ""
        GameInput.playWith = null
        Bridge.app = context.applicationContext
        RetroClient.active = retro
        val base = if (retro) "${RetroClient.ORIGIN}/assets/games/retro/retro.html" else "file:///android_asset/games/${g.id}.html"
        w.loadUrl("$base?lang=${L10n.lang}&pid=${Games.onlineId(context)}&name=${enc(Games.onlineName(context))}&me=${Friends.myCode(context)}$with")
        Hub.setBusy(true)
        GameInput.listeners += inputListener
        GameInput.setGame(g)
        GameNotify.show(context, g)
        Stats.track(context, "game_start", mapOf("game" to g.id))
    }

    /** Back: from a game to the list. False when already on the list. */
    fun back(): Boolean {
        if (!playing) return false
        stopGame(); return true
    }

    private val chargeFree = Runnable { Premium.useFreeGame(context) }

    fun stopGame() {
        removeCallbacks(chargeFree)
        // Online games say goodbye first, so the other player isn't left waiting.
        web?.apply { val w = this; evaluateJavascript("window.onLaybyExit&&onLaybyExit()", null); visibility = GONE; postDelayed({ if (!playing) w.loadUrl("about:blank") }, 250) }
        GameInput.listeners -= inputListener
        GameInput.sendToCar = null
        GameInput.setPhoneState(null)
        Hub.setBusy(false)
        if (GameInput.current != null) GameInput.setGame(null)
        GameNotify.hide(context)
    }

    private fun sendInput() {
        lastPush = System.currentTimeMillis()
        val w = web ?: return
        w.evaluateJavascript("typeof L!=='undefined'&&L.input(${GameInput.x},${GameInput.y},${GameInput.a},${GameInput.b},${GameInput.k})", null)
    }

    override fun onDetachedFromWindow() {
        stopGame()
        if (GameInput.startOnCar != null) GameInput.startOnCar = null
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        GameInput.startOnCar = { g -> post { (parent as? CarUi)?.showGames(); if (visibility == VISIBLE) play(g) }; true }
    }

    private object Bridge {
        @Volatile var app: Context? = null
        @JavascriptInterface fun score(game: String, value: Int) { app?.let { Scores.submit(it, game, value) } }
        @JavascriptInterface fun roms(): String = app?.let { Retro.json(it) } ?: "[]"
        @JavascriptInterface fun saveState(file: String, b64: String) { app?.let { Retro.saveState(it, file, b64) } }
        @JavascriptInterface fun loadState(file: String): String = app?.let { Retro.loadState(it, file) } ?: ""
        @JavascriptInterface fun rumble(ms: Int) { Net.main.post { GameInput.rumble?.invoke(ms.coerceIn(5, 600)) } }
        @JavascriptInterface fun toPhone(json: String) { if (json.length < 20000) Net.main.post { GameInput.setPhoneState(json) } }
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
}

/**
 * Games load from Layby's own files. The retro console runs on a private "https://appassets…" address so its
 * emulator can load its files and the user's game files (from Layby's storage) like a normal web page.
 * Nothing on that page may reach the internet.
 */
class RetroClient(private val c: Context) : WebViewClient() {
    companion object {
        const val ORIGIN = "https://appassets.androidplatform.net"
        /** True while the retro console is the page (set on the main thread; requests arrive on other threads). */
        @Volatile var active = false
    }
    private val loader = androidx.webkit.WebViewAssetLoader.Builder()
        .addPathHandler("/assets/", androidx.webkit.WebViewAssetLoader.AssetsPathHandler(c))
        .addPathHandler("/roms/", androidx.webkit.WebViewAssetLoader.InternalStoragePathHandler(c, Retro.dir(c)))
        .build()

    override fun shouldInterceptRequest(view: WebView, req: android.webkit.WebResourceRequest): android.webkit.WebResourceResponse? {
        val u = req.url
        if (u.host == "appassets.androidplatform.net") return loader.shouldInterceptRequest(u)
            ?: android.webkit.WebResourceResponse("text/plain", "utf-8", 404, "Not found", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
        // Pages on the private address stay offline.
        return if (active && (u.scheme == "http" || u.scheme == "https"))
            android.webkit.WebResourceResponse("text/plain", "utf-8", 403, "Blocked", emptyMap(), java.io.ByteArrayInputStream(ByteArray(0)))
        else null
    }
}
