/*
 * Copyright (C) 2024-2025 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.app.usage.UsageEvents
import android.app.usage.UsageStatsManager
import android.content.Context
import android.os.Handler
import android.os.PowerManager
import android.util.Log

/**
 * Dolby profiles assigned to apps: while an assigned app is in the foreground its profile plays,
 * and the user's own profile comes back when they leave it.
 */
class AppProfiles(context: Context, private val handler: Handler) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS_APPS, Context.MODE_PRIVATE)
    private val settings = appContext.getSharedPreferences(PREFS_SETTINGS, Context.MODE_PRIVATE)
    private val usage = appContext.getSystemService(UsageStatsManager::class.java)
    private val power = appContext.getSystemService(PowerManager::class.java)
    private var lastPackage: String? = null
    private var running = false

    var enabled: Boolean
        get() = settings.getBoolean(KEY_ENABLED, false)
        set(value) {
            settings.edit().putBoolean(KEY_ENABLED, value).apply()
            if (value) start() else stop()
        }

    /** Only switch while headphones are connected. */
    var headphoneOnly: Boolean
        get() = settings.getBoolean(KEY_HEADPHONE_ONLY, false)
        set(value) = settings.edit().putBoolean(KEY_HEADPHONE_ONLY, value).apply()

    fun getAppProfile(packageName: String): Int = prefs.getInt(packageName, -1)

    fun setAppProfile(packageName: String, profile: Int) {
        if (profile < 0) {
            prefs.edit().remove(packageName).apply()
        } else {
            prefs.edit().putInt(packageName, profile).apply()
        }
    }

    fun getAppsWithProfiles(): Map<String, Int> =
        prefs.all.mapNotNull { (key, value) -> if (value is Int) key to value else null }.toMap()

    fun clearAllAppProfiles() {
        prefs.edit().clear().apply()
    }

    private val check = object : Runnable {
        override fun run() {
            if (!running) return
            if (power.isInteractive) checkForegroundApp()
            handler.postDelayed(this, CHECK_INTERVAL)
        }
    }

    fun start() {
        if (running || !enabled) return
        running = true
        handler.post(check)
    }

    fun stop() {
        running = false
        handler.removeCallbacks(check)
        lastPackage = null
        DolbyController.get(appContext).setProfileOverride(null)
    }

    private fun checkForegroundApp() {
        val packageName = foregroundPackage() ?: return
        if (packageName == lastPackage) return
        lastPackage = packageName
        handler.postDelayed({ switchFor(packageName) }, SWITCH_DELAY)
    }

    private fun switchFor(packageName: String) {
        val dolby = DolbyController.get(appContext)
        if (headphoneOnly &&
            DolbyTuning.currentEndpoint(appContext) != DolbyTuning.Endpoint.HEADPHONE
        ) {
            dolby.setProfileOverride(null)
            return
        }
        val assigned = getAppProfile(packageName)
        Log.d(TAG, "Foreground $packageName -> profile $assigned")
        dolby.setProfileOverride(assigned.takeIf { it >= 0 })
    }

    private fun foregroundPackage(): String? {
        val now = System.currentTimeMillis()
        val events = usage.queryEvents(now - CHECK_INTERVAL - 1000, now)
        val event = UsageEvents.Event()
        var last: String? = null
        while (events.hasNextEvent()) {
            events.getNextEvent(event)
            if (event.eventType == UsageEvents.Event.ACTIVITY_RESUMED) last = event.packageName
        }
        return last
    }

    companion object {
        private const val TAG = "DolbyAppProfiles"
        private const val PREFS_APPS = "app_profiles"
        private const val PREFS_SETTINGS = "dolby_app_profiles"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_HEADPHONE_ONLY = "headphone_only"
        private const val CHECK_INTERVAL = 2000L
        private const val SWITCH_DELAY = 300L
    }
}
