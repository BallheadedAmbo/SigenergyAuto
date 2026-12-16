package com.example.sigenergyauto

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import com.example.sigenergyauto.data.EndpointPrefs

/** Applies the saved phone-app theme before any activity is created. */
class SigenergyApp : Application() {

    override fun onCreate() {
        super.onCreate()
        applyTheme(EndpointPrefs(this))
    }

    companion object {
        fun applyTheme(prefs: EndpointPrefs) {
            val mode = when (prefs.themeMode) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "dark" -> AppCompatDelegate.MODE_NIGHT_YES
                else -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
            }
            if (AppCompatDelegate.getDefaultNightMode() != mode) {
                AppCompatDelegate.setDefaultNightMode(mode)
            }
        }
    }
}
