package com.nova.cursor

import android.content.Context
import com.nova.cursor.server.Protocol
import io.github.muntashirakon.adb.AdbPairingRequiredException
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Starts our input server as the shell user through the app's own wireless-debugging connection. */
object ServerLauncher {

    /** Blocking (never on the main thread). Returns a human-readable result. */
    fun start(ctx: Context, adbPort: Int): String {
        // A server from an earlier attempt may already be up (same persisted port and token).
        if (InputClient.connect(ctx)) return "Server running."

        val adb = AppAdb.get(ctx)
        val apk = ctx.applicationInfo.sourceDir
        val port = Prefs.serverPort(ctx)
        val token = Prefs.serverToken(ctx)
        var stage = "connecting to wireless debugging"
        try {
            if (!adb.isConnected && !adb.connect("127.0.0.1", adbPort)) {
                return "Could not connect to wireless debugging on port $adbPort. " +
                    "Check the connection port (not the pairing port) and that this device is paired."
            }

            // Detached on purpose: the server must outlive this ADB connection, and with all three
            // standard streams redirected the shell can exit at once.
            stage = "starting the server"
            val cmd = "CLASSPATH=$apk setsid nohup app_process /system/bin " +
                "--nice-name=hybridcursor_server ${Protocol.SERVER_CLASS} $port $token " +
                ">${Protocol.LOG_PATH} 2>&1 </dev/null &"
            shell(adb, cmd)

            stage = "waiting for the server"
            for (i in 0 until 40) {
                if (InputClient.connect(ctx)) return "Server running."
                Thread.sleep(250)
            }

            stage = "reading the server log"
            val log = try { shell(adb, "tail -n 12 ${Protocol.LOG_PATH}").trim() } catch (t: Throwable) { "" }
            return "Server did not start.\n" + if (log.isEmpty()) "(the log is empty)" else "Log:\n$log"
        } catch (e: AdbPairingRequiredException) {
            return "Not paired yet. Pair first."
        } catch (t: Throwable) {
            return "Failed while $stage: ${t.javaClass.simpleName}: ${t.message}\n" +
                t.stackTrace.take(4).joinToString("\n") { "  at ${it.className.substringAfterLast('.')}.${it.methodName}:${it.lineNumber}" }
        } finally {
            try { adb.disconnect() } catch (_: Throwable) {}
        }
    }

    /**
     * Runs a short shell command and returns what it printed.
     *
     * libadb-android does not return -1 when the remote shell exits: it throws
     * IOException("Stream closed.") from read(). For a command that simply ends that is the normal
     * end of output, so the read runs on its own thread, treats that exception as the end, and gives
     * up after [waitMs] in case the command never ends.
     */
    private fun shell(adb: AppAdb, command: String, waitMs: Long = 5000): String {
        val stream = adb.openStream("shell:$command")
        val input = stream.openInputStream()
        val out = ByteArrayOutputStream()
        val reader = Thread {
            val buf = ByteArray(4096)
            try {
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    out.write(buf, 0, n)
                }
            } catch (_: IOException) {
                // end of output (remote side closed the stream)
            }
        }
        reader.isDaemon = true
        reader.start()
        reader.join(waitMs)
        try { stream.close() } catch (_: Throwable) {}
        reader.join(500)
        return out.toByteArray().toString(Charsets.UTF_8)
    }
}
