package com.nova.cursor

import android.Manifest
import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Typeface
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.text.InputType
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView

/** Deliberately plain: default widgets, no styling. */
class MainActivity : Activity() {
    private lateinit var toggle: Button
    private lateinit var info: TextView
    private lateinit var sizeLabel: TextView
    private lateinit var pairPort: EditText
    private lateinit var pairCode: EditText
    private lateinit var connectPort: EditText
    private lateinit var setupText: TextView

    private val ui = Handler(Looper.getMainLooper())
    private var pairDiscovery: AdbDiscovery? = null
    private var connectDiscovery: AdbDiscovery? = null

    private val tick = object : Runnable {
        override fun run() {
            CursorService.instance?.refresh()
            InputClient.tryConnectAsync(this@MainActivity)
            if (!InputClient.ready) ServerLauncher.autoStartAsync(this@MainActivity)
            update()
            ui.postDelayed(this, 1000)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = (12 * resources.displayMetrics.density).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }
        fun label(t: String) = TextView(this).apply { text = t }
        fun button(t: String, onClick: () -> Unit) = Button(this).apply {
            text = t
            setOnClickListener { onClick() }
        }
        fun numberField(h: String) = EditText(this).apply {
            setHint(h)
            inputType = InputType.TYPE_CLASS_NUMBER
        }

        col.addView(label("Hybrid Cursor").apply { textSize = 22f; setTypeface(typeface, Typeface.BOLD) })

        toggle = button("") {
            val on = !Prefs.enabled(this)
            Prefs.setEnabled(this, on)
            if (on) CursorService.instance?.rearm() else CursorService.instance?.refresh()
            update()
        }
        col.addView(toggle)

        info = TextView(this).apply { typeface = Typeface.MONOSPACE }
        col.addView(info)

        sizeLabel = label("Size: ${Prefs.sizeDp(this)} dp")
        col.addView(sizeLabel)
        col.addView(SeekBar(this).apply {
            max = 80 // 16..96 dp
            progress = Prefs.sizeDp(this@MainActivity) - 16
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar, p: Int, fromUser: Boolean) {
                    sizeLabel.text = "Size: ${p + 16} dp"
                }
                override fun onStartTrackingTouch(s: SeekBar) {}
                override fun onStopTrackingTouch(s: SeekBar) {
                    Prefs.setSizeDp(this@MainActivity, s.progress + 16)
                    CursorService.instance?.reload()
                }
            })
        })
        col.addView(CheckBox(this).apply {
            text = "White outline"
            isChecked = Prefs.outline(this@MainActivity)
            setOnCheckedChangeListener { _, v ->
                Prefs.setOutline(this@MainActivity, v)
                CursorService.instance?.reload()
            }
        })
        col.addView(CheckBox(this).apply {
            text = "Smooth motion"
            isChecked = Prefs.smooth(this@MainActivity)
            setOnCheckedChangeListener { _, v ->
                Prefs.setSmooth(this@MainActivity, v)
                CursorService.instance?.reload()
            }
        })

        col.addView(label("\nSetup").apply { setTypeface(typeface, Typeface.BOLD) })
        col.addView(button("1. Open accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        col.addView(label(
            "2. Connect to Wi-Fi (internet not needed). Open Developer options and turn on " +
                "Wireless debugging. First time only: tap \"Pair device with pairing code\", then show this app " +
                "next to it (split screen or floating window). The port fills in by itself; type the 6-digit code and tap Pair."
        ))
        col.addView(button("Open Developer options") {
            try {
                startActivity(Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS))
            } catch (_: Throwable) {
                startActivity(Intent(Settings.ACTION_SETTINGS))
            }
        })
        pairPort = numberField("Pairing port")
        pairCode = numberField("Pairing code (6 digits)")
        col.addView(pairPort)
        col.addView(pairCode)
        col.addView(button("Pair") { pair() })

        col.addView(label(
            "3. After a reboot or an app update the app restarts the input server by itself when Wireless " +
                "debugging is on (give it about 10 seconds). If it does not, enter the connection port and tap the button below."
        ))
        connectPort = numberField("Connection port (shown under Wireless debugging)")
        col.addView(connectPort)
        col.addView(button("Connect and start input server") { startServer() })
        col.addView(button("Stop input server") { Thread { InputClient.quit() }.start() })

        setupText = label("")
        col.addView(setupText)
        col.addView(label("\nStop the cursor at any time: press volume up and volume down together."))

        setContentView(ScrollView(this).apply {
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })

        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
        }
        MouseTracker.start(this)
    }

    override fun onResume() {
        super.onResume()
        CursorService.appInFront = true
        CursorService.instance?.refresh()
        pairDiscovery = AdbDiscovery(this, "_adb-tls-pairing._tcp") { port ->
            runOnUiThread { pairPort.setText(port.toString()) }
        }.also { it.start() }
        connectDiscovery = AdbDiscovery(this, "_adb-tls-connect._tcp") { port ->
            runOnUiThread { connectPort.setText(port.toString()) }
        }.also { it.start() }
        ui.post(tick)
    }

    override fun onPause() {
        ui.removeCallbacks(tick)
        pairDiscovery?.stop()
        connectDiscovery?.stop()
        CursorService.appInFront = false
        CursorService.instance?.refresh()
        super.onPause()
    }

    private fun setup(msg: String) {
        runOnUiThread { setupText.text = msg }
    }

    private fun pair() {
        val port = pairPort.text.toString().trim().toIntOrNull()
        val code = pairCode.text.toString().trim()
        if (port == null || code.length != 6) {
            setup("Enter the pairing port and the 6-digit code shown in the pairing dialog.")
            return
        }
        setup("Pairing...")
        val app = applicationContext
        Thread {
            val msg = try {
                if (AppAdb.get(app).pair("127.0.0.1", port, code)) {
                    Prefs.setPaired(app, true)
                    "Paired. Now tap \"Connect and start input server\"."
                } else {
                    "Pairing was refused. Check the code, and keep the pairing dialog open."
                }
            } catch (t: Throwable) {
                "Pairing failed: ${t.javaClass.simpleName}: ${t.message}"
            }
            setup(msg)
        }.start()
    }

    private fun startServer() {
        val port = connectPort.text.toString().trim().toIntOrNull()
        if (port == null) {
            setup("Enter the connection port from the Wireless debugging screen.")
            return
        }
        setup("Connecting and starting the input server...")
        val app = applicationContext
        Thread {
            val msg = ServerLauncher.start(app, port)
            setup(msg)
            runOnUiThread {
                CursorService.instance?.refresh()
                update()
            }
        }.start()
    }

    private fun versionText(): String = try {
        packageManager.getPackageInfo(packageName, 0).versionName ?: "?"
    } catch (_: Throwable) {
        "?"
    }

    private fun accessibilityOn(): Boolean {
        val me = ComponentName(this, CursorService::class.java).flattenToString()
        val list = Settings.Secure.getString(contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES) ?: ""
        return list.split(':').any { it.equals(me, ignoreCase = true) }
    }

    private fun update() {
        toggle.text = if (Prefs.enabled(this)) "Custom cursor: ON (tap to turn off)" else "Custom cursor: OFF (tap to turn on)"
        info.text = buildString {
            appendLine("Accessibility service: " + if (accessibilityOn()) "enabled" else "NOT enabled")
            appendLine("Input server: " + if (InputClient.ready) "running" else InputClient.statusText)
            appendLine("Mouse: " + (MouseTracker.mouseName ?: "none detected"))
            appendLine("Bluetooth: " + MouseTracker.bluetoothText)
            appendLine("Cursor: " + CursorService.status)
            CursorService.instance?.let { appendLine("Relay: " + it.statsLine()) }
            if (!InputClient.ready && ServerLauncher.autoText.isNotEmpty()) appendLine(ServerLauncher.autoText)
            append("Android: API ${Build.VERSION.SDK_INT}, app ${versionText()}")
        }
    }
}
