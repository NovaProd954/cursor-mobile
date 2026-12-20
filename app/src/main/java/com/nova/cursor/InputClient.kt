package com.nova.cursor

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.Parcel
import android.os.SystemClock
import android.view.MotionEvent
import com.nova.cursor.server.Protocol
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.LinkedBlockingQueue

/** App side of the link to the shell-privileged input server (loopback, token protected). */
object InputClient {
    @Volatile var ready = false
        private set
    @Volatile var statusText = "not connected"
        private set

    private class Frame(val uid: Int, val bytes: ByteArray)

    private val POISON = Frame(-1, ByteArray(0))
    private val QUIT = Frame(-2, ByteArray(0))

    private val lock = Any()
    private var socket: Socket? = null
    private var queue = LinkedBlockingQueue<Frame>(512)
    @Volatile private var nacks = 0
    @Volatile private var connecting = false
    @Volatile private var lastAttempt = 0L

    /** Blocking: connect and authenticate. Never call from the main thread. */
    fun connect(ctx: Context): Boolean = synchronized(lock) {
        if (ready) return@synchronized true
        val port = Prefs.serverPort(ctx)
        val token = Prefs.serverToken(ctx)
        try {
            val s = Socket()
            s.connect(InetSocketAddress("127.0.0.1", port), 800)
            s.tcpNoDelay = true
            s.keepAlive = true
            val out = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
            val inp = DataInputStream(BufferedInputStream(s.getInputStream()))
            out.writeInt(Protocol.MAGIC)
            out.writeUTF(token)
            out.flush()
            s.soTimeout = 2000
            if (inp.readByte().toInt() != 1) {
                s.close()
                statusText = "server refused the token"
                return@synchronized false
            }
            s.soTimeout = 0

            val q = LinkedBlockingQueue<Frame>(512)
            queue = q
            socket = s
            nacks = 0
            ready = true
            statusText = "connected"
            startThreads(s, q, out, inp)
            true
        } catch (t: Throwable) {
            statusText = "server not running"
            false
        }
    }

    /** Non-blocking: try to reach an already running server, at most every 2 seconds. */
    fun tryConnectAsync(ctx: Context) {
        if (ready || connecting) return
        val now = SystemClock.uptimeMillis()
        if (now - lastAttempt < 2000) return
        lastAttempt = now
        connecting = true
        val app = ctx.applicationContext
        Thread {
            try {
                if (connect(app)) refreshService()
            } finally {
                connecting = false
            }
        }.start()
    }

    /** Queues one event for injection into the window of [uid]. False if not connected or overloaded. */
    fun inject(ev: MotionEvent, uid: Int): Boolean {
        if (!ready) return false
        val p = Parcel.obtain()
        val bytes = try {
            ev.writeToParcel(p, 0)
            p.marshall()
        } finally {
            p.recycle()
        }
        return queue.offer(Frame(uid, bytes))
    }

    /** Asks the server to exit. */
    fun quit() {
        if (ready) queue.offer(QUIT)
    }

    private fun startThreads(s: Socket, q: LinkedBlockingQueue<Frame>, out: DataOutputStream, inp: DataInputStream) {
        Thread({
            try {
                while (true) {
                    val f = q.take()
                    if (f === POISON) break
                    if (f === QUIT) {
                        out.writeByte(Protocol.CMD_QUIT)
                        out.flush()
                        dropped(s, "server stopped")
                        break
                    }
                    out.writeByte(Protocol.CMD_EVENT)
                    out.writeInt(f.uid)
                    out.writeInt(f.bytes.size)
                    out.write(f.bytes)
                    out.flush()
                }
            } catch (t: Throwable) {
                dropped(s, "lost the connection to the server")
            }
        }, "hc-writer").apply { isDaemon = true; start() }

        Thread({
            try {
                while (true) {
                    val ack = inp.readByte().toInt()
                    if (ack == 1) {
                        nacks = 0
                    } else if (++nacks >= 5) {
                        dropped(s, "the server rejects injected events")
                        break
                    }
                }
            } catch (t: Throwable) {
                dropped(s, "server not running")
            }
        }, "hc-reader").apply { isDaemon = true; start() }
    }

    private fun dropped(s: Socket, why: String) {
        var wasCurrent = false
        synchronized(lock) {
            if (socket === s) {
                wasCurrent = true
                socket = null
                ready = false
                statusText = why
                queue.offer(POISON)
            }
        }
        try { s.close() } catch (_: Throwable) {}
        if (wasCurrent) refreshService()
    }

    private fun refreshService() {
        Handler(Looper.getMainLooper()).post { CursorService.instance?.refresh() }
    }
}
