package com.nova.cursor

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.view.Choreographer
import android.view.MotionEvent
import android.view.PointerIcon
import android.view.View

/**
 * Full-screen transparent view. It hides the system pointer (null pointer icon), draws the
 * Rust-rendered cursor at the pointer position and hands every event to the service,
 * which passes it on to the app underneath.
 */
class OverlayView(context: Context, private val owner: CursorService) : View(context) {
    private var sprite: Bitmap? = null
    private var hotX = 0f
    private var hotY = 0f
    private val paint = Paint(Paint.FILTER_BITMAP_FLAG)
    private val loc = IntArray(2)
    private var havePointer = false
    private var animating = false
    private var lastFrameNs = 0L
    private val frame = Choreographer.FrameCallback { ns -> onFrame(ns) }

    init {
        pointerIcon = PointerIcon.getSystemIcon(context, PointerIcon.TYPE_NULL)
        rebuild()
    }

    /** Re-renders the sprite and applies smoothing; call after a settings change. */
    fun rebuild() {
        val px = (Prefs.sizeDp(context) * resources.displayMetrics.density).toInt()
        val n = NativeCore.nativeRender(px, if (Prefs.outline(context)) 1 else 0)
        val buf = IntArray(n * n) { NativeCore.nativePixel(it) }
        sprite = Bitmap.createBitmap(buf, n, n, Bitmap.Config.ARGB_8888)
        hotX = NativeCore.nativeHotX()
        hotY = NativeCore.nativeHotY()
        NativeCore.nativeSetSmoothMs(if (Prefs.smooth(context)) SMOOTH_MS else 0f)
        invalidate()
    }

    /** Moves the cursor target to the pointer position of a mouse event. */
    fun track(e: MotionEvent) {
        if (e.actionMasked == MotionEvent.ACTION_HOVER_EXIT) return
        val x = e.rawX
        val y = e.rawY
        if (!havePointer) {
            NativeCore.nativeSnap(x, y)
            havePointer = true
        }
        NativeCore.nativeTarget(x, y)
        kick()
    }

    private fun kick() {
        if (!animating) {
            animating = true
            lastFrameNs = 0L
            Choreographer.getInstance().postFrameCallback(frame)
        }
    }

    private fun onFrame(ns: Long) {
        val dtMs = if (lastFrameNs == 0L) 8f else (ns - lastFrameNs) / 1_000_000f
        lastFrameNs = ns
        val moving = NativeCore.nativeStep(dtMs) != 0
        invalidate()
        if (moving) {
            Choreographer.getInstance().postFrameCallback(frame)
        } else {
            animating = false
            lastFrameNs = 0L
        }
    }

    override fun onDraw(canvas: Canvas) {
        val s = sprite ?: return
        if (!havePointer) return
        getLocationOnScreen(loc)
        canvas.drawBitmap(
            s,
            NativeCore.nativeX() - loc[0] - hotX,
            NativeCore.nativeY() - loc[1] - hotY,
            paint
        )
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        owner.onOverlayEvent(this, event)
        return true
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        owner.onOverlayEvent(this, event)
        return true
    }

    override fun onDetachedFromWindow() {
        Choreographer.getInstance().removeFrameCallback(frame)
        animating = false
        super.onDetachedFromWindow()
    }

    private companion object {
        const val SMOOTH_MS = 22f
    }
}
