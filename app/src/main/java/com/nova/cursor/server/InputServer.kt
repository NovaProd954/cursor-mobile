package com.nova.cursor.server

import android.os.IBinder
import android.os.Process
import android.os.SystemClock
import android.view.InputEvent
import android.view.MotionEvent
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.reflect.InvocationTargetException
import java.lang.reflect.Method
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import kotlin.system.exitProcess

/**
 * Runs as the shell user, started with `app_process` through the app's own wireless-debugging
 * connection (see ServerLauncher). Accepts authenticated connections on 127.0.0.1, builds a fresh
 * MotionEvent from every [Wire] frame (own timestamps, marker device id) and injects it normally,
 * so it lands in whatever window is under the pointer.
 *
 * Uses only framework classes: it runs outside any app context.
 */
object InputServer {
    private lateinit var inputManager: Any
    private lateinit var injectMethod: Method
    private var withTarget = false
    private var setDisplay: Method? = null
    private var setActionButton: Method? = null

    // State of the connection being served.
    private var gestureOn = false
    private var downTime = 0L
    private var last: Wire.Parsed? = null

    @JvmStatic
    fun main(args: Array<String>) {
        if (args.size < 2) {
            System.err.println("usage: InputServer <port> <token>")
            exitProcess(1)
        }
        val port = args[0].toInt()
        val token = args[1]

        try {
            setup()
        } catch (t: Throwable) {
            System.err.println("setup failed: $t")
            t.printStackTrace()
            exitProcess(3)
        }

        val server = try {
            ServerSocket(port, 2, InetAddress.getByName("127.0.0.1"))
        } catch (t: Throwable) {
            System.err.println("bind failed (already running?): $t")
            exitProcess(2)
        }
        println("listening on 127.0.0.1:$port as uid ${Process.myUid()} (injector: " +
            "${if (withTarget) "injectInputEventToTarget" else "injectInputEvent"}, setDisplayId: ${setDisplay != null}, setActionButton: ${setActionButton != null})")

        while (true) {
            val socket = server.accept()
            val quit = try {
                serve(socket, token)
            } catch (t: Throwable) {
                println("client gone: ${t.javaClass.simpleName}")
                false
            } finally {
                try { socket.close() } catch (_: Throwable) {}
            }
            if (quit) {
                println("quit requested")
                exitProcess(0)
            }
        }
    }

    private fun setup() {
        val sm = Class.forName("android.os.ServiceManager")
        val binder = sm.getMethod("getService", String::class.java).invoke(null, "input") as IBinder
        val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
        inputManager = stub.getMethod("asInterface", IBinder::class.java).invoke(null, binder)!!

        val iface = Class.forName("android.hardware.input.IInputManager")
        val int = Int::class.javaPrimitiveType
        try {
            injectMethod = iface.getMethod("injectInputEvent", InputEvent::class.java, int)
            withTarget = false
        } catch (_: NoSuchMethodException) {
            injectMethod = iface.getMethod("injectInputEventToTarget", InputEvent::class.java, int, int)
            withTarget = true
        }
        setDisplay = try {
            InputEvent::class.java.getMethod("setDisplayId", int)
        } catch (_: Throwable) {
            null
        }
        // Hidden API: needed so right-click (context click) reaches apps as a button press.
        setActionButton = try {
            MotionEvent::class.java.getMethod("setActionButton", int)
        } catch (_: Throwable) {
            null
        }
    }

    /** Returns true when the client asked the server to quit. */
    private fun serve(socket: Socket, token: String): Boolean {
        socket.tcpNoDelay = true
        val inp = DataInputStream(BufferedInputStream(socket.getInputStream()))
        val out = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))

        socket.soTimeout = 3000
        val magic = inp.readInt()
        val given = inp.readUTF()
        val ok = magic == Protocol.MAGIC &&
            MessageDigest.isEqual(given.toByteArray(Charsets.UTF_8), token.toByteArray(Charsets.UTF_8))
        out.writeByte(if (ok) 1 else 0)
        out.flush()
        if (!ok) return false
        socket.soTimeout = 0

        gestureOn = false
        last = null
        try {
            while (true) {
                when (inp.readByte().toInt()) {
                    Protocol.CMD_EVENT -> {
                        val len = inp.readInt()
                        if (len < 0 || len > 4096) return false
                        val buf = ByteArray(len)
                        inp.readFully(buf)
                        handleFrame(buf, out)
                        out.flush()
                    }
                    Protocol.CMD_PING -> {
                        out.writeByte(1)
                        out.flush()
                    }
                    Protocol.CMD_QUIT -> return true
                    else -> return false
                }
            }
        } finally {
            // Never leave a button pressed if the app disappears mid-gesture.
            if (gestureOn) {
                try { cancelGesture() } catch (_: Throwable) {}
            }
        }
    }

    private fun handleFrame(buf: ByteArray, out: DataOutputStream) {
        val p = Wire.parse(buf)
        if (p == null) {
            out.writeByte(Protocol.ACK_BAD_FRAME)
            return
        }
        try {
            val masked = p.action and MotionEvent.ACTION_MASK
            val now = SystemClock.uptimeMillis()
            when (masked) {
                MotionEvent.ACTION_DOWN -> {
                    if (gestureOn) cancelGesture()
                    gestureOn = true
                    downTime = now
                }
                MotionEvent.ACTION_MOVE,
                MotionEvent.ACTION_UP,
                MotionEvent.ACTION_CANCEL,
                MotionEvent.ACTION_POINTER_DOWN,
                MotionEvent.ACTION_POINTER_UP,
                MotionEvent.ACTION_BUTTON_PRESS,
                MotionEvent.ACTION_BUTTON_RELEASE -> if (!gestureOn) {
                    // Belongs to a gesture whose start was dropped: nothing to do, not a failure.
                    out.writeByte(Protocol.ACK_OK)
                    return
                }
            }
            val ok = injectParsed(p, if (gestureOn) downTime else now, now)
            if (masked == MotionEvent.ACTION_UP || masked == MotionEvent.ACTION_CANCEL) gestureOn = false
            last = p
            out.writeByte(if (ok) Protocol.ACK_OK else Protocol.ACK_REFUSED)
        } catch (t: Throwable) {
            val cause = (t as? InvocationTargetException)?.targetException ?: t
            System.err.println("inject failed: $cause")
            out.writeByte(Protocol.ACK_ERROR)
            out.writeUTF(cause.toString().take(200))
        }
    }

    private fun cancelGesture() {
        val l = last
        gestureOn = false
        if (l == null) return
        val c = Wire.Parsed(
            l.generation, MotionEvent.ACTION_CANCEL, 0, l.source, 0, 0,
            intArrayOf(l.ids[0]), intArrayOf(l.tools[0]),
            floatArrayOf(l.xs[0]), floatArrayOf(l.ys[0]), floatArrayOf(0f), 0f, 0f
        )
        injectParsed(c, downTime, SystemClock.uptimeMillis())
    }

    private fun injectParsed(p: Wire.Parsed, downTime: Long, eventTime: Long): Boolean {
        val n = p.count
        val props = Array(n) { i ->
            MotionEvent.PointerProperties().apply {
                id = p.ids[i]
                toolType = p.tools[i]
            }
        }
        val coords = Array(n) { i ->
            MotionEvent.PointerCoords().apply {
                x = p.xs[i]
                y = p.ys[i]
                pressure = p.pressures[i]
                size = 1f
            }
        }
        if (p.vscroll != 0f) coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, p.vscroll)
        if (p.hscroll != 0f) coords[0].setAxisValue(MotionEvent.AXIS_HSCROLL, p.hscroll)

        val ev = MotionEvent.obtain(
            downTime, eventTime, p.action, n, props, coords,
            p.metaState, p.buttonState, 1f, 1f,
            Protocol.DEVICE_BASE + (p.generation and 0xFF), 0, p.source, 0
        )
        try {
            if (p.actionButton != 0) setActionButton?.invoke(ev, p.actionButton)
            setDisplay?.invoke(ev, 0)
            val r = if (withTarget) {
                injectMethod.invoke(inputManager, ev, 0, -1)
            } else {
                injectMethod.invoke(inputManager, ev, 0)
            }
            return r as Boolean
        } finally {
            ev.recycle()
        }
    }
}
