package com.nova.cursor

import android.content.Context
import com.nova.cursor.server.Protocol
import io.github.muntashirakon.adb.AdbPairingRequiredException

/** Starts our input server as the shell user through the app's own wireless-debugging connection. */
object ServerLauncher {

    /** Blocking (never on the main thread). Returns a human-readable result. */
    fun start(ctx: Context, adbPort: Int): String {
        val adb = AppAdb.get(ctx)
        val apk = ctx.applicationInfo.sourceDir
        val port = Prefs.serverPort(ctx)
        val token = Prefs.serverToken(ctx)
        try {
            if (!adb.isConnected && !adb.connect("127.0.0.1", adbPort)) {
                return "Could not connect to wireless debugging on port $adbPort."
            }

            // Detached on purpose: the server must outlive this ADB connection.
            val cmd = "CLASSPATH=$apk setsid nohup app_process /system/bin " +
                "--nice-name=hybridcursor_server ${Protocol.SERVER_CLASS} $port $token " +
                ">${Protocol.LOG_PATH} 2>&1 </dev/null &"
            shell(adb, cmd)

            for (i in 0 until 24) {
                if (InputClient.connect(ctx)) return "Server running."
                Thread.sleep(250)
            }
            val log = try { shell(adb, "tail -n 12 ${Protocol.LOG_PATH}") } catch (t: Throwable) { "(no log)" }
            return "Server did not start. Log:\n$log"
        } catch (e: AdbPairingRequiredException) {
            return "Not paired yet. Pair first."
        } catch (t: Throwable) {
            return "Failed: ${t.javaClass.simpleName}: ${t.message}"
        } finally {
            try { adb.disconnect() } catch (_: Throwable) {}
        }
    }

    private fun shell(adb: AppAdb, command: String): String {
        val stream = adb.openStream("shell:$command")
        return stream.openInputStream().use { it.readBytes().toString(Charsets.UTF_8) }
    }
}
