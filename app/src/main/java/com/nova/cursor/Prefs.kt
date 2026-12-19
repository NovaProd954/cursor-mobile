package com.nova.cursor

import android.content.Context
import android.content.SharedPreferences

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
}
