package com.nova.cursor

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import com.nova.cursor.server.Protocol
import com.nova.cursor.server.Wire

/**
 * Hosts the overlay. While active, the overlay sits on top of everything, hides the system
 * pointer and draws our cursor. It cannot let clicks through by itself, so a click works like this:
 *
 *  1. The overlay receives the press (and the rest of the gesture).
 *  2. It immediately becomes non-touchable, so Android routes input past it.
 *  3. After a short delay (the time Android needs to apply that) the gesture is injected through
 *     our input server, which lands it in the app under the pointer.
 *  4. Shortly after the release the overlay becomes touchable again and keeps tracking the pointer.
 *
 * Injected events carry a marker device id. If one ever comes back to the overlay (the delay was
 * too short) it is recognised, the delay is increased and the gesture is sent again.
 *
 * Safety: the overlay is only shown when enabled + a mouse is connected + the input server is
 * running + the Hybrid Cursor app itself is not in front. Volume up + volume down together stops it.
 */
class CursorService : AccessibilityService() {

    companion object {
        @Volatile var instance: CursorService? = null
        @Volatile var status: String = "service not running"
        /** Set by MainActivity so the overlay never covers the app's own controls. */
        @Volatile var appInFront: Boolean = false

        private const val START_DELAY_MS = 50L
        private const val MAX_DELAY_MS = 320L
        private const val MOUSE_HOLD_MS = 90L
        private const val FINGER_HOLD_MS = 700L
        private const val SCROLL_HOLD_MS = 300L
        private const val QUIET_MS = 350L
        private const val MAX_FRAMES = 400
    }

    private lateinit var wm: WindowManager
    private var overlay: OverlayView? = null
    private var overlayLp: WindowManager.LayoutParams? = null
    private var stopped: String? = null

    // Pass-through state.
    private var passRequested = false
    private var readyAt = 0L
    private var delayMs = START_DELAY_MS
    private var gen = 0
    private var gestureOpen = false
    private var gestureFinger = false
    private var injectedDown = false
    private var liveConfirmed = false
    private val pending = ArrayList<ByteArray>()
    private val gestureFrames = ArrayList<ByteArray>()
    private var lastSource = 0
    private var lastTool = MotionEvent.TOOL_TYPE_MOUSE
    private var lastX = 0f
    private var lastY = 0f

    private var failures = 0
    private var loopStreak = 0
    private var gestures = 0
    private var scrolls = 0
    private var looped = 0
    private var truncated = 0
    private val volDown = BooleanArray(2)

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 2000)
        }
    }

    private val flushTask = Runnable {
        if (pending.isNotEmpty()) {
            val list = ArrayList(pending)
            pending.clear()
            for (f in list) sendNow(f)
        }
    }

    private val releaseTask = Runnable {
        if (gestureOpen || pending.isNotEmpty()) {
            holdPass(MOUSE_HOLD_MS)
        } else {
            passRequested = false
            setTouchable(true)
        }
    }

    /** A press whose follow-up events stopped arriving: end it so no button stays pressed. */
    private val quietTask = Runnable {
        if (gestureOpen) {
            truncated++
            enqueue(
                Wire.encodeSimple(gen, MotionEvent.ACTION_UP, lastSource, lastTool, lastX, lastY),
                SystemClock.uptimeMillis()
            )
            endGesture()
        }
    }

    override fun onServiceConnected() {
        instance = this
        wm = getSystemService(WINDOW_SERVICE) as WindowManager
        MouseTracker.onMouseChanged = { refresh() }
        MouseTracker.start(this)
        refresh()
        handler.postDelayed(tick, 2000)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {}

    override fun onInterrupt() {}

    override fun onUnbind(intent: android.content.Intent?): Boolean {
        handler.removeCallbacks(tick)
        removeOverlay()
        instance = null
        status = "service not running"
        MouseTracker.onMouseChanged = null
        return super.onUnbind(intent)
    }

    // ------------------------------------------------------------- lifecycle --

    /** Re-evaluates whether the overlay should be shown. Safe to call often. */
    fun refresh() {
        if (!Prefs.enabled(this)) { removeOverlay(); status = "off"; return }
        stopped?.let { removeOverlay(); status = it; return }
        if (MouseTracker.mouseName == null) { removeOverlay(); status = "waiting for a mouse"; return }
        if (appInFront) { removeOverlay(); status = "paused while this app is open"; return }
        if (InputClient.rejected) {
            stopWith("stopped: the input server cannot inject events (${InputClient.lastError})")
            return
        }
        if (!InputClient.ready) {
            InputClient.tryConnectAsync(this)
            ServerLauncher.autoStartAsync(this)
            removeOverlay()
            status = "needs the input server (${InputClient.statusText})"
            return
        }
        addOverlay()
        status = "ACTIVE"
    }

    /** Called when the user presses Turn ON again after a safety stop. */
    fun rearm() {
        stopped = null
        failures = 0
        loopStreak = 0
        InputClient.clearRejected()
        refresh()
    }

    /** Settings (size, outline, smoothing) changed. */
    fun reload() {
        overlay?.rebuild()
    }

    /** One line of counters for the main screen. */
    fun statsLine(): String =
        "clicks/drags $gestures, wheel $scrolls, bounced back $looped, cut short $truncated, " +
            "delay $delayMs ms, live=$liveConfirmed, server ok ${InputClient.okCount} " +
            "fail ${InputClient.failCount}" +
            if (InputClient.lastError.isNotEmpty()) " (${InputClient.lastError})" else ""

    private fun stopWith(msg: String) {
        stopped = msg
        removeOverlay()
        status = msg
    }

    private fun addOverlay() {
        if (overlay != null) return
        val lp = WindowManager.LayoutParams(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        )
        lp.gravity = Gravity.TOP or Gravity.START
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val v = OverlayView(this, this)
        try {
            wm.addView(v, lp)
            overlay = v
            overlayLp = lp
            passRequested = false
        } catch (t: Throwable) {
            stopWith("overlay failed: ${t.javaClass.simpleName}")
        }
    }

    private fun removeOverlay() {
        val v = overlay ?: return
        if (gestureOpen && injectedDown) {
            InputClient.send(Wire.encodeSimple(gen, MotionEvent.ACTION_CANCEL, lastSource, lastTool, lastX, lastY))
        }
        handler.removeCallbacks(flushTask)
        handler.removeCallbacks(releaseTask)
        handler.removeCallbacks(quietTask)
        pending.clear()
        gestureOpen = false
        injectedDown = false
        passRequested = false
        overlay = null
        overlayLp = null
        try { wm.removeView(v) } catch (_: Throwable) {}
    }

    private fun setTouchable(touchable: Boolean) {
        val v = overlay ?: return
        val lp = overlayLp ?: return
        lp.flags = if (touchable) {
            lp.flags and WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE.inv()
        } else {
            lp.flags or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE
        }
        try { wm.updateViewLayout(v, lp) } catch (_: Throwable) {}
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        val i = when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> 0
            KeyEvent.KEYCODE_VOLUME_DOWN -> 1
            else -> return false
        }
        if (event.action == KeyEvent.ACTION_DOWN) volDown[i] = true
        if (event.action == KeyEvent.ACTION_UP) volDown[i] = false
        if (volDown[0] && volDown[1]) {
            Prefs.setEnabled(this, false)
            stopWith("stopped by volume up + down")
        }
        return false
    }

    // ----------------------------------------------------------- event relay --

    fun onOverlayEvent(view: OverlayView, e: MotionEvent) {
        if (Protocol.isInjected(e.deviceId)) {
            onBounce(e)
            return
        }
        val mouse = e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE
        if (mouse) view.track(e)
        when (e.actionMasked) {
            MotionEvent.ACTION_HOVER_ENTER,
            MotionEvent.ACTION_HOVER_MOVE,
            MotionEvent.ACTION_HOVER_EXIT -> return
        }
        relay(e, mouse)
    }

    private fun relay(e: MotionEvent, mouse: Boolean) {
        if (!InputClient.ready) {
            refresh()
            return
        }
        val m = e.actionMasked
        val now = SystemClock.uptimeMillis()
        when (m) {
            MotionEvent.ACTION_DOWN -> beginGesture(!mouse, now)
            MotionEvent.ACTION_SCROLL -> {
                scrolls++
                if (!gestureOpen) {
                    if (!passRequested) gestureFrames.clear()
                    ensurePass(now)
                }
            }
            else -> if (!gestureOpen) return
        }

        lastSource = e.source
        lastTool = e.getToolType(0)
        lastX = e.rawX
        lastY = e.rawY

        val frame = Wire.encode(e, gen)
        if (gestureFrames.size < MAX_FRAMES) gestureFrames.add(frame)
        // An event of this gesture that reaches us after the overlay became non-touchable shows
        // that Android keeps routing the rest of a gesture to the window that got its start.
        if (gestureOpen && m != MotionEvent.ACTION_DOWN && injectedDown) liveConfirmed = true
        enqueue(frame, now)

        when (m) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> endGesture()
            MotionEvent.ACTION_SCROLL -> if (!gestureOpen) holdPass(SCROLL_HOLD_MS)
            else -> armQuiet()
        }
    }

    private fun beginGesture(finger: Boolean, now: Long) {
        gestureOpen = true
        gestureFinger = finger
        injectedDown = false
        gestureFrames.clear()
        gestures++
        ensurePass(now)
    }

    private fun endGesture() {
        gestureOpen = false
        injectedDown = false
        handler.removeCallbacks(quietTask)
        holdPass(if (gestureFinger) FINGER_HOLD_MS else MOUSE_HOLD_MS)
        val seen = looped
        handler.postDelayed({ if (looped == seen) loopStreak = 0 }, 500L)
    }

    private fun armQuiet() {
        if (liveConfirmed) return
        handler.removeCallbacks(quietTask)
        handler.postDelayed(quietTask, QUIET_MS)
    }

    /** Makes the overlay non-touchable; [readyAt] is when that is expected to be in effect. */
    private fun ensurePass(now: Long) {
        handler.removeCallbacks(releaseTask)
        if (!passRequested) {
            passRequested = true
            readyAt = now + delayMs
            setTouchable(false)
        }
    }

    private fun holdPass(ms: Long) {
        handler.removeCallbacks(releaseTask)
        handler.postDelayed(releaseTask, ms)
    }

    private fun enqueue(frame: ByteArray, now: Long) {
        if (passRequested && now >= readyAt && pending.isEmpty()) {
            sendNow(frame)
        } else {
            pending.add(frame)
            handler.removeCallbacks(flushTask)
            handler.postDelayed(flushTask, maxOf(0L, readyAt - now))
        }
    }

    private fun sendNow(frame: ByteArray) {
        if ((Wire.action(frame) and MotionEvent.ACTION_MASK) == MotionEvent.ACTION_DOWN) injectedDown = true
        if (InputClient.send(frame)) {
            failures = 0
        } else if (++failures >= 5) {
            stopWith("stopped: input injection keeps failing")
        }
    }

    /**
     * An event we injected came back to the overlay: it was still touchable when the event was
     * dispatched. Wait longer from now on and send this gesture again.
     */
    private fun onBounce(e: MotionEvent) {
        if (Protocol.generationOf(e.deviceId) != (gen and 0xFF)) return // left over from before the last adjustment
        val now = SystemClock.uptimeMillis()
        looped++
        loopStreak++
        gen = (gen + 1) and 0xFF
        delayMs = minOf(MAX_DELAY_MS, delayMs + 40L)
        if (loopStreak >= 8) {
            stopWith("stopped: Android keeps sending injected clicks back to the overlay")
            return
        }
        pending.clear()
        for (f in gestureFrames) pending.add(Wire.withGeneration(f, gen))
        injectedDown = false
        setTouchable(false)
        passRequested = true
        readyAt = now + delayMs
        if (!gestureOpen) holdPass(delayMs + 200L)
        handler.removeCallbacks(flushTask)
        handler.postDelayed(flushTask, delayMs)
    }
}
