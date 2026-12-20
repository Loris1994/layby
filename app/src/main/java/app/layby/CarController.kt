package app.layby

import android.app.Presentation
import android.content.Context
import android.hardware.display.DisplayManager
import android.hardware.display.VirtualDisplay
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.Display
import android.view.InputDevice
import android.view.MotionEvent
import android.view.WindowManager
import androidx.car.app.SurfaceContainer
import kotlin.math.abs

/** Shows our view tree on the Android Auto screen through an off-screen display. */
class CarPresentation(ctx: Context, display: Display) : Presentation(ctx, display) {
    private var ui: CarUi? = null
    val uiOrNull: CarUi? get() = ui

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val v = CarUi(context) // context here has the car screen's size and density
        ui = v
        setContentView(v)
        window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
}

object CarController {
    private const val TAG = "CarHub"
    private val handler = Handler(Looper.getMainLooper())

    private var display: VirtualDisplay? = null
    private var presentation: CarPresentation? = null
    private var w = 0
    private var h = 0
    private var dpi = 0

    private var driving = false
    private var speedUnknown = true

    /** A link shared from the phone ("Share › Layby") while Layby wasn't on the car yet. */
    var pendingLink: Pair<String, Boolean>? = null

    /** Set while the car-screen activity (parked app) is open. */
    var activityUi: CarUi? = null

    val ui: CarUi? get() = activityUi ?: presentation?.uiOrNull

    // ---------- surface ----------

    fun attachSurface(context: Context, container: SurfaceContainer) {
        val surface = container.surface ?: return
        val newDpi = (container.dpi * Prefs.carScale(context)).toInt().coerceAtLeast(80)
        val vd = display
        if (vd != null) {
            // Same session, the screen came back (e.g. after switching to Maps): keep the page playing.
            if (container.width != w || container.height != h || newDpi != dpi) vd.resize(container.width, container.height, newDpi)
            vd.surface = surface
        } else {
            val dm = context.getSystemService(DisplayManager::class.java)
            val created = dm.createVirtualDisplay(
                "CarHub", container.width, container.height, newDpi, surface,
                DisplayManager.VIRTUAL_DISPLAY_FLAG_OWN_CONTENT_ONLY
            )
            display = created
            sessionStart = System.currentTimeMillis()
            Hub.acquire(context, "car")
            Stats.track(context, "car_session_start", mapOf("width" to container.width, "height" to container.height))
            try {
                val p = CarPresentation(context.applicationContext, created.display)
                p.show()
                presentation = p
            } catch (e: Exception) {
                Log.e(TAG, "Could not show on car screen", e)
                // Undo, so the next attempt starts clean instead of resizing a display nobody shows.
                created.release(); display = null; Hub.release("car"); sessionStart = 0
            }
        }
        w = container.width; h = container.height; dpi = newDpi
        applyVisibleArea()
        anchorX = w / 2f; anchorY = h / 2f
        applyDriving()
        CarMedia.start(context) // steering-wheel buttons for what plays on the car screen
    }

    // What the car really shows of our screen. In split screen another panel is drawn over part of it, so our
    // screens must stay inside this rectangle or buttons and text end up hidden underneath.
    private var visibleArea: android.graphics.Rect? = null

    fun setVisibleArea(r: android.graphics.Rect) { visibleArea = android.graphics.Rect(r); applyVisibleArea() }

    private fun applyVisibleArea() {
        val r = visibleArea ?: return
        if (w <= 0 || h <= 0) return
        // Only left and right: that is where the split-screen panel sits. The top and bottom the car reports are
        // cautious (they leave out room for the template's invisible buttons): on a real car about a third of the
        // screen stayed empty, so those are ignored and the whole height is used.
        ui?.setVisibleInsets(r.left.coerceAtLeast(0), 0, (w - r.right).coerceAtLeast(0), 0)
    }

    fun detachSurface() {
        display?.surface = null
    }

    private var sessionStart = 0L

    fun release() {
        lastSpeed = null; odometerMeters = null; energyPercent = null; rangeMeters = null // the next screen must not show the last car's numbers
        driving = false; speedUnknown = true // a car that doesn't share its speed must not start behind the "driving" cover
        ui?.let { u ->
            if (sessionStart > 0) Stats.track(u.context, "car_session_end", mapOf("minutes" to (System.currentTimeMillis() - sessionStart) / 60000))
            sessionStart = 0
            Hub.release("car")
            Stats.flush(u.context)
        }
        CarMedia.stop()
        try { ui?.leaveTv() } catch (_: Exception) {}
        finishDrag()
        try { presentation?.dismiss() } catch (_: Exception) {}
        presentation = null
        display?.release()
        display = null
    }

    // ---------- actions ----------

    fun home() = ui?.showHome()
    fun back() = ui?.back()
    fun toggleFill() = ui?.toggleFill()
    fun applyAudioDelay(ms: Int) = ui?.applyAudioDelay(ms)
    fun typeText(text: String) = ui?.typeText(text)

    /** Set by the car screen: opens the Android Auto keyboard (used by the sidebar's keyboard icon). */
    var openKeyboard: (() -> Unit)? = null

    /** Set by the car screen: closes CarHub so Android Auto shows the app that's now playing. */
    var leaveApp: (() -> Unit)? = null

    /** "Switch to Spotify": pause the page, start Spotify, then step out of the way. */
    fun switchToSpotify() {
        val u = ui ?: return
        u.pauseAll()
        Spotify.play(u.context.applicationContext)
        // Give Spotify a moment to start, then close CarHub on the car screen.
        handler.postDelayed({ leaveApp?.invoke() }, 900)
    }

    /** From the phone's "On car" button. */
    fun openFromPhone(url: String, desktop: Boolean): Boolean {
        val u = ui ?: return false
        u.open(url, desktop)
        return true
    }

    // ---------- speed ----------

    /** m/s, or null if the car doesn't report speed. */
    /** The car's last reported speed in m/s (null = the car doesn't say), for Spaceship mode. */
    var lastSpeed: Float? = null
        private set
    /** Set by the car session: asks for the phone's location (GPS speed and weather in Spaceship mode), then runs the callback if granted. */
    var requestLocation: ((() -> Unit) -> Unit)? = null
    /** From the car, where it shares them (else null): odometer, fuel/battery %, range left. */
    var odometerMeters: Float? = null
    var energyPercent: Float? = null
    var rangeMeters: Float? = null

    fun setSpeed(metersPerSecond: Float?) {
        lastSpeed = metersPerSecond
        speedUnknown = metersPerSecond == null
        if (metersPerSecond != null) {
            if (metersPerSecond > 2.0f) driving = true          // above ~7 km/h
            else if (metersPerSecond < 0.3f) driving = false    // stopped
        }
        applyDriving()
    }

    private fun applyDriving() {
        ui?.setDriving(driving)
        ui?.setSpeedUnknown(speedUnknown)
    }

    // ---------- touch ----------
    // Android Auto gives us taps (x, y) and scroll distances, but not where a drag starts.
    // A scroll therefore starts where you last tapped.

    private var anchorX = 0f
    private var anchorY = 0f
    private var dragging = false
    private var dragDown = 0L
    private var dragX = 0f
    private var dragY = 0f
    private var dragMoved = 0f
    private val endDrag = Runnable { finishDrag() }

    fun onClick(x: Float, y: Float) {
        finishDrag()
        anchorX = x; anchorY = y
        val down = SystemClock.uptimeMillis()
        send(MotionEvent.ACTION_DOWN, x, y, down)
        handler.postDelayed({ send(MotionEvent.ACTION_UP, x, y, down) }, 40)
    }

    fun onScroll(distanceX: Float, distanceY: Float) {
        if (!dragging) {
            dragging = true
            dragDown = SystemClock.uptimeMillis()
            // Some screens say where a swipe should go (e.g. the Spotify song list), whatever was tapped last.
            val t = ui?.scrollTarget(anchorX, anchorY)
            dragX = t?.x ?: anchorX; dragY = t?.y ?: anchorY; dragMoved = 0f
            send(MotionEvent.ACTION_DOWN, dragX, dragY, dragDown)
        }
        dragX -= distanceX
        dragY -= distanceY
        dragMoved += abs(distanceX) + abs(distanceY)
        send(MotionEvent.ACTION_MOVE, dragX, dragY, dragDown)
        handler.removeCallbacks(endDrag)
        handler.postDelayed(endDrag, 120)
    }

    fun onScale(factor: Float) {
        ui?.web?.zoomBy(factor.coerceIn(0.5f, 2f))
    }

    private fun finishDrag() {
        if (!dragging) return
        dragging = false
        handler.removeCallbacks(endDrag)
        // A tiny movement must not count as a tap.
        send(if (dragMoved < 12f) MotionEvent.ACTION_CANCEL else MotionEvent.ACTION_UP, dragX, dragY, dragDown)
    }

    private fun send(action: Int, x: Float, y: Float, downTime: Long) {
        val root = presentation?.window?.decorView ?: return
        val ev = MotionEvent.obtain(downTime, SystemClock.uptimeMillis(), action, x, y, 0)
        ev.source = InputDevice.SOURCE_TOUCHSCREEN
        root.dispatchTouchEvent(ev)
        ev.recycle()
    }
}
