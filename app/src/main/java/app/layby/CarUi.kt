package app.layby

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.widget.Button
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextClock
import android.widget.TextView
import java.net.URLEncoder
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale

/** Everything drawn on the car screen: home (match card, continue watching, apps), the browser, and the driving cover. */
@SuppressLint("ViewConstructor")
class CarUi(ctx: Context, private val withToolbar: Boolean = false) : FrameLayout(ctx) {

    val web = WebView(ctx)
    private val tv = app.layby.tv.TvView(ctx) { url, desk -> open(url, desk) }.apply { visibility = GONE }
    private val home = ScrollView(ctx)
    /** Calm moving background behind the home screen (switch on the phone: Car screen → Moving background). */
    private val ambient = AmbientView(ctx) { home.visibility == VISIBLE && cover.visibility != VISIBLE && AmbientView.isOn(context) }
    private val homeContent = LinearLayout(ctx).apply { orientation = LinearLayout.VERTICAL }
    // Declared before the init block that registers it (Kotlin sets properties in order).
    private val watchListener: () -> Unit = { if (home.visibility == VISIBLE) rebuildHome() }
    private val fullscreen = FrameLayout(ctx).apply { setBackgroundColor(Color.BLACK); visibility = GONE }
    private val nowPlaying = TextView(ctx)
    private val spotifyCard = buildSpotifyCard() // must be created before the cover that contains it
    private val cover = buildDrivingCover()
    private val banner = TextView(ctx)
    /**
     * Thin bar above web pages. Android Auto always draws its own round button at the top right (the
     * template requires one); the bar keeps it from covering the page's own buttons, like YouTube's search.
     */
    private val webBar = LinearLayout(ctx)
    private val webBarTitle = TextView(ctx)
    private val saver = ScreensaverView(ctx) { showHome() }.apply { visibility = GONE }
    private val mirror = FrameLayout(ctx).apply { setBackgroundColor(Color.BLACK); visibility = GONE }
    private val mirrorHint = TextView(ctx)
    /** Keeps the Spotify lyrics screen inside the part of the car screen that is really visible (split screen). */
    fun setVisibleInsets(l: Int, t: Int, r: Int, b: Int) = lyrics.setVisibleInsets(l, t, r, b)

    private val lyrics = LyricsView(ctx).apply { visibility = GONE; onOpenSpotifyApp = { showMirror(NowPlaying.SPOTIFY) } }
    private val books = BooksView(ctx).apply { visibility = GONE }
    private val videos = VideosView(ctx).apply { visibility = GONE }
    private val media = MediaView(ctx).apply { visibility = GONE }
    private val ship = SpaceshipView(ctx).apply { visibility = GONE }
    private val games = GamesView(ctx).apply { visibility = GONE }
    private val expanded = HashSet<String>()

    // The left sidebar can be hidden to give the screen (above all videos) the whole width. A small tab on the edge
    // brings it back; it fades after a few seconds so it doesn't sit on the picture.
    private val shifted = ArrayList<View>()
    private lateinit var sidebarView: View
    private val sidebarTab = TextView(ctx)
    private var sidebarOpen = true
    private val dimTab = Runnable { sidebarTab.alpha = 0.3f }

    private var fsCallback: WebChromeClient.CustomViewCallback? = null
    private var desktop = false
    private var lastWidth = 0

    init {
        setBackgroundColor(BG)
        WebSetup.configure(web, ctx.applicationContext)
        web.addJavascriptInterface(CarKeys, "LaybyCarKeys") // tapping a text box opens the car keyboard
        web.webViewClient = CarHubWebClient()
        web.webChromeClient = CarHubChromeClient(::showFullscreen, ::hideFullscreen)
        web.setBackgroundColor(Color.BLACK)
        home.setBackgroundColor(BG)
        home.addView(homeContent, FrameLayout.LayoutParams(MATCH, WRAP))

        banner.apply {
            text = tr("Speed not available — watch only when parked")
            setTextColor(Color.WHITE); textSize = 12f
            setBackgroundColor(0xCC8A6D00.toInt()); setPadding(dp(10), dp(4), dp(10), dp(4))
            visibility = GONE
        }

        // Content sits to the right of the sidebar, which is always visible.
        fun content() = FrameLayout.LayoutParams(MATCH, MATCH).apply { leftMargin = dp(SIDEBAR_DP) }
        addView(web, content().apply { topMargin = dp(WEB_BAR_DP) })
        webBar.apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(BG)
            setPadding(dp(16), 0, dp(16), 0)
            addView(webBarTitle.apply { setTextColor(0xFFB8B8C8.toInt()); textSize = 15f; maxLines = 1; ellipsize = TextUtils.TruncateAt.END },
                LinearLayout.LayoutParams(0, WRAP, 1f))
            // Space on the right is left empty on purpose: that's where Android Auto's button sits.
            addView(View(ctx), LinearLayout.LayoutParams(dp(90), 1))
        }
        addView(webBar, FrameLayout.LayoutParams(MATCH, dp(WEB_BAR_DP)).apply { leftMargin = dp(SIDEBAR_DP) })
        // The moving background sits between the web page and the see-through home screen, and is shown only
        // together with home: it used to stay up after leaving home and covered every web page.
        addView(ambient, content())
        addView(home, content())
        addView(tv, content())
        addView(fullscreen, content())
        buildMirror()
        addView(mirror, content())
        addView(saver, content()) // tap anywhere to leave
        addView(lyrics, content())
        addView(books, content())
        addView(videos, content())
        addView(media, content())
        addView(ship, content())
        addView(games, content())
        sidebarView = buildSidebar()
        addView(sidebarView, FrameLayout.LayoutParams(dp(SIDEBAR_DP), MATCH, Gravity.START))
        sidebarTab.apply {
            gravity = Gravity.CENTER; setTextColor(Color.WHITE); textSize = 26f; setTypeface(typeface, Typeface.BOLD)
            background = rounded(0xAA000000.toInt(), dp(10).toFloat())
            contentDescription = tr("Show or hide the buttons")
            setOnClickListener { setSidebar(!sidebarOpen) }
        }
        addView(sidebarTab, FrameLayout.LayoutParams(dp(34), dp(96), Gravity.START or Gravity.CENTER_VERTICAL))
        shifted.addAll(listOf(web, webBar, ambient, home, tv, fullscreen, mirror, saver, lyrics, books, videos, media, ship, games))
        sidebarOpen = Prefs.sp(ctx).getBoolean("sidebar_open", true)
        applySidebar()
        addView(banner, FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(8), dp(8)) })
        addView(cover, FrameLayout.LayoutParams(MATCH, MATCH))

        WatchStore.onChange = watchListener
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w != lastWidth) { lastWidth = w; post { rebuildHome() } }
    }

    // ---------- navigation ----------

    fun open(url: String, desktopMode: Boolean) {
        Stats.track(context, "service_open", mapOf("service" to Stats.serviceName(url)))
        exitFullscreen()
        hideSaver()
        hideMirror()
        hideLyrics()
        hideBooks(pause = true)
        hideVideos()
        hideMedia()
        hideShip()
        hideGames()
        tv.leave(); tv.visibility = GONE
        desktop = Sites.desktopFor(url, desktopMode)
        webBarTitle.text = Sites.forUrl(context, url)?.name ?: Site.baseHost(url)
        WebSetup.setDesktop(web, desktop)
        WebSetup.load(web, url)
        showWeb()
    }

    fun open(site: Site) = open(site.url, site.desktop)

    /** Live TV section. Pauses any web video so the two don't play at once. */
    fun showTv() {
        Stats.track(context, "feature_open", mapOf("feature" to "live_tv"))
        exitFullscreen()
        hideSaver()
        hideMirror()
        hideLyrics()
        hideBooks(pause = true)
        hideVideos()
        hideMedia()
        hideShip()
        hideGames()
        web.evaluateJavascript(Js.PAUSE_ALL, null)
        home.visibility = GONE
        ambient.visibility = GONE
        tv.visibility = VISIBLE
        tv.render()
    }

    fun showHome() {
        exitFullscreen()
        hideMirror()
        hideSaver()
        hideLyrics()
        hideBooks(pause = false) // the reading carries on, like a radio
        hideVideos()
        hideMedia()
        hideShip()
        hideGames()
        tv.leave() // no Live TV running unseen behind the home screen
        tv.visibility = GONE
        rebuildHome()
        home.visibility = VISIBLE // the page keeps playing underneath
        syncAmbient()
    }

    /** The moving background shows only together with the home screen (it would cover web pages otherwise). */
    private fun syncAmbient() {
        ambient.visibility = if (home.visibility == VISIBLE && AmbientView.isOn(context)) VISIBLE else GONE
    }

    /**
     * Leaves a page's full-screen video and tells the page, so the video is back in its place when you return.
     * (Only hiding it left the page "stuck" in full screen: coming back showed a black video.)
     */
    private fun exitFullscreen() {
        val cb = fsCallback
        hideFullscreen()
        try { cb?.onCustomViewHidden() } catch (_: Exception) {}
    }

    private fun showWeb() {
        home.visibility = GONE
        ambient.visibility = GONE
        web.visibility = VISIBLE
    }

    fun back() {
        if (books.visibility == VISIBLE) { if (!books.back()) showHome(); return }
        if (videos.visibility == VISIBLE) { if (!videos.back()) showHome(); return }
        if (media.visibility == VISIBLE) { if (!media.back()) showHome(); return }
        if (ship.visibility == VISIBLE) { showHome(); return }
        if (games.visibility == VISIBLE) { if (!games.back()) showHome(); return }
        if (lyrics.visibility == VISIBLE) { if (!lyrics.back()) showHome(); return }
        if (mirror.visibility == VISIBLE || saver.visibility == VISIBLE || lyrics.visibility == VISIBLE) { showHome(); return }
        if (tv.visibility == VISIBLE) { if (!tv.back()) showHome(); return }
        when {
            fullscreen.visibility == VISIBLE -> { fsCallback?.onCustomViewHidden(); hideFullscreen() }
            home.visibility == VISIBLE -> if (web.url != null) showWeb()
            web.canGoBack() -> web.goBack()
            else -> showHome()
        }
    }

    /** Back from the car's controls. Returns false when there's nothing to go back to (so the app can close). */
    fun handleBack(): Boolean {
        if (mirror.visibility == VISIBLE || saver.visibility == VISIBLE || lyrics.visibility == VISIBLE || books.visibility == VISIBLE || videos.visibility == VISIBLE || media.visibility == VISIBLE || ship.visibility == VISIBLE || games.visibility == VISIBLE || tv.visibility == VISIBLE) { back(); return true }
        if (fullscreen.visibility != VISIBLE && home.visibility == VISIBLE && web.url == null) return false
        if (fullscreen.visibility != VISIBLE && home.visibility == VISIBLE) return false
        back()
        return true
    }

    private fun sidebarPx() = if (sidebarOpen) dp(SIDEBAR_DP) else 0

    private fun setSidebar(open: Boolean) {
        sidebarOpen = open
        Prefs.sp(context).edit().putBoolean("sidebar_open", open).apply()
        applySidebar()
        post { if (home.visibility == VISIBLE) rebuildHome() }
    }

    private fun applySidebar() {
        val m = sidebarPx()
        shifted.forEach { v -> (v.layoutParams as? LayoutParams)?.let { if (it.leftMargin != m) { it.leftMargin = m; v.layoutParams = it } } }
        sidebarView.visibility = if (sidebarOpen) VISIBLE else GONE
        sidebarTab.text = if (sidebarOpen) "‹" else "›"
        (sidebarTab.layoutParams as? LayoutParams)?.let { it.leftMargin = m; sidebarTab.layoutParams = it }
        sidebarTab.alpha = 0.7f
        sidebarTab.removeCallbacks(dimTab)
        if (!sidebarOpen) sidebarTab.postDelayed(dimTab, 4000)
    }

    /** Icon sidebar on the left, like Android Auto's own: Home, Back, Keyboard, Fill screen, Reload. */
    private fun buildSidebar(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_HORIZONTAL
        setBackgroundColor(0xFF0A0A10.toInt())
        setPadding(0, dp(10), 0, dp(10))
        fun icon(res: Int, onClick: () -> Unit) = ImageView(context).apply {
            setImageResource(res)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            setPadding(dp(14), dp(14), dp(14), dp(14))
            background = rounded(0xFF1C1C26.toInt(), dp(16).toFloat())
            setOnClickListener { onClick() }
        }
        fun add(v: View) = addView(v, LinearLayout.LayoutParams(dp(56), dp(56)).apply { topMargin = dp(8); bottomMargin = dp(8) })
        add(icon(R.drawable.ic_home) { showHome() })
        add(icon(R.drawable.ic_tv) { showTv() })
        add(icon(R.drawable.ic_back) { back() })
        add(icon(R.drawable.ic_keyboard) { CarController.openKeyboard?.invoke() })
        add(icon(R.drawable.ic_fill) { toggleFill() }.apply { setOnLongClickListener { moveFill(); true } })
        add(icon(R.drawable.ic_reload) { if (home.visibility != VISIBLE) web.reload() })
    }

    /** Fill button: the page's video fills the screen (tap again to undo). Hold it to move the picture. */
    fun toggleFill() {
        if (home.visibility != VISIBLE) web.evaluateJavascript(Js.fillVideo("toggle", fillPos(), tr("Full video · hold the button to move it")), null)
    }

    /** Hold the fill button: the filled video moves centre → left → right (for a passenger in the back). */
    fun moveFill() {
        if (home.visibility == VISIBLE) return
        val next = when (fillPos()) { "center" -> "left"; "left" -> "right"; else -> "center" }
        Prefs.sp(context).edit().putString("fill_pos", next).apply()
        val label = when (next) { "left" -> tr("Video on the left"); "right" -> tr("Video on the right"); else -> tr("Video in the centre") }
        web.evaluateJavascript(Js.fillVideo("move", next, label), null)
    }

    /** The audio delay setting changed on the phone: apply it to the page playing now, without reloading. */
    fun applyAudioDelay(ms: Int) { web.evaluateJavascript(Js.audioDelay(ms), null) }

    private fun fillPos() = Prefs.sp(context).getString("fill_pos", "center") ?: "center"

    /** Where a car swipe should start on the current screen, or null for "where the last tap was". */
    fun scrollTarget(lastX: Float, lastY: Float): android.graphics.PointF? {
        if (lyrics.visibility == VISIBLE) return lyrics.scrollTarget()
        // Books: the middle (the book's page). Elsewhere (home, web pages, Live TV): where you last tapped, so
        // rows that scroll sideways still work, unless that was the sidebar, whose buttons don't scroll.
        val centre = android.graphics.PointF((sidebarPx() + width) / 2f, height / 2f)
        if (fullscreen.visibility == VISIBLE) return null
        if (books.visibility == VISIBLE || videos.visibility == VISIBLE || media.visibility == VISIBLE) return centre
        return if (lastX < sidebarPx()) centre else null
    }

    fun typeText(text: String) {
        if (books.visibility == VISIBLE) { books.search(text); return }
        if (lyrics.visibility == VISIBLE) { if (!lyrics.typeIntoVideo(text)) lyrics.search(text); return }
        if (tv.visibility == VISIBLE) { tv.search(text.trim()); return }
        if (home.visibility == VISIBLE || web.url == null) { openTyped(text); return }
        web.evaluateJavascript(Js.typeInto(text)) { r -> if (r != "true") openTyped(text) }
    }

    private fun openTyped(text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val q = URLEncoder.encode(t, "UTF-8")
        when {
            t.startsWith("http://") || t.startsWith("https://") -> open(t, desktop)
            !t.contains(' ') && t.contains('.') -> open("https://$t", desktop)
            (web.url ?: "").contains("youtube.") -> open("https://m.youtube.com/results?search_query=$q", false)
            else -> open("https://www.google.com/search?q=$q", desktop)
        }
    }

    private fun showFullscreen(view: View, cb: WebChromeClient.CustomViewCallback) {
        fullscreen.removeAllViews()
        fullscreen.addView(view, FrameLayout.LayoutParams(MATCH, MATCH))
        fullscreen.visibility = VISIBLE
        fsCallback = cb
    }

    private fun hideFullscreen() {
        fullscreen.removeAllViews()
        fullscreen.visibility = GONE
        fsCallback = null
    }

    // ---------- driving ----------

    private var isDriving = false

    fun setDriving(driving: Boolean) {
        isDriving = driving
        spotifyCard.visibility = if (Spotify.isInstalled(context)) VISIBLE else GONE
        nowPlaying.text = web.title?.takeIf { web.url != null } ?: ""
        // Spaceship mode turns into a calm drive view (speed, heading, odometer, fuel…) instead of being covered.
        ship.setDriving(driving)
        // The drive view is free while moving; once parked, the full cockpit needs Premium (or an earlier Layby).
        if (!driving && ship.visibility == VISIBLE && !Premium.shipIncluded(context)) showShip()
        if (driving) hideGames() // games are for when you're parked
        cover.visibility = if (driving && ship.visibility != VISIBLE) VISIBLE else GONE
    }

    private var bannerShown = false

    /** Shows the "speed not available" note once for 8 seconds, instead of covering the page. */
    fun setSpeedUnknown(unknown: Boolean) {
        if (!unknown) { banner.visibility = GONE; return }
        if (bannerShown) return
        bannerShown = true
        banner.visibility = VISIBLE
        postDelayed({ banner.visibility = GONE }, 8000)
    }

    /**
     * Shown while the car is moving.
     * Top half: keep listening to what's playing here (clock, title, Play/Pause).
     * Bottom half: switch to Spotify instead.
     */
    private fun buildDrivingCover(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        setBackgroundColor(Color.BLACK)
        isClickable = true // swallow taps so the page underneath can't be used
        visibility = GONE

        // --- top half: continue the stream ---
        addView(LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            addView(TextClock(context).apply {
                format24Hour = "HH:mm"; format12Hour = "HH:mm"
                textSize = 48f; setTextColor(Color.WHITE); gravity = Gravity.CENTER
            })
            addView(nowPlaying.apply {
                textSize = 18f; setTextColor(0xFFDDDDDD.toInt()); gravity = Gravity.CENTER
                maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(dp(24), dp(2), dp(24), dp(2))
            })
            addView(TextView(context).apply {
                text = tr("Picture hidden while driving — sound keeps playing")
                textSize = 12f; setTextColor(0xFF888888.toInt()); gravity = Gravity.CENTER
            })
            addView(Button(context).apply {
                text = tr("▶❚❚  Keep listening · Play / Pause"); textSize = 18f; isAllCaps = false
                setTextColor(Color.WHITE)
                background = rounded(0xFF2A2A3A.toInt(), dp(14).toFloat())
                setPadding(dp(28), dp(12), dp(28), dp(12))
                setOnClickListener { mediaPlayPause(null) }
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(10) })
            addView(Button(context).apply {
                text = tr("Drive view · speed, heading, odometer"); textSize = 15f; isAllCaps = false
                setTextColor(Color.WHITE)
                background = rounded(0xFF26304A.toInt(), dp(14).toFloat())
                setPadding(dp(22), dp(8), dp(22), dp(8))
                setOnClickListener { showShip(); setDriving(isDriving) }
            }, LinearLayout.LayoutParams(WRAP, WRAP).apply { topMargin = dp(8) })
        }, LinearLayout.LayoutParams(MATCH, 0, 1f))

        // --- bottom half: open Spotify instead ---
        addView(spotifyCard, LinearLayout.LayoutParams(MATCH, 0, 1f).apply { setMargins(dp(16), dp(8), dp(16), dp(16)) })
    }

    private fun buildSpotifyCard(): View =
        LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            background = rounded(0xFF1DB954.toInt(), dp(18).toFloat())
            addView(TextView(context).apply {
                text = tr("♫  Switch to Spotify")
                textSize = 28f; setTypeface(typeface, Typeface.BOLD); setTextColor(Color.BLACK); gravity = Gravity.CENTER
            })
            addView(TextView(context).apply {
                text = tr("Pauses this and plays your Spotify on the car screen")
                textSize = 14f; setTextColor(0xFF0B3D1E.toInt()); gravity = Gravity.CENTER
                setPadding(dp(16), dp(4), dp(16), 0)
            })
            setOnClickListener { CarController.switchToSpotify() }
        }

    /** Pauses every video/audio on the page. */
    fun pauseAll() { web.evaluateJavascript(Js.PAUSE_ALL, null); tv.leave(); books.pause(); videos.pause(); media.pause() }

    // ---------- car media buttons (steering wheel) and the driving overlay's Play/Pause ----------

    /** Play/pause what's on screen. [wantPlaying] null = toggle. */
    fun mediaPlayPause(wantPlaying: Boolean?) {
        when {
            lyrics.visibility == VISIBLE -> lyrics.playPause()
            videos.visibility == VISIBLE || videos.isPlaying -> if (wantPlaying == null) videos.playPause() else videos.setPlaying(wantPlaying)
            media.visibility == VISIBLE || media.isPlaying -> if (wantPlaying == null) media.playPause() else media.setPlaying(wantPlaying)
            tv.visibility == VISIBLE && tv.isPlaying -> tv.playPause()
            books.isPlaying || books.visibility == VISIBLE -> books.playPause()
            else -> web.evaluateJavascript(when (wantPlaying) { true -> Js.PLAY; false -> Js.PAUSE_ALL; null -> Js.PLAY_PAUSE }, null)
        }
    }

    /** Next / previous: 30 s forward or 10 s back in a video; the next or previous chapter in an audiobook. */
    fun mediaSkip(forward: Boolean) {
        when {
            lyrics.visibility == VISIBLE -> lyrics.skipVideo(forward) // the song video, if it's up
            videos.visibility == VISIBLE || videos.isPlaying -> videos.seekBy(if (forward) 30_000 else -10_000)
            media.visibility == VISIBLE || media.isPlaying -> media.seekBy(if (forward) 30_000 else -10_000)
            books.isPlaying || books.visibility == VISIBLE -> books.skip(forward)
            tv.visibility == VISIBLE -> {}
            else -> web.evaluateJavascript(Js.seekBy(if (forward) 30 else -10), null)
        }
    }

    /** Whether something of Layby's is playing, and its title, for the car's media buttons. */
    fun mediaStatus(cb: (Boolean, String) -> Unit) {
        when {
            lyrics.visibility == VISIBLE && lyrics.videoIsPlaying -> cb(true, tr("Song video"))
            lyrics.visibility == VISIBLE -> cb(false, "") // Spotify has its own buttons
            videos.isPlaying -> cb(true, videos.title)
            media.isPlaying -> cb(true, media.title)
            tv.visibility == VISIBLE && tv.isPlaying -> cb(true, tr("Live TV"))
            books.isPlaying -> cb(true, "Audiobook")
            web.url == null -> cb(false, "")
            else -> web.evaluateJavascript(Js.IS_PLAYING) { r -> cb(r == "true", web.title.orEmpty()) }
        }
    }

    /** Close any Live TV stream (the car screen is going away). */
    fun leaveTv() = tv.leave()

    // ---------- home screen ----------

    fun rebuildHome() {
        val c = context
        // See-through home screen when the moving background is on.
        val moving = AmbientView.isOn(c)
        syncAmbient()
        home.setBackgroundColor(if (moving) Color.TRANSPARENT else BG)
        homeContent.removeAllViews()
        homeContent.setPadding(dp(16), dp(12), dp(16), dp(16))

        // Header
        homeContent.addView(LinearLayout(c).apply {
            gravity = Gravity.CENTER_VERTICAL
            addView(label(tr("Layby"), 22f, bold = true), LinearLayout.LayoutParams(0, WRAP, 1f))
            addView(TextClock(c).apply { format24Hour = "HH:mm"; format12Hour = "HH:mm"; textSize = 20f; setTextColor(Color.WHITE) })
        })

        // A new version is out: a short note (installing happens on the phone, not while driving)
        Updates.check(c) { if (home.visibility == VISIBLE) rebuildHome() }
        Updates.available(c)?.let { up ->
            homeContent.addView(LinearLayout(c).apply {
                gravity = Gravity.CENTER_VERTICAL
                background = rounded(0xCC1E6B3A.toInt(), dp(12).toFloat())
                setPadding(dp(14), dp(8), dp(14), dp(8))
                addView(ImageView(c).apply { setImageResource(app.layby.R.drawable.ms_update) }, LinearLayout.LayoutParams(dp(22), dp(22)).apply { rightMargin = dp(10) })
                addView(label(tr("Layby %1\$s is out · open Layby on your phone to update", up.version), 14f), LinearLayout.LayoutParams(0, WRAP, 1f))
            }, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(8) })
        }

        // Next game of each followed team or competition (chosen on the phone: My teams)
        Follows.all(c).forEach { f ->
            val card = if (f.isF1) F1Schedule.next(c) { if (home.visibility == VISIBLE) rebuildHome() }?.let { f1Card(it, f) }
                else Fixtures.next(c, f) { if (home.visibility == VISIBLE) rebuildHome() }?.let { matchCard(it, f) }
            if (card != null) homeContent.addView(card, LinearLayout.LayoutParams(MATCH, WRAP).apply { topMargin = dp(10) })
        }

        // Continue watching
        val watched = WatchStore.all(c)
        if (watched.isNotEmpty()) {
            homeContent.addView(sectionTitle(tr("Continue watching")))
            val row = LinearLayout(c)
            watched.forEach { row.addView(posterTile(it)) }
            homeContent.addView(HorizontalScrollView(c).apply {
                isHorizontalScrollBarEnabled = false
                addView(row)
            })
        }

        // The tiles, grouped into sections (in the order chosen on the phone within each section)
        val sites = Sites.load(c)
        val cols = (width / dp(170)).coerceIn(2, 6)
        val apps = PhoneApps.chosenApps(context).associateBy { it.pkg }
        val sections = LinkedHashMap<String, MutableList<View>>()
        listOf(tr("Live TV"), tr("Streaming"), tr("My media"), tr("Games"), tr("Extras"), tr("Phone")).forEach { sections[it] = ArrayList() }
        Tiles.visible(c).forEach { t ->
            val (sec, v) = when {
                t.key == "b:tv" -> tr("Live TV") to liveTvTile()
                t.key.startsWith("s:") -> tr("Streaming") to sites.firstOrNull { it.url == t.key.removePrefix("s:") }?.let { appTile(it) }
                t.key == "b:media" -> tr("My media") to mediaTile()
                t.key == "b:games" -> tr("Games") to gamesTile()
                t.key == "b:spaceship" -> tr("Extras") to shipTile()
                t.key == "b:saver" -> tr("Extras") to saverTile()
                t.key == "b:spotify" -> tr("Phone") to spotifyTile()
                t.key == "b:books" -> tr("Phone") to booksTile()
                t.key == "b:videos" -> tr("Phone") to videosTile()
                t.key == "b:remoteplay" -> tr("Phone") to mirrorTile()
                t.key.startsWith("a:") -> tr("Phone") to apps[t.key.removePrefix("a:")]?.let { phoneAppTile(it) }
                else -> "" to null
            }
            if (v != null) sections[sec]?.add(v)
        }
        sections.forEach { (title, tiles) ->
            if (tiles.isEmpty()) return@forEach
            homeContent.addView(sectionTitle(title))
            tiles.chunked(cols).forEach { chunk ->
                val r = LinearLayout(c)
                chunk.forEach { t -> r.addView(t, LinearLayout.LayoutParams(0, dp(84), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }) }
                repeat(cols - chunk.size) { r.addView(View(c), LinearLayout.LayoutParams(0, dp(84), 1f).apply { setMargins(dp(5), dp(5), dp(5), dp(5)) }) }
                homeContent.addView(r)
            }
        }
    }

    private fun posterTile(e: WatchEntry): View {
        val c = context
        val site = Sites.load(c).firstOrNull { it.name == e.platform }
        val w = dp(120); val h = dp(178)
        return LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(w, WRAP).apply { rightMargin = dp(12) }

            val frame = FrameLayout(c).apply { background = rounded(0xFF2A2A3A.toInt(), dp(10).toFloat()); clipToOutline = true }
            // Title shown behind the poster in case there's no image.
            frame.addView(label(e.title, 13f, bold = true).apply { gravity = Gravity.CENTER; setPadding(dp(8), 0, dp(8), 0) }, FrameLayout.LayoutParams(MATCH, MATCH))
            frame.addView(ImageView(c).apply {
                scaleType = ImageView.ScaleType.CENTER_CROP
                Images.load(e.poster, this)
            }, FrameLayout.LayoutParams(MATCH, MATCH))
            // Progress bar
            if (e.progress > 0.02f) {
                frame.addView(View(c).apply { setBackgroundColor(0xFFE94560.toInt()) },
                    FrameLayout.LayoutParams((w * e.progress.coerceAtMost(1f)).toInt(), dp(4), Gravity.BOTTOM or Gravity.START))
            }
            // Platform icon, bottom-right
            if (site != null) {
                frame.addView(siteIcon(site, 28), FrameLayout.LayoutParams(dp(28), dp(28), Gravity.BOTTOM or Gravity.END).apply { setMargins(0, 0, dp(6), dp(10)) })
            }
            addView(frame, LinearLayout.LayoutParams(w, h))

            addView(label(e.title, 13f).apply { maxLines = 2; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0) })
            setOnClickListener { open(e.resumeUrl, site?.desktop ?: true) }
        }
    }

    private fun liveTvTile(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(0xFFE94560.toInt(), dp(14).toFloat())
        addView(ImageView(context).apply { setImageResource(R.drawable.ic_tv) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(label(tr("Live TV"), 13f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
        setOnClickListener { showTv() }
    }

    private fun saverTile(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF1F4E79.toInt(), 0xFF6A3D7C.toInt())).apply { cornerRadius = dp(14).toFloat() }
        addView(ImageView(context).apply { setImageResource(app.layby.R.drawable.ms_landscape) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(label(tr("Screensaver"), 13f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
        setOnClickListener { showSaver() }
    }

    // ---------- sport ----------

    private fun matchCard(m: Match, f: Follow): View {
        val local = m.kickoff.atZone(ZoneId.systemDefault())
        val day = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault()).format(local)
        val time = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT).format(local)
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(f.color, dp(14).toFloat())
            setPadding(dp(16), dp(12), dp(16), dp(12))
            val who = if (f.teamId == null) f.name.uppercase() else tr("NEXT %1\$s GAME", f.name.uppercase())
            addView(label(if (m.isLive()) tr("● LIVE NOW · %1\$s · %2\$s", f.name.uppercase(), m.competition) else "$who · ${m.competition}", 12f, color = 0xCCFFFFFF.toInt()))
            addView(label(m.title, 22f, bold = true))
            addView(label("$day · $time", 15f, color = 0xEEFFFFFF.toInt()))
        }
    }

    /** Formula 1 weekend: next session up front; tap to see every session. */
    private fun f1Card(w: F1Weekend, f: Follow): View {
        val cur = w.current() ?: return View(context)
        val zone = ZoneId.systemDefault()
        val dayFmt = DateTimeFormatter.ofPattern("EEE d MMM", Locale.getDefault())
        val timeFmt = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)
        fun whenText(s: F1Session) = s.start.atZone(zone).let { "${dayFmt.format(it)} · ${timeFmt.format(it)}" }
        val live = cur.isLive()
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = rounded(f.color, dp(14).toFloat())
            setPadding(dp(16), dp(12), dp(16), dp(12))
            val head = if (f.name == "Formula 1") tr("FORMULA 1") else tr("FORMULA 1 · %1\$s", f.name.uppercase())
            addView(label(if (live) tr("● LIVE NOW · %1\$s · %2\$s", head, w.race) else "$head · ${w.race}", 12f, color = 0xCCFFFFFF.toInt()))
            addView(label(if (live) tr("%1\$s on now", cur.name) else tr("Next: %1\$s", cur.name), 22f, bold = true))
            addView(label(whenText(cur) + (if (w.circuit.isNotBlank()) "  —  ${w.circuit}" else ""), 15f, color = 0xEEFFFFFF.toInt()))
            if (f.key in expanded) {
                w.sessions.forEach { s ->
                    val mark = when { s.isLive() -> "●  "; s.isOver() -> "✓  "; else -> "    " }
                    addView(label("$mark${whenText(s)}   ${s.name}", 15f, bold = s == cur,
                        color = if (s.isOver()) 0x88FFFFFF.toInt() else Color.WHITE).apply { setPadding(0, dp(3), 0, 0) })
                }
            } else addView(label(tr("Tap for every session"), 12f, color = 0xCCFFFFFF.toInt()))
            setOnClickListener { if (!expanded.remove(f.key)) expanded += f.key; rebuildHome() }
        }
    }

    // ---------- Spotify lyrics & books ----------

    /** Spotify with karaoke lyrics: Spotify plays, this screen follows the song. */
    private fun spotifyTile(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(0xFF1DB954.toInt(), dp(14).toFloat())
        addView(ImageView(context).apply { setImageResource(app.layby.R.drawable.ms_lyrics); setColorFilter(Color.BLACK) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(label(tr("Spotify · Lyrics"), 13f, bold = true, color = Color.BLACK).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0)
        })
        setOnClickListener { showLyrics() }
    }

    fun showLyrics() {
        Stats.track(context, "feature_open", mapOf("feature" to "spotify"))
        exitFullscreen()
        hideMirror()
        hideSaver()
        hideBooks(pause = true)
        hideVideos()
        hideMedia()
        hideShip()
        hideGames()
        web.evaluateJavascript(Js.PAUSE_ALL, null)
        tv.leave(); tv.visibility = GONE
        home.visibility = GONE
        ambient.visibility = GONE
        lyrics.visibility = VISIBLE
        lyrics.start()
    }

    private fun hideLyrics() {
        if (lyrics.visibility != VISIBLE) return
        lyrics.stop()
        lyrics.visibility = GONE
    }

    /** Free audiobooks with the book's text and pictures. */
    private fun booksTile(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(0xFF8A5A2B.toInt(), dp(14).toFloat())
        addView(ImageView(context).apply { setImageResource(app.layby.R.drawable.ms_book) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(label(tr("Books"), 13f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
        setOnClickListener { showBooks() }
    }

    /** The videos saved on the phone. */
    private fun videosTile(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(0xFF00695C.toInt(), dp(14).toFloat())
        addView(ImageView(context).apply { setImageResource(app.layby.R.drawable.ms_video) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(label(tr("Phone videos"), 13f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
        setOnClickListener { showVideos() }
    }

    /** Spaceship mode: a just-for-fun cockpit of the phone's sensors and the car's speed. */
    private fun shipTile(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF0B1E3A.toInt(), 0xFF5A1050.toInt())).apply { cornerRadius = dp(14).toFloat() }
        addView(ImageView(context).apply { setImageResource(app.layby.R.drawable.ms_rocket) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(label(tr("Spaceship mode"), 13f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
        setOnClickListener { showShip() }
    }

    /** Games: played on the car screen with the phone as the controller (parked only). */
    private fun gamesTile(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR, intArrayOf(0xFF1F3FA8.toInt(), 0xFFE94560.toInt())).apply { cornerRadius = dp(14).toFloat() }
        addView(ImageView(context).apply { setImageResource(app.layby.R.drawable.ms_games) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(label(tr("Games"), 13f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(4), 0, 0) })
        setOnClickListener { showGames() }
    }

    fun showGames() {
        if (isDriving) return
        Stats.track(context, "feature_open", mapOf("feature" to "games"))
        exitFullscreen()
        hideMirror()
        hideSaver()
        hideLyrics()
        hideBooks(pause = true)
        hideVideos()
        hideMedia()
        hideShip()
        web.evaluateJavascript(Js.PAUSE_ALL, null)
        tv.leave(); tv.visibility = GONE
        home.visibility = GONE
        ambient.visibility = GONE
        games.clearLock()
        games.visibility = VISIBLE
    }

    private fun hideGames() {
        if (games.visibility != VISIBLE) return
        games.stopGame()
        games.visibility = GONE
    }

    fun showShip() {
        if (!isDriving && !Premium.shipIncluded(context)) { // the drive view while moving is never locked
            showGames()
            games.showLocked(tr("Spaceship mode is a thank-you for supporting Layby: on your phone, open Layby › Help & settings › Layby Premium. The drive view while moving stays free."))
            return
        }
        Stats.track(context, "feature_open", mapOf("feature" to "spaceship", "driving" to isDriving))
        exitFullscreen()
        hideMirror()
        hideSaver()
        hideLyrics()
        hideBooks(pause = false) // an audiobook or a page's sound can carry on
        hideVideos()
        hideMedia()
        hideGames()
        tv.leave(); tv.visibility = GONE
        home.visibility = GONE
        ambient.visibility = GONE
        ship.visibility = VISIBLE
        ship.setActive(true)
    }

    private fun hideShip() {
        if (ship.visibility != VISIBLE) return
        ship.setActive(false)
        ship.visibility = GONE
        if (isDriving) cover.visibility = VISIBLE // leaving the drive view while moving: back to the cover
    }

    fun showVideos() {
        Stats.track(context, "feature_open", mapOf("feature" to "phone_videos"))
        exitFullscreen()
        hideShip()
        hideGames()
        hideMirror()
        hideSaver()
        hideLyrics()
        hideBooks(pause = true)
        hideMedia()
        web.evaluateJavascript(Js.PAUSE_ALL, null)
        tv.leave(); tv.visibility = GONE
        home.visibility = GONE
        ambient.visibility = GONE
        videos.visibility = VISIBLE
        videos.start()
    }

    /** My media: your Plex, Jellyfin, Emby or Kodi library (Premium). */
    private fun mediaTile(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(0xFF5B2C83.toInt(), dp(14).toFloat())
        addView(label("🎬", 30f).apply { gravity = Gravity.CENTER })
        addView(label(tr("My media"), 13f, bold = true).apply { gravity = Gravity.CENTER; setPadding(0, dp(2), 0, 0) })
        setOnClickListener { showMedia() }
    }

    fun showMedia() {
        if (!Premium.unlocked(context)) {
            showGames()
            games.showLocked(tr("My media (Plex, Jellyfin, Emby and Kodi on the car) is a thank-you for supporting Layby: on your phone, open Layby › Help & settings › Layby Premium."))
            return
        }
        Stats.track(context, "feature_open", mapOf("feature" to "my_media"))
        exitFullscreen()
        hideShip()
        hideGames()
        hideMirror()
        hideSaver()
        hideLyrics()
        hideBooks(pause = true)
        hideVideos()
        web.evaluateJavascript(Js.PAUSE_ALL, null)
        tv.leave(); tv.visibility = GONE
        home.visibility = GONE
        ambient.visibility = GONE
        media.visibility = VISIBLE
        media.start()
    }

    /** Leaving My media: video stops, music keeps playing until you pause it. */
    private fun hideMedia() {
        if (media.visibility != VISIBLE) return
        media.leave()
        media.visibility = GONE
    }

    private fun hideVideos() {
        videos.pause()
        if (videos.visibility != VISIBLE) return
        videos.visibility = GONE
    }

    fun showBooks() {
        Stats.track(context, "feature_open", mapOf("feature" to "books"))
        exitFullscreen()
        hideShip()
        hideGames()
        hideMirror()
        hideSaver()
        hideLyrics()
        hideVideos()
        hideMedia()
        web.evaluateJavascript(Js.PAUSE_ALL, null)
        tv.leave(); tv.visibility = GONE
        home.visibility = GONE
        ambient.visibility = GONE
        books.visibility = VISIBLE
        books.start()
    }

    private fun hideBooks(pause: Boolean) {
        if (pause) books.pause()
        if (books.visibility != VISIBLE) return
        books.stop()
        books.visibility = GONE
    }

    /** Aerial videos, day or night by the clock. Tap anywhere to come back. */
    fun showSaver() {
        Stats.track(context, "feature_open", mapOf("feature" to "screensaver"))
        exitFullscreen()
        hideMirror() // don't keep sharing the phone's screen unseen underneath
        hideLyrics()
        hideBooks(pause = false) // the screensaver is silent; the reading can go on
        hideVideos()
        hideMedia()
        hideShip()
        hideGames()
        web.evaluateJavascript(Js.PAUSE_ALL, null)
        tv.leave(); tv.visibility = GONE
        home.visibility = GONE
        ambient.visibility = GONE // stop drawing the home background underneath
        saver.visibility = VISIBLE
        saver.start()
    }

    private fun hideSaver() {
        if (saver.visibility != VISIBLE) return
        saver.stop()
        saver.visibility = GONE
    }

    /** Phone screen: shows the phone's screen here, so the car display works as the monitor. */
    private fun mirrorTile(): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(0xFF00439C.toInt(), dp(14).toFloat())
        setPadding(dp(6), dp(8), dp(6), dp(6))
        addView(ImageView(context).apply { setImageResource(app.layby.R.drawable.ms_screen) }, LinearLayout.LayoutParams(dp(40), dp(40)))
        addView(label(tr("Phone screen"), 13f, bold = true).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0)
        })
        setOnClickListener { showMirror() }
    }

    private fun buildMirror() {
        val tex = android.view.TextureView(context)
        tex.surfaceTextureListener = object : android.view.TextureView.SurfaceTextureListener {
            var s: android.view.Surface? = null
            override fun onSurfaceTextureAvailable(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                s = android.view.Surface(st); Mirror.setSurface(s, w, h, resources.displayMetrics.densityDpi)
            }
            override fun onSurfaceTextureSizeChanged(st: android.graphics.SurfaceTexture, w: Int, h: Int) {
                Mirror.setSurface(s, w, h, resources.displayMetrics.densityDpi)
            }
            override fun onSurfaceTextureDestroyed(st: android.graphics.SurfaceTexture): Boolean {
                Mirror.setSurface(null, 0, 0, 0); s?.release(); s = null; return true
            }
            override fun onSurfaceTextureUpdated(st: android.graphics.SurfaceTexture) {}
        }
        mirror.addView(tex, FrameLayout.LayoutParams(MATCH, MATCH))
        mirrorHint.apply {
            setTextColor(Color.WHITE); textSize = 18f; gravity = Gravity.CENTER
            setPadding(dp(40), 0, dp(40), 0); setBackgroundColor(0xEE0B0F1A.toInt())
        }
        mirror.addView(mirrorHint, FrameLayout.LayoutParams(MATCH, MATCH))
        // The hint follows mirroring through mirrorListener, registered while this screen is attached.
    }

    private val mirrorListener: (Boolean) -> Unit = { updateMirrorHint() }

    override fun onDetachedFromWindow() {
        Mirror.listeners.remove(mirrorListener)
        // The car screen is closing (unplugged): nothing may keep playing or running unseen on the phone.
        try { web.evaluateJavascript(Js.PAUSE_ALL, null); web.onPause() } catch (_: Exception) {}
        try { tv.leave() } catch (_: Exception) {}
        hideMirror(); hideSaver(); hideGames(); hideShip()
        if (WatchStore.onChange === watchListener) WatchStore.onChange = null
        // Free the audiobook player and stop following Spotify.
        books.release()
        videos.release()
        media.release()
        lyrics.stop()
        super.onDetachedFromWindow()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        if (mirrorListener !in Mirror.listeners) Mirror.listeners.add(mirrorListener)
        web.onResume()
        if (lyrics.visibility == VISIBLE) lyrics.start()
        // A link shared from the phone before Layby was on the car.
        CarController.pendingLink?.let { (u, d) -> CarController.pendingLink = null; post { open(u, d) } }
    }

    private fun updateMirrorHint() {
        if (Mirror.isRunning) { mirrorHint.visibility = GONE; return }
        mirrorHint.visibility = VISIBLE
        mirrorHint.text = tr("Look at your phone: tap \"Start\" to share the screen (one app or the entire screen).\n\n") +
            tr("Then open the app you want on the phone, for example a game-streaming app with a Bluetooth controller.\n\n") +
            tr("Nothing on the phone? Open Layby on the phone and tap \"Phone screen on the car\".")
    }

    /** A phone app the user put on the car screen: opens it on the phone and shows the phone screen here. */
    private fun phoneAppTile(a: PhoneApps.App): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(0xFF1C1C26.toInt(), dp(14).toFloat())
        setPadding(dp(6), dp(8), dp(6), dp(6))
        addView(ImageView(context).apply { setImageDrawable(a.icon) }, LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(label(a.label, 13f, bold = true).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0)
        })
        setOnClickListener { showMirror(a.pkg) }
    }

    fun showMirror(openApp: String? = null) {
        Stats.track(context, "feature_open", mapOf("feature" to "phone_screen"))
        exitFullscreen()
        hideSaver()
        hideLyrics()
        hideBooks(pause = true)
        hideVideos()
        hideMedia()
        hideShip()
        hideGames()
        web.evaluateJavascript(Js.PAUSE_ALL, null)
        tv.leave(); tv.visibility = GONE
        home.visibility = GONE
        ambient.visibility = GONE
        mirror.visibility = VISIBLE
        updateMirrorHint()
        if (!Mirror.isRunning) Mirror.start(context.applicationContext, openApp)
        else if (openApp != null && !PhoneApps.launch(context.applicationContext, openApp))
            android.widget.Toast.makeText(context, tr("Open %1\$s on your phone", PhoneApps.info(context, openApp)?.label ?: tr("the app")), android.widget.Toast.LENGTH_LONG).show()
    }

    private fun hideMirror() {
        if (mirror.visibility != VISIBLE) return
        mirror.visibility = GONE
        Mirror.stop()
    }

    private fun appTile(s: Site): View = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        background = rounded(0xFF1C1C26.toInt(), dp(14).toFloat())
        setPadding(dp(6), dp(8), dp(6), dp(6))
        addView(siteIcon(s, 44), LinearLayout.LayoutParams(dp(44), dp(44)))
        addView(label(s.name, 13f, bold = true).apply {
            gravity = Gravity.CENTER; maxLines = 1; ellipsize = TextUtils.TruncateAt.END; setPadding(0, dp(4), 0, 0)
        })
        setOnClickListener { open(s) }
    }

    /**
     * The service's own icon, fetched from its website the way a browser shows a bookmark icon.
     * Shows the coloured initials until (or if) the icon loads.
     */
    private fun siteIcon(s: Site, sizeDp: Int): View = FrameLayout(context).apply {
        background = rounded(s.color, dp(10).toFloat())
        clipToOutline = true
        addView(TextView(context).apply {
            text = s.badge; textSize = (sizeDp / 4).toFloat(); gravity = Gravity.CENTER
            setTypeface(typeface, Typeface.BOLD); setTextColor(Color.WHITE)
        }, FrameLayout.LayoutParams(MATCH, MATCH))
        addView(ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            Images.load(Sites.iconUrl(s), this)
        }, FrameLayout.LayoutParams(MATCH, MATCH))
    }

    // ---------- helpers ----------

    private fun sectionTitle(t: String) = label(t, 15f, bold = true, color = 0xFFAAAAAA.toInt()).apply {
        setPadding(dp(2), dp(16), 0, dp(8))
    }

    private fun label(t: String, size: Float, bold: Boolean = false, color: Int = Color.WHITE) = TextView(context).apply {
        text = t; textSize = size; setTextColor(color)
        if (bold) setTypeface(typeface, Typeface.BOLD)
    }

    private fun rounded(color: Int, radius: Float) = GradientDrawable().apply { setColor(color); cornerRadius = radius }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    companion object {
        private const val BG = 0xFF101018.toInt()
        private const val SIDEBAR_DP = 76
        private const val WEB_BAR_DP = 52
        private const val MATCH = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP = ViewGroup.LayoutParams.WRAP_CONTENT
    }
}
