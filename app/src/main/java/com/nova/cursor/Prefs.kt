package com.nova.cursor

import android.content.Context
import android.content.SharedPreferences
import java.security.SecureRandom

object Prefs {
    private fun sp(c: Context): SharedPreferences =
        c.applicationContext.getSharedPreferences("hybrid_cursor", Context.MODE_PRIVATE)

    fun enabled(c: Context) = sp(c).getBoolean("enabled", false)
    fun setEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("enabled", v).apply()

    fun sizeDp(c: Context) = sp(c).getInt("size_dp", 28)
    fun setSizeDp(c: Context, v: Int) = sp(c).edit().putInt("size_dp", v).apply()

    fun outline(c: Context) = sp(c).getBoolean("outline", true)
    fun setOutline(c: Context, v: Boolean) = sp(c).edit().putBoolean("outline", v).apply()

    fun smooth(c: Context) = sp(c).getBoolean("smooth", true)
    fun setSmooth(c: Context, v: Boolean) = sp(c).edit().putBoolean("smooth", v).apply()

    /** True once this device has been paired with (or connected to) this tablet's Wireless debugging. */
    fun paired(c: Context) = sp(c).getBoolean("paired", false)
    fun setPaired(c: Context, v: Boolean) = sp(c).edit().putBoolean("paired", v).apply()

    /** Loopback port of our input server; random on first use, then kept. */
    fun serverPort(c: Context): Int {
        val s = sp(c)
        var p = s.getInt("server_port", 0)
        if (p == 0) {
            p = 20000 + SecureRandom().nextInt(40000)
            s.edit().putInt("server_port", p).apply()
        }
        return p
    }

    /** Shared secret between the app and its input server; random on first use, then kept. */
    fun serverToken(c: Context): String {
        val s = sp(c)
        var t = s.getString("server_token", null)
        if (t == null) {
            val b = ByteArray(24)
            SecureRandom().nextBytes(b)
            t = b.joinToString("") { "%02x".format(it) }
            s.edit().putString("server_token", t).apply()
        }
        return t
    }
}
