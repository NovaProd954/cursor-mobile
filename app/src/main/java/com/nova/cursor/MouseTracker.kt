package com.nova.cursor

import android.bluetooth.BluetoothDevice
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.input.InputManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.InputDevice

/** Tracks whether a mouse is attached (input devices) and Bluetooth connect/disconnect events. */
object MouseTracker {
    @Volatile var mouseName: String? = null
        private set
    @Volatile var bluetoothText: String = "no Bluetooth event seen yet"
        private set

    /** Called on the main thread whenever the set of input devices changes. */
    var onMouseChanged: (() -> Unit)? = null

    private var registered = false

    private val deviceListener = object : InputManager.InputDeviceListener {
        override fun onInputDeviceAdded(deviceId: Int) = changed()
        override fun onInputDeviceRemoved(deviceId: Int) = changed()
        override fun onInputDeviceChanged(deviceId: Int) = changed()
    }

    private val btReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            val dev: BluetoothDevice? = if (Build.VERSION.SDK_INT >= 33) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
            val name = try {
                dev?.name ?: dev?.address ?: "unknown device"
            } catch (e: SecurityException) {
                dev?.address ?: "unknown device (allow Nearby devices to see its name)"
            }
            bluetoothText = when (intent.action) {
                BluetoothDevice.ACTION_ACL_CONNECTED -> "$name connected"
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> "$name disconnected"
                else -> bluetoothText
            }
        }
    }

    private fun scan(): String? {
        for (id in InputDevice.getDeviceIds()) {
            val d = InputDevice.getDevice(id) ?: continue
            if (d.isVirtual) continue
            if (d.supportsSource(InputDevice.SOURCE_MOUSE)) return d.name
        }
        return null
    }

    private fun changed() {
        mouseName = scan()
        onMouseChanged?.invoke()
    }

    /** Safe to call repeatedly. */
    fun start(context: Context) {
        val app = context.applicationContext
        if (!registered) {
            registered = true
            val im = app.getSystemService(Context.INPUT_SERVICE) as InputManager
            im.registerInputDeviceListener(deviceListener, Handler(Looper.getMainLooper()))
            val f = IntentFilter().apply {
                addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
            }
            if (Build.VERSION.SDK_INT >= 33) {
                app.registerReceiver(btReceiver, f, Context.RECEIVER_EXPORTED)
            } else {
                app.registerReceiver(btReceiver, f)
            }
        }
        mouseName = scan()
    }
}
