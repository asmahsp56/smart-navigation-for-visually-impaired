package com.smartnav

import android.app.Application
import android.preference.PreferenceManager
import android.util.Log
import org.osmdroid.config.Configuration

/**
 * Application-level initialization.
 *
 * 🆓 OpenStreetMap version — no API key, no billing, no Google Cloud setup.
 *
 * We must call Configuration.getInstance().load() before any osmdroid map
 * is created, and we must set a unique user agent so OSM tile servers don't
 * block our requests (they require this in their TOU).
 */
class SmartNavApp : Application() {

    override fun onCreate() {
        super.onCreate()

        // Initialize osmdroid configuration
        val ctx = applicationContext
        val prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        Configuration.getInstance().load(ctx, prefs)

        // REQUIRED by OSM tile servers — must be a unique identifier
        Configuration.getInstance().userAgentValue = packageName

        Log.d("SmartNavApp", "osmdroid initialized with user agent: $packageName")
    }
}
