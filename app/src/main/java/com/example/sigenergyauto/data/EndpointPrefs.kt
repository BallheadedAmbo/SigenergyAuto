package com.example.sigenergyauto.data

import android.content.Context

class EndpointPrefs(context: Context) {
    private val prefs = context.getSharedPreferences("sigenergy_prefs", Context.MODE_PRIVATE)

    var email: String
        get() = prefs.getString("email", "") ?: ""
        set(value) = prefs.edit().putString("email", value.trim()).apply()

    var password: String
        get() = prefs.getString("password", "") ?: ""
        set(value) = prefs.edit().putString("password", value).apply()

    var region: String
        get() = prefs.getString("region", "aus") ?: "aus"
        set(value) = prefs.edit().putString("region", value.trim().lowercase()).apply()

    var useDemoMode: Boolean
        get() = prefs.getBoolean("use_demo_mode", false)
        set(value) = prefs.edit().putBoolean("use_demo_mode", value).apply()

    var accessToken: String
        get() = prefs.getString("access_token", "") ?: ""
        set(value) = prefs.edit().putString("access_token", value).apply()

    var refreshToken: String
        get() = prefs.getString("refresh_token", "") ?: ""
        set(value) = prefs.edit().putString("refresh_token", value).apply()

    var tokenExpiresAtMs: Long
        get() = prefs.getLong("token_expires_at_ms", 0L)
        set(value) = prefs.edit().putLong("token_expires_at_ms", value).apply()

    var stationId: String
        get() = prefs.getString("station_id", "") ?: ""
        set(value) = prefs.edit().putString("station_id", value).apply()

    var stationName: String
        get() = prefs.getString("station_name", "") ?: ""
        set(value) = prefs.edit().putString("station_name", value).apply()

    /** Usable battery capacity reported by SigenCloud, in kWh. */
    var batteryCapacityKwh: Double
        get() = prefs.getFloat("battery_capacity_kwh", 0f).toDouble().coerceAtLeast(0.0)
        set(value) = prefs.edit().putFloat("battery_capacity_kwh", value.toFloat().coerceAtLeast(0f)).apply()

    /** How often the car screen polls SigenCloud while the data is fresh. */
    var refreshIntervalSec: Int
        get() = prefs.getInt("refresh_interval_sec", DEFAULT_REFRESH_SEC).coerceIn(5, 300)
        set(value) = prefs.edit().putInt("refresh_interval_sec", value.coerceIn(5, 300)).apply()

    /** Slow the car-screen polling down while the station reports offline or fetches fail. */
    var backOffWhenOffline: Boolean
        get() = prefs.getBoolean("back_off_when_offline", true)
        set(value) = prefs.edit().putBoolean("back_off_when_offline", value).apply()

    /** "system", "light" or "dark". Phone app only; the car host controls its own colours. */
    var themeMode: String
        get() = prefs.getString("theme_mode", "system") ?: "system"
        set(value) = prefs.edit().putString("theme_mode", value).apply()

    fun restoreDefaultSettings() {
        prefs.edit()
            .putInt("refresh_interval_sec", DEFAULT_REFRESH_SEC)
            .putBoolean("back_off_when_offline", true)
            .putString("theme_mode", "system")
            .apply()
    }

    val userDeviceId: String
        get() {
            val existing = prefs.getString("user_device_id", null)
            if (!existing.isNullOrBlank()) return existing
            val generated = System.currentTimeMillis().toString()
            prefs.edit().putString("user_device_id", generated).apply()
            return generated
        }

    fun hasCredentials(): Boolean = email.isNotBlank() && password.isNotBlank()

    fun clearAuthCache() {
        prefs.edit()
            .remove("access_token")
            .remove("refresh_token")
            .remove("token_expires_at_ms")
            .remove("station_id")
            .remove("station_name")
            .remove("battery_capacity_kwh")
            .apply()
    }

    fun clearAllCredentials() {
        prefs.edit()
            .remove("email")
            .remove("password")
            .remove("access_token")
            .remove("refresh_token")
            .remove("token_expires_at_ms")
            .remove("station_id")
            .remove("station_name")
            .remove("battery_capacity_kwh")
            .apply()
    }

    companion object {
        const val DEFAULT_REFRESH_SEC = 15
    }
}
