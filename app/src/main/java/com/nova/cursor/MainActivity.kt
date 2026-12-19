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
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.TextView
import rikka.shizuku.Shizuku

/** Deliberately plain: default widgets, no styling. */
class MainActivity : Activity() {
    private lateinit var toggle: Button
    private lateinit var info: TextView
    private lateinit var sizeLabel: TextView
    private val ui = Handler(Looper.getMainLooper())

    private val onBinder = Shizuku.OnBinderReceivedListener {
        runOnUiThread { CursorService.instance?.refresh(); if (::toggle.isInitialized) update() }
    }
    private val onDead = Shizuku.OnBinderDeadListener {
        Injector.reset()
        runOnUiThread { CursorService.instance?.refresh(); if (::toggle.isInitialized) update() }
    }
    private val onPermission = Shizuku.OnRequestPermissionResultListener { _, _ ->
        runOnUiThread { CursorService.instance?.refresh(); if (::toggle.isInitialized) update() }
    }

    private val tick = object : Runnable {
        override fun run() {
            CursorService.instance?.refresh()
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

        sizeLabel = label("")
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
        sizeLabel.text = "Size: ${Prefs.sizeDp(this)} dp"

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

        col.addView(button("1. Open accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        col.addView(button("2. Ask Shizuku for permission") {
            // Same flow as the official Shizuku-API demo.
            try {
                when {
                    !Shizuku.pingBinder() -> openShizuku()
                    Shizuku.isPreV11() -> openShizuku()
                    Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> {}
                    Shizuku.shouldShowRequestPermissionRationale() -> openShizuku() // denied for good: grant it in Shizuku
                    else -> Shizuku.requestPermission(1)
                }
            } catch (_: Throwable) {
                openShizuku()
            }
        })
        col.addView(button("Open Shizuku app") { openShizuku() })
        col.addView(label("Stop at any time: press volume up and volume down together."))

        setContentView(ScrollView(this).apply {
            addView(col, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        })

        if (Build.VERSION.SDK_INT >= 31 &&
            checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
        }
        MouseTracker.start(this)

        // Official Shizuku-API listeners (registered last: the sticky one fires at once).
        Shizuku.addBinderReceivedListenerSticky(onBinder)
        Shizuku.addBinderDeadListener(onDead)
        Shizuku.addRequestPermissionResultListener(onPermission)
    }

    override fun onDestroy() {
        Shizuku.removeBinderReceivedListener(onBinder)
        Shizuku.removeBinderDeadListener(onDead)
        Shizuku.removeRequestPermissionResultListener(onPermission)
        super.onDestroy()
    }

    private fun openShizuku() {
        val i = packageManager.getLaunchIntentForPackage("moe.shizuku.privileged.api")
        if (i != null) startActivity(i)
    }

    override fun onResume() {
        super.onResume()
        CursorService.appInFront = true
        CursorService.instance?.refresh()
        ui.post(tick)
    }

    override fun onPause() {
        ui.removeCallbacks(tick)
        CursorService.appInFront = false
        CursorService.instance?.refresh()
        super.onPause()
    }

    private fun shizukuText(): String = try {
        when {
            !Shizuku.pingBinder() -> "not running"
            Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED -> "running, permission granted"
            else -> "running, permission needed"
        }
    } catch (t: Throwable) {
        "unavailable"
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
            appendLine("Shizuku: " + shizukuText())
            appendLine("Mouse: " + (MouseTracker.mouseName ?: "none detected"))
            appendLine("Bluetooth: " + MouseTracker.bluetoothText)
            append("Cursor: " + CursorService.status)
        }
    }
}
