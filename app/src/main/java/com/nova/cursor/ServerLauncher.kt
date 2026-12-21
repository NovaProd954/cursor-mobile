package com.nova.cursor

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import com.nova.cursor.server.Protocol
import io.github.muntashirakon.adb.AdbPairingRequiredException
import java.io.ByteArrayOutputStream
import java.io.IOException

/** Starts our input server as the shell user through the app's own wireless-debugging connection. */
object ServerLauncher {
    private val lock = Any()
    @Volatile private var autoBusy = false
    @Volatile private var lastAuto = 0L

    /** Result of the last automatic start attempt (shown on the main screen). */
    @Volatile var autoText = ""
        private set

    /** Blocking (never on the main thread). [adbPort] is the connection port of Wireless debugging. */
    fun start(ctx: Context, adbPort: Int): String =
        launch(ctx) { adb -> adb.connect("127.0.0.1", adbPort) }

    /** Blocking. Finds the Wireless debugging port by itself (mDNS). */
    fun startAuto(ctx: Context): String =
        launch(ctx) { adb -> adb.autoConnect(ctx, 5000) }

    /**
     * Restarts the server in the background when it is not running and this device was paired
     * before (after a reboot or an app update). At most once every 20 seconds; silent on failure.
     */
    fun autoStartAsync(ctx: Context) {
        if (autoBusy || !Prefs.paired(ctx)) return
        val now = SystemClock.uptimeMillis()
        if (now - lastAuto < 20_000) return
        lastAuto = now
        autoBusy = true
        val app = ctx.applicationContext
        Thread {
            try {
                autoText = "automatic start: " + startAuto(app)
            } catch (t: Throwable) {
                autoText = "automatic start failed: ${t.javaClass.simpleName}"
            } finally {
                autoBusy = false
            }
            Handler(Looper.getMainLooper()).post { CursorService.instance?.refresh() }
        }.start()
    }

    private fun launch(ctx: Context, connectAdb: (AppAdb) -> Boolean): String =
        synchronized(lock) { doLaunch(ctx.applicationContext, connectAdb) }

    private fun doLaunch(ctx: Context, connectAdb: (AppAdb) -> Boolean): String {
        // A compatible server from an earlier attempt may already be up (same persisted port and token).
        if (InputClient.connect(ctx)) return "Server running."

        val adb = AppAdb.get(ctx)
        val apk = ctx.applicationInfo.sourceDir
        val port = Prefs.serverPort(ctx)
        val token = Prefs.serverToken(ctx)
        var stage = "connecting to wireless debugging"
        try {
            if (!adb.isConnected && !connectAdb(adb)) {
                return "Could not connect to wireless debugging. Check that it is on, that you are on " +
                    "Wi-Fi, and that this device is paired."
            }
            Prefs.setPaired(ctx, true)

            // An older (or hung) server may still hold the port: replace it. The [h] keeps this command
            // from matching its own command line.
            stage = "stopping an older server"
            try { shell(adb, "pkill -f '[h]ybridcursor_server'", 3000) } catch (_: Throwable) {}
            Thread.sleep(400)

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
            Prefs.setPaired(ctx, false)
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
