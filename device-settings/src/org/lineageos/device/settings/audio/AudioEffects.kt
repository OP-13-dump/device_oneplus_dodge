/*
 * SPDX-FileCopyrightText: 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.AudioPlaybackConfiguration
import android.media.Spatializer
import android.os.Handler
import android.os.HandlerThread
import android.os.IBinder
import android.os.RemoteException
import android.os.UserHandle
import android.util.Log
import com.oplus.audio.effectcenter.IOplusEffectService
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Runs one sound enhancement at a time: O-Reality or Dolby Atmos. */
object AudioEffects {
    const val MODE_OFF = 0
    const val MODE_OREALITY = 1
    const val MODE_DOLBY = 2

    private const val TAG = "AudioEffects"
    private const val PREFS = "audio_effects"
    private const val KEY_MODE = "mode"
    private const val KEY_LAST_OTHER_MODE = "last_other_mode"
    private const val KEY_LAST_EFFECT = "last_effect"
    private const val OREALITY_TIMEOUT_S = 2L
    private const val REAPPLY_DELAY_MS = 500L
    private const val KEY_CALL_BYPASS = "call_bypass"
    private const val COMMUNICATION_RESTORE_DELAY_MS = 8_000L
    private const val COMMUNICATION_RESTORE_RETRY_MS = 1_000L
    private const val RETRY_DELAY_MS = 3000L
    private const val MAX_RETRIES = 10
    private var retries = 0

    const val OREALITY_PACKAGE = "com.oplus.audio.effectcenter"
    const val OREALITY_ACTION = "com.oplus.audioxeffect.controlservice.START"

    private val thread = HandlerThread(TAG).apply { start() }
    private val handler = Handler(thread.looper)
    private val reapply = Runnable { reapplyNow() }
    private var appContext: Context? = null
    @Volatile private var appProfiles: AppProfiles? = null
    @Volatile private var deviceMemory: DeviceMemory? = null

    fun deviceMemory(context: Context): DeviceMemory =
        deviceMemory ?: synchronized(this) {
            deviceMemory ?: DeviceMemory(context).also { deviceMemory = it }
        }

    /** Per-device memory and per-app profiles both pick the profile, so only one runs. */
    fun setDeviceMemoryEnabled(context: Context, enabled: Boolean) {
        if (enabled) appProfiles(context).enabled = false
        deviceMemory(context).enabled = enabled
    }

    fun setAppProfilesEnabled(context: Context, enabled: Boolean) {
        if (enabled) deviceMemory(context).enabled = false
        appProfiles(context).enabled = enabled
    }

    fun appProfiles(context: Context): AppProfiles =
        appProfiles ?: synchronized(this) {
            appProfiles ?: AppProfiles(context, handler).also { appProfiles = it }
        }
    private var monitoring = false

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getMode(context: Context): Int = prefs(context).getInt(KEY_MODE, MODE_OFF)

    fun setMode(context: Context, mode: Int) {
        val p = prefs(context)
        val old = p.getInt(KEY_MODE, MODE_OFF)
        val edit = p.edit().putInt(KEY_MODE, mode)
        if (mode == MODE_DOLBY && old != MODE_DOLBY) edit.putInt(KEY_LAST_OTHER_MODE, old)
        edit.apply()
        apply(context)
    }

    /** Toggles Dolby, returning to the previous mode when it is switched off (QS tile). */
    fun toggleDolby(context: Context) {
        if (getMode(context) == MODE_DOLBY) {
            setMode(context, prefs(context).getInt(KEY_LAST_OTHER_MODE, MODE_OREALITY))
        } else {
            setMode(context, MODE_DOLBY)
        }
    }

    /** Turns the effect off, or back on to the one used last (Audio effects tile). */
    fun toggleEffects(context: Context) {
        val mode = getMode(context)
        if (mode != MODE_OFF) {
            prefs(context).edit().putInt(KEY_LAST_EFFECT, mode).apply()
            setMode(context, MODE_OFF)
        } else {
            setMode(context, prefs(context).getInt(KEY_LAST_EFFECT, MODE_DOLBY))
        }
    }

    /** Blocking, never on the main thread: runs [block] against AudioEffectCenter. */
    fun <T> withOrealityBlocking(context: Context, block: (IOplusEffectService) -> T): T? {
        val done = CountDownLatch(1)
        var result: T? = null
        withOreality(context.applicationContext) { service ->
            try {
                if (service != null) result = block(service)
            } catch (e: RemoteException) {
                Log.e(TAG, "AudioEffectCenter call failed", e)
            } catch (e: RuntimeException) {
                Log.e(TAG, "AudioEffectCenter call failed", e)
            } finally {
                done.countDown()
            }
        }
        done.await(OREALITY_TIMEOUT_S, TimeUnit.SECONDS)
        return result
    }

    /** Enforces the stored mode; on first run, adopts O-Reality's current state instead. */
    fun apply(context: Context) {
        val app = context.applicationContext
        appContext = app
        handler.post {
            if (!prefs(app).contains(KEY_MODE)) {
                adoptInitialMode(app)
                return@post
            }
            SpatialAudio.applyStereo(app)
            when (getMode(app)) {
                MODE_DOLBY -> {
                    DolbyController.get(app).setEnabled(true)
                    setOrealityEnabled(app, false, force = true)
                    retryIfUnavailable(app)
                }
                MODE_OREALITY -> {
                    DolbyController.get(app).disable()
                    setOrealityEnabled(app, true)
                }
                else -> {
                    DolbyController.get(app).disable()
                    setOrealityEnabled(app, false, force = true)
                }
            }
        }
    }

    /** Re-applies the mode whenever playback starts or the output device changes. */
    fun startMonitoring(context: Context) {
        val app = context.applicationContext
        appContext = app
        if (monitoring) return
        monitoring = true
        appProfiles(app).start()
        deviceMemory(app).prime()
        val am = app.getSystemService(AudioManager::class.java)
        am.registerAudioPlaybackCallback(object : AudioManager.AudioPlaybackCallback() {
            override fun onPlaybackConfigChanged(configs: MutableList<AudioPlaybackConfiguration>) {
                if (configs.any { it.isActive }) scheduleReapply()
            }
        }, handler)
        // A restarted audioserver drops every effect, including the global DAP.
        am.addOnModeChangedListener({ handler.post(it) }) { mode ->
            updateCommunicationBypass(app, mode)
        }
        updateCommunicationBypass(app)
        am.setAudioServerStateCallback({ handler.post(it) }, object : AudioManager.AudioServerStateCallback() {
            override fun onAudioServerUp() {
                scheduleReapply(deviceChanged = true)
            }
        })
        // Switching spatial audio rebuilds the media output, and AudioX comes back on with it.
        am.spatializer.addOnSpatializerStateChangedListener({ handler.post(it) },
            object : Spatializer.OnSpatializerStateChangedListener {
                override fun onSpatializerEnabledChanged(spat: Spatializer, enabled: Boolean) {
                    scheduleReapply(outputRebuilt = true)
                }

                override fun onSpatializerAvailableChanged(spat: Spatializer, available: Boolean) {
                    scheduleReapply(outputRebuilt = true)
                }
            })
        am.registerAudioDeviceCallback(object : AudioDeviceCallback() {
            override fun onAudioDevicesAdded(added: Array<AudioDeviceInfo>) {
                scheduleReapply(deviceChanged = true)
            }

            override fun onAudioDevicesRemoved(removed: Array<AudioDeviceInfo>) {
                scheduleReapply(deviceChanged = true)
            }
        }, handler)
    }

    private var pendingDeviceChange = false
    private var pendingOutputRebuilt = false

    /** Bypass Dolby during calls and VoIP, so the speaker is not left quieter afterwards. */
    fun isCallBypassEnabled(context: Context) = prefs(context).getBoolean(KEY_CALL_BYPASS, true)

    fun setCallBypassEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_CALL_BYPASS, enabled).apply()
        handler.post { updateCommunicationBypass(context.applicationContext) }
    }

    private fun isCommunicationMode(mode: Int) =
        mode == AudioManager.MODE_IN_COMMUNICATION || mode == AudioManager.MODE_IN_CALL

    private val restoreAfterCommunication = object : Runnable {
        override fun run() {
            val app = appContext ?: return
            val am = app.getSystemService(AudioManager::class.java)
            if (am.mode != AudioManager.MODE_NORMAL) {
                handler.postDelayed(this, COMMUNICATION_RESTORE_RETRY_MS)
                return
            }
            Log.d(TAG, "Communication route settle window ended, restoring Dolby state")
            DolbyController.get(app).setCommunicationBypass(false)
            scheduleReapply(deviceChanged = true)
        }
    }

    private fun updateCommunicationBypass(app: Context, mode: Int? = null) {
        val am = app.getSystemService(AudioManager::class.java)
        val current = mode ?: am.mode
        val dolby = DolbyController.get(app)
        handler.removeCallbacks(restoreAfterCommunication)
        when {
            !isCallBypassEnabled(app) -> dolby.setCommunicationBypass(false)
            isCommunicationMode(current) -> dolby.setCommunicationBypass(true)
            current == AudioManager.MODE_NORMAL && dolby.communicationBypass ->
                handler.postDelayed(restoreAfterCommunication, COMMUNICATION_RESTORE_DELAY_MS)
        }
    }

    /** Re-applies the stored mode soon, for example after the DAP lost its control. */
    fun requestReapply() = scheduleReapply()

    /** The DAP can fail to load early in boot, before the DMS service is up: try again. */
    private fun retryIfUnavailable(app: Context) {
        if (getMode(app) != MODE_DOLBY) return
        if (DolbyController.get(app).effectState().exists) {
            retries = 0
            return
        }
        if (retries++ >= MAX_RETRIES) {
            Log.e(TAG, "Dolby effect still unavailable after $MAX_RETRIES retries")
            return
        }
        handler.postDelayed({
            DolbyController.get(app).reapply()
            retryIfUnavailable(app)
        }, RETRY_DELAY_MS)
    }

    private fun scheduleReapply(deviceChanged: Boolean = false, outputRebuilt: Boolean = false) {
        if (deviceChanged) pendingDeviceChange = true
        if (deviceChanged || outputRebuilt) pendingOutputRebuilt = true
        handler.removeCallbacks(reapply)
        handler.postDelayed(reapply, REAPPLY_DELAY_MS)
    }

    private fun reapplyNow() {
        val app = appContext ?: return
        val deviceChanged = pendingDeviceChange
        val outputRebuilt = pendingOutputRebuilt
        pendingDeviceChange = false
        pendingOutputRebuilt = false
        if (DolbyController.get(app).communicationBypass) {
            if (deviceChanged) pendingDeviceChange = true
            if (outputRebuilt) pendingOutputRebuilt = true
            return
        }
        if (deviceChanged) deviceMemory(app).onOutputChanged()
        // The output switcher moves media without adding or removing a device.
        SpatialAudio.applyStereo(app)
        when (getMode(app)) {
            MODE_DOLBY -> {
                DolbyController.get(app).reapply()
                setOrealityEnabled(app, false, force = outputRebuilt)
            }
            MODE_OFF -> setOrealityEnabled(app, false, force = outputRebuilt)
        }
    }

    private fun adoptInitialMode(app: Context) {
        withOreality(app) { service ->
            val enabled = service?.let {
                try {
                    it.enabled
                } catch (e: RemoteException) {
                    false
                }
            } ?: false
            prefs(app).edit()
                .putInt(KEY_MODE, if (enabled) MODE_OREALITY else MODE_OFF)
                .apply()
        }
    }

    /** With [force], toggle a stale off on and off so AudioEffectCenter really disables AudioX. */
    private fun setOrealityEnabled(app: Context, enabled: Boolean, force: Boolean = false) {
        withOreality(app) { service ->
            try {
                if (service == null) return@withOreality
                if (service.enabled != enabled) {
                    service.setEnabled(enabled)
                } else if (force && !enabled) {
                    service.setEnabled(true)
                    service.setEnabled(false)
                }
            } catch (e: RemoteException) {
                Log.e(TAG, "AudioEffectCenter call failed", e)
            } catch (e: RuntimeException) {
                Log.e(TAG, "AudioEffectCenter call failed", e)
            }
        }
    }

    /** Binds AudioEffectCenter for one call; [block] gets null when it is not installed. */
    private fun withOreality(app: Context, block: (IOplusEffectService?) -> Unit) {
        val connection = object : ServiceConnection {
            override fun onServiceConnected(name: ComponentName, binder: IBinder) {
                handler.post {
                    block(IOplusEffectService.Stub.asInterface(binder))
                    try {
                        app.unbindService(this)
                    } catch (e: IllegalArgumentException) {
                        // already unbound
                    }
                }
            }

            override fun onServiceDisconnected(name: ComponentName) {}
        }
        val intent = Intent(OREALITY_ACTION).setPackage(OREALITY_PACKAGE)
        val bound = try {
            app.bindServiceAsUser(intent, connection, Context.BIND_AUTO_CREATE, UserHandle.SYSTEM)
        } catch (e: RuntimeException) {
            Log.e(TAG, "Cannot bind to AudioEffectCenter", e)
            false
        }
        if (!bound) {
            try {
                app.unbindService(connection)
            } catch (e: IllegalArgumentException) {
                // never bound
            }
            block(null)
        }
    }
}
