package com.plakatanima.uvc

import android.content.Context

class AppPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("plaka_adas_prefs", Context.MODE_PRIVATE)

    var speedLimit: Int
        get() = prefs.getInt("speed_limit", 70)
        set(v) = prefs.edit().putInt("speed_limit", v).apply()

    // 0: DÃ¼ÅŸÃ¼k, 1: Orta, 2: YÃ¼ksek
    var adasSensitivity: Int
        get() = prefs.getInt("adas_sensitivity", 1)
        set(v) = prefs.edit().putInt("adas_sensitivity", v).apply()

    var ttsEnabled: Boolean
        get() = prefs.getBoolean("tts_enabled", true)
        set(v) = prefs.edit().putBoolean("tts_enabled", v).apply()

    var nightMode: Boolean
        get() = prefs.getBoolean("night_mode", false)
        set(v) = prefs.edit().putBoolean("night_mode", v).apply()

    var autoStart: Boolean
        get() = prefs.getBoolean("auto_start", true)
        set(v) = prefs.edit().putBoolean("auto_start", v).apply()

    var autoSnapWatchlist: Boolean
        get() = prefs.getBoolean("auto_snap_watchlist", true)
        set(v) = prefs.edit().putBoolean("auto_snap_watchlist", v).apply()

    fun getWatchlist(): MutableSet<String> {
        return prefs.getStringSet("watchlist", emptySet())?.toMutableSet() ?: mutableSetOf()
    }

    fun saveWatchlist(set: Set<String>) {
        prefs.edit().putStringSet("watchlist", set).apply()
    }
}