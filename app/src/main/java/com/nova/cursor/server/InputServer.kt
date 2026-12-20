package com.nova.cursor.server

import android.os.IBinder
import android.os.Parcel
import android.os.Process
import android.view.InputEvent
import android.view.MotionEvent
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.lang.reflect.Method
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.security.MessageDigest
import kotlin.system.exitProcess

/**
 * Runs as the shell user, started with `app_process` through the app's own wireless-debugging
 * connection (see ServerLauncher). Accepts authenticated connections on 127.0.0.1 and injects
 * the received MotionEvents into the window of the requested app UID.
 *
 * Uses only framework classes: it runs outside any app context.
 */
object InputServer {
    private lateinit var inputManager: Any
    private lateinit var injectMethod: Method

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
        println("listening on 127.0.0.1:$port as uid ${Process.myUid()}")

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
        injectMethod = Class.forName("android.hardware.input.IInputManager").getMethod(
            "injectInputEventToTarget",
            InputEvent::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
        )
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

        while (true) {
            when (inp.readByte().toInt()) {
                Protocol.CMD_EVENT -> {
                    val uid = inp.readInt()
                    val len = inp.readInt()
                    if (len < 0 || len > 65536) return false
                    val buf = ByteArray(len)
                    inp.readFully(buf)
                    out.writeByte(if (injectEvent(buf, uid)) 1 else 0)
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
    }

    private fun injectEvent(bytes: ByteArray, uid: Int): Boolean {
        val p = Parcel.obtain()
        return try {
            p.unmarshall(bytes, 0, bytes.size)
            p.setDataPosition(0)
            val ev = MotionEvent.CREATOR.createFromParcel(p)
            try {
                injectMethod.invoke(inputManager, ev, 0, uid) as Boolean
            } finally {
                ev.recycle()
            }
        } catch (t: Throwable) {
            System.err.println("inject failed: $t")
            false
        } finally {
            p.recycle()
        }
    }
}
