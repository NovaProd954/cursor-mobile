package com.nova.cursor

import android.accessibilityservice.AccessibilityService
import android.graphics.PixelFormat
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.WindowManager
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityWindowInfo

/**
 * Hosts the overlay. While active, the overlay sits on top of everything, hides the system
 * pointer and draws our cursor. Every mouse/touch event it receives is re-injected (through
 * our own input server) into the topmost app window under the pointer, so apps keep working normally.
 *
 * Safety: the overlay is only shown when enabled + a mouse is connected + the input server is running + the
 * Hybrid Cursor app itself is not in front. Volume up + volume down together stops it.
 */
class CursorService : AccessibilityService() {

    companion object {
        @Volatile var instance: CursorService? = null
        @Volatile var status: String = "service not running"
        /** Set by MainActivity so the overlay never covers the app's own controls. */
        @Volatile var appInFront: Boolean = false

        private const val NO_TARGET = -1
        private const val OWN = -2
    }

    private lateinit var wm: WindowManager
    private var overlay: OverlayView? = null
    private var stopped: String? = null

    private val uidCache = HashMap<Int, Int>()
    private var lastLookup = 0L
    private var lastUid = NO_TARGET
    private var gestureUid = NO_TARGET
    private var gestureActive = false
    private var failures = 0
    private val sent = ArrayDeque<Long>()
    private val volDown = BooleanArray(2)

    private val handler = Handler(Looper.getMainLooper())
    private val tick = object : Runnable {
        override fun run() {
            refresh()
            handler.postDelayed(this, 2000)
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

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED ||
            event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
        ) {
            uidCache.clear()
        }
    }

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
        if (!InputClient.ready) {
            InputClient.tryConnectAsync(this)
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
        refresh()
    }

    /** Settings (size, outline, smoothing) changed. */
    fun reload() {
        overlay?.rebuild()
    }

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
        lp.gravity = android.view.Gravity.TOP or android.view.Gravity.START
        if (Build.VERSION.SDK_INT >= 30) {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
        } else {
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
        }
        val v = OverlayView(this, this)
        try {
            wm.addView(v, lp)
            overlay = v
        } catch (t: Throwable) {
            stopWith("overlay failed: ${t.javaClass.simpleName}")
        }
    }

    private fun removeOverlay() {
        val v = overlay ?: return
        overlay = null
        try { wm.removeView(v) } catch (_: Throwable) {}
        gestureActive = false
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
        // Loopback guard: if Android ever delivers an event we injected back to our own
        // overlay, UID targeting is not working. Stop at once instead of looping.
        if (sent.contains(sig(e))) {
            stopWith("stopped: Android ignored UID targeting (loopback)")
            return
        }
        if (e.getToolType(0) == MotionEvent.TOOL_TYPE_MOUSE) view.track(e)
        forward(e)
    }

    private fun sig(e: MotionEvent): Long {
        var h = e.eventTime
        h = h * 31 + e.actionMasked
        h = h * 31 + e.rawX.toRawBits()
        h = h * 31 + e.rawY.toRawBits()
        return h
    }

    private fun forward(e: MotionEvent) {
        val a = e.actionMasked
        val uid: Int
        if (a == MotionEvent.ACTION_DOWN) {
            gestureUid = uidAt(e.rawX, e.rawY, true)
            gestureActive = true
            uid = gestureUid
        } else if (gestureActive) {
            uid = gestureUid
        } else {
            uid = uidAt(e.rawX, e.rawY, false)
        }
        if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) gestureActive = false
        if (uid < 0) return

        if (!InputClient.ready) {
            refresh()
            return
        }
        val copy = MotionEvent.obtain(e)
        sent.addLast(sig(copy))
        if (sent.size > 32) sent.removeFirst()
        val ok = InputClient.inject(copy, uid)
        copy.recycle()
        if (ok) {
            failures = 0
        } else if (++failures >= 5) {
            stopWith("stopped: input injection keeps failing")
        }
    }

    /** UID of the topmost window under the point, skipping our own overlay. */
    private fun uidAt(x: Float, y: Float, force: Boolean): Int {
        val now = SystemClock.uptimeMillis()
        if (!force && now - lastLookup < 120) return lastUid
        lastLookup = now

        val ws = try { windows } catch (t: Throwable) { return lastUid }
        val r = Rect()
        var found = NO_TARGET
        for (w in ws.sortedByDescending { it.layer }) {
            if (w.type == AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY) continue
            w.getBoundsInScreen(r)
            if (!r.contains(x.toInt(), y.toInt())) continue
            var uid = uidCache[w.id]
            if (uid == null) {
                val pkg = try { w.root?.packageName?.toString() } catch (t: Throwable) { null }
                if (pkg == null) continue
                uid = if (pkg == packageName) {
                    OWN
                } else {
                    try { packageManager.getApplicationInfo(pkg, 0).uid } catch (t: Throwable) { continue }
                }
                uidCache[w.id] = uid
            }
            found = uid
            break
        }
        lastUid = found
        return found
    }
}
