/*
 * SPDX-FileCopyrightText: 2026 The PenguinOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.content.Context
import android.media.AudioManager
import android.os.ParcelFileDescriptor
import android.os.ServiceManager
import android.os.SystemProperties
import android.util.Log
import java.io.FileInputStream
import kotlin.concurrent.thread

/** Dolby state as AudioFlinger reports it. */
object DolbyStatus {
    private const val TAG = "DolbyStatus"

    /** An AudioFlinger playback thread that is out of standby. */
    data class Output(
        val type: String,
        val devices: List<String>,
        val activeTracks: Int,
        val dap: Boolean,
    )

    data class Snapshot(
        val version: String,
        val dmsRunning: Boolean,
        val effect: DolbyController.EffectState,
        val outputs: List<Output>,
        val playingUids: List<Int>,
    ) {
        val playing get() = outputs.filter { it.activeTracks > 0 }
        val processed get() = playing.filter { it.dap }
        val bypassed get() = playing.filter { !it.dap }
    }

    fun read(context: Context): Snapshot {
        val am = context.getSystemService(AudioManager::class.java)
        val uids = am.activePlaybackConfigurations
            .filter { it.isActive }
            .map { it.clientUid }
            .distinct()
        return Snapshot(
            version = SystemProperties.get("ro.vendor.dolby.dax.version"),
            dmsRunning = SystemProperties.get("init.svc.dms-hal") == "running",
            effect = DolbyController.get(context).effectState(),
            outputs = parse(dumpAudioFlinger()),
            playingUids = uids,
        )
    }

    private fun dumpAudioFlinger(): String {
        val binder = ServiceManager.getService("media.audio_flinger") ?: return ""
        val pipe = ParcelFileDescriptor.createPipe()
        return try {
            val writer = thread(name = TAG) {
                try {
                    pipe[1].use { binder.dump(it.fileDescriptor, arrayOf()) }
                } catch (e: Exception) {
                    Log.w(TAG, "audio_flinger dump failed", e)
                }
            }
            val text = FileInputStream(pipe[0].fileDescriptor).bufferedReader().readText()
            writer.join(2000)
            text
        } catch (e: Exception) {
            Log.w(TAG, "audio_flinger dump failed", e)
            ""
        } finally {
            pipe[0].close()
        }
    }

    private val THREAD = Regex("""^Output thread .*type \d+ \((\w+)\)""")
    private val DEVICES = Regex("""Output devices: 0x[0-9a-f]+ \(([^)]*)\)""")
    private val TRACKS = Regex("""(\d+) Tracks of which (\d+) are active""")

    /** Splits the dump into playback threads; standby ones are left out. */
    internal fun parse(dump: String): List<Output> {
        val outputs = mutableListOf<Output>()
        var type: String? = null
        var block = StringBuilder()
        fun flush() {
            val t = type ?: return
            val text = block.toString()
            if (text.contains("Standby: no")) {
                outputs += Output(
                    type = t,
                    devices = DEVICES.find(text)?.groupValues?.get(1)
                        ?.split("|")?.map { it.trim().removePrefix("AUDIO_DEVICE_OUT_") }
                        ?: emptyList(),
                    activeTracks = TRACKS.find(text)?.groupValues?.get(2)?.toInt() ?: 0,
                    dap = text.contains("effects for session 0") && text.contains("- name: DAP"),
                )
            }
        }
        for (line in dump.lineSequence()) {
            val m = THREAD.find(line)
            if (m != null || line.startsWith("Input thread")) {
                flush()
                type = m?.groupValues?.get(1)
                block = StringBuilder()
            } else if (type != null) {
                block.appendLine(line)
            }
        }
        flush()
        return outputs
    }
}
