package com.nova.cursor

import android.content.pm.PackageManager
import android.os.IBinder
import android.view.InputEvent
import org.lsposed.hiddenapibypass.HiddenApiBypass
import rikka.shizuku.Shizuku
import rikka.shizuku.ShizukuBinderWrapper
import rikka.shizuku.SystemServiceHelper
import java.lang.reflect.Method

/**
 * Re-injects input events through the system input service, with Shizuku's shell
 * privileges, into windows owned by a chosen app UID (so our own overlay is skipped).
 */
object Injector {
    @Volatile var ready = false
        private set
    @Volatile var statusText = "not checked"
        private set

    private var service: Any? = null
    private var method: Method? = null

    /** Checks Shizuku and (re)creates the input service binding. Cheap when already ready. */
    fun prepare(): Boolean {
        try {
            if (!Shizuku.pingBinder()) return fail("Shizuku is not running")
            if (Shizuku.isPreV11()) return fail("Shizuku is too old, update it")
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                return fail("Shizuku is running, permission not granted")
            }
            if (ready && service != null) return true

            HiddenApiBypass.addHiddenApiExemptions("L")
            // Official Shizuku-API pattern: wrap the system service binder so calls run as shell.
            val binder = SystemServiceHelper.getSystemService("input")
                ?: return fail("system input service unavailable")
            val stub = Class.forName("android.hardware.input.IInputManager\$Stub")
            service = stub.getMethod("asInterface", IBinder::class.java)
                .invoke(null, ShizukuBinderWrapper(binder))
            method = Class.forName("android.hardware.input.IInputManager").getMethod(
                "injectInputEventToTarget",
                InputEvent::class.java, Int::class.javaPrimitiveType, Int::class.javaPrimitiveType
            )
            ready = true
            statusText = "ready"
            return true
        } catch (t: Throwable) {
            service = null
            method = null
            return fail("Shizuku setup failed: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    /** Forget the binding, e.g. when the Shizuku binder dies. */
    fun reset() {
        service = null
        method = null
        ready = false
        statusText = "Shizuku stopped"
    }

    private fun fail(msg: String): Boolean {
        ready = false
        statusText = msg
        return false
    }

    /** mode 0 = asynchronous. Returns true when the system accepted the event. */
    fun inject(event: InputEvent, targetUid: Int): Boolean {
        return try {
            method!!.invoke(service, event, 0, targetUid) as Boolean
        } catch (t: Throwable) {
            ready = false
            statusText = "inject failed: ${t.javaClass.simpleName}"
            false
        }
    }
}
