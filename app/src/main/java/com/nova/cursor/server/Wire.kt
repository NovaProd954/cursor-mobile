package com.nova.cursor.server

import android.os.Build
import android.view.MotionEvent
import java.nio.ByteBuffer

/**
 * Compact description of one pointer event (screen coordinates), sent from the app to the server.
 * The server builds a fresh MotionEvent from it and stamps its own times.
 *
 * Layout: int generation, int action, int actionButton, int source, int buttonState, int metaState,
 * byte pointerCount, per pointer { int id, int toolType, float x, float y, float pressure },
 * float vscroll, float hscroll.
 */
object Wire {
    const val MAX_POINTERS = 10
    private const val HEADER = 6 * 4 + 1
    private const val PER_POINTER = 5 * 4
    private const val TAIL = 2 * 4

    class Parsed(
        val generation: Int,
        val action: Int,
        val actionButton: Int,
        val source: Int,
        val buttonState: Int,
        val metaState: Int,
        val ids: IntArray,
        val tools: IntArray,
        val xs: FloatArray,
        val ys: FloatArray,
        val pressures: FloatArray,
        val vscroll: Float,
        val hscroll: Float
    ) {
        val count get() = ids.size
    }

    private fun rawX(e: MotionEvent, i: Int): Float =
        if (Build.VERSION.SDK_INT >= 29) e.getRawX(i) else if (i == 0) e.rawX else e.getX(i) + (e.rawX - e.x)

    private fun rawY(e: MotionEvent, i: Int): Float =
        if (Build.VERSION.SDK_INT >= 29) e.getRawY(i) else if (i == 0) e.rawY else e.getY(i) + (e.rawY - e.y)

    fun encode(e: MotionEvent, generation: Int): ByteArray {
        val n = minOf(e.pointerCount, MAX_POINTERS)
        val b = ByteBuffer.allocate(HEADER + n * PER_POINTER + TAIL)
        b.putInt(generation)
        b.putInt(e.action)
        b.putInt(e.actionButton)
        b.putInt(e.source)
        b.putInt(e.buttonState)
        b.putInt(e.metaState)
        b.put(n.toByte())
        for (i in 0 until n) {
            b.putInt(e.getPointerId(i))
            b.putInt(e.getToolType(i))
            b.putFloat(rawX(e, i))
            b.putFloat(rawY(e, i))
            b.putFloat(e.getPressure(i))
        }
        b.putFloat(e.getAxisValue(MotionEvent.AXIS_VSCROLL))
        b.putFloat(e.getAxisValue(MotionEvent.AXIS_HSCROLL))
        return b.array()
    }

    /** A one-pointer event made from scratch (used to end a gesture whose release never arrived). */
    fun encodeSimple(generation: Int, action: Int, source: Int, tool: Int, x: Float, y: Float): ByteArray {
        val b = ByteBuffer.allocate(HEADER + PER_POINTER + TAIL)
        b.putInt(generation)
        b.putInt(action)
        b.putInt(0)
        b.putInt(source)
        b.putInt(0)
        b.putInt(0)
        b.put(1.toByte())
        b.putInt(0)
        b.putInt(tool)
        b.putFloat(x)
        b.putFloat(y)
        b.putFloat(0f)
        b.putFloat(0f)
        b.putFloat(0f)
        return b.array()
    }

    fun withGeneration(frame: ByteArray, generation: Int): ByteArray {
        val c = frame.copyOf()
        ByteBuffer.wrap(c).putInt(0, generation)
        return c
    }

    fun action(frame: ByteArray): Int = ByteBuffer.wrap(frame).getInt(4)

    /** Null if the frame is malformed. */
    fun parse(buf: ByteArray): Parsed? {
        if (buf.size < HEADER) return null
        val b = ByteBuffer.wrap(buf)
        val generation = b.int
        val action = b.int
        val actionButton = b.int
        val source = b.int
        val buttonState = b.int
        val metaState = b.int
        val n = b.get().toInt()
        if (n < 1 || n > MAX_POINTERS) return null
        if (buf.size != HEADER + n * PER_POINTER + TAIL) return null
        val ids = IntArray(n)
        val tools = IntArray(n)
        val xs = FloatArray(n)
        val ys = FloatArray(n)
        val pr = FloatArray(n)
        for (i in 0 until n) {
            ids[i] = b.int
            tools[i] = b.int
            xs[i] = b.float
            ys[i] = b.float
            pr[i] = b.float
        }
        val v = b.float
        val h = b.float
        return Parsed(generation, action, actionButton, source, buttonState, metaState, ids, tools, xs, ys, pr, v, h)
    }
}
