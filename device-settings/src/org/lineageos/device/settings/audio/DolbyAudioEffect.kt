/*
 * Copyright (C) 2023-24 Paranoid Android
 *           (C) 2024-2025 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.media.audiofx.AudioEffect
import android.util.Log
import java.util.UUID

/** Dolby DAP engine (libswdap.so) on the global output mix. */
class DolbyAudioEffect(priority: Int, audioSession: Int) : AudioEffect(
    EFFECT_TYPE_NULL, EFFECT_TYPE_DAP, priority, audioSession
) {

    enum class DsParam(val id: Int, val length: Int = 1) {
        HEADPHONE_VIRTUALIZER(101),
        SPEAKER_VIRTUALIZER(102),
        VOLUME_LEVELER_ENABLE(103),
        IEQ_PRESET(104),
        DIALOGUE_ENHANCER_ENABLE(105),
        DIALOGUE_ENHANCER_AMOUNT(108),
        GEQ_BAND_GAINS(110, 20),
        BASS_ENHANCER_ENABLE(111),
        STEREO_WIDENING_AMOUNT(113),
        // Found by probing the DMS on dodge (DAP log): 107 iea, 109 ded, 115 rvsa, 116 dvla.
        IEQ_AMOUNT(107),
        DIALOGUE_ENHANCER_DUCKING(109),
        REVERB_SUPPRESSION_AMOUNT(115),
        VOLUME_LEVELER_AMOUNT(116),
    }

    var dsOn: Boolean
        get() = getIntParam(EFFECT_PARAM_ENABLE) == 1
        set(value) {
            if (value && (!hasControl() || !enabled)) {
                checkStatus(setEnabled(true))
            }
            setBypass(!value)
            setIntParam(EFFECT_PARAM_ENABLE, if (value) 1 else 0)
        }

    var profile: Int
        get() = getIntParam(EFFECT_PARAM_PROFILE)
        set(value) {
            setIntParam(EFFECT_PARAM_PROFILE, value)
        }

    private fun setIntParam(param: Int, value: Int) {
        val buf = ByteArray(12)
        int32ToByteArray(param, buf, 0)
        int32ToByteArray(1, buf, 4)
        int32ToByteArray(value, buf, 8)
        checkStatus(setParameter(EFFECT_PARAM_CPDP_VALUES, buf))
    }

    private fun getIntParam(param: Int): Int {
        val buf = ByteArray(12)
        int32ToByteArray(param, buf, 0)
        checkStatus(getParameter(EFFECT_PARAM_CPDP_VALUES + param, buf))
        return byteArrayToInt32(buf)
    }

    fun resetProfileSpecificSettings(profile: Int = this.profile) {
        setIntParam(EFFECT_PARAM_RESET_PROFILE_SETTINGS, profile)
    }

    fun setDapParameter(param: DsParam, values: IntArray, profile: Int = this.profile) {
        val length = values.size
        val buf = ByteArray((length + 4) * 4)
        int32ToByteArray(EFFECT_PARAM_SET_PROFILE_PARAMETER, buf, 0)
        int32ToByteArray(length + 1, buf, 4)
        int32ToByteArray(profile, buf, 8)
        int32ToByteArray(param.id, buf, 12)
        int32ArrayToByteArray(values, buf, 16)
        checkStatus(setParameter(EFFECT_PARAM_CPDP_VALUES, buf))
    }

    fun setDapParameter(param: DsParam, enable: Boolean, profile: Int = this.profile) =
        setDapParameter(param, intArrayOf(if (enable) 1 else 0), profile)

    fun setDapParameter(param: DsParam, value: Int, profile: Int = this.profile) =
        setDapParameter(param, intArrayOf(value), profile)

    fun getDapParameter(param: DsParam, profile: Int = this.profile): IntArray {
        val buf = ByteArray((param.length + 2) * 4)
        val p = (param.id shl 16) + (profile shl 8) + EFFECT_PARAM_GET_PROFILE_PARAMETER
        checkStatus(getParameter(p, buf))
        return byteArrayToInt32Array(buf, param.length)
    }

    /** Plays [port] with the tuning whose `<device_id>` is [device] in dax-default.xml. */
    fun setSelectedTuningDevice(port: Int, device: String) {
        val name = device.toByteArray(Charsets.UTF_8)
        val buf = ByteArray(4 + name.size)
        int32ToByteArray(port, buf, 0)
        name.copyInto(buf, 4)
        checkStatus(setParameter(EFFECT_PARAM_SELECTED_TUNING, buf))
    }

    /** The `<device_id>` of the tuning [port] plays, or null. */
    fun getSelectedTuningDevice(port: Int): String? {
        val buf = ByteArray(256)
        val len = getParameter((port shl 16) or EFFECT_PARAM_SELECTED_TUNING, buf)
        if (len <= 0) return null
        return String(buf, 0, len.coerceAtMost(buf.size), Charsets.UTF_8).trimEnd('\u0000')
    }

    fun setBypass(bypass: Boolean) {
        try {
            checkStatus(setParameter(EFFECT_PARAM_SET_BYPASS, if (bypass) 1 else 0))
        } catch (e: Exception) {
            Log.d(TAG, "setBypass failed or unsupported on this HAL: ${e.message}")
        }
    }

    companion object {
        private const val TAG = "DolbyAudioEffect"
        private val EFFECT_TYPE_DAP = UUID.fromString("9d4921da-8225-4f29-aefa-39537a04bcaa")

        private const val EFFECT_PARAM_ENABLE = 0
        private const val EFFECT_PARAM_CPDP_VALUES = 5
        private const val EFFECT_PARAM_SET_BYPASS = 18
        private const val EFFECT_PARAM_SELECTED_TUNING = 4

        /** DMS endpoint ports that take headphone tunings. */
        const val PORT_HEADPHONE = 3
        const val PORT_BLUETOOTH = 4
        const val PORT_USB = 5
        private const val EFFECT_PARAM_PROFILE = 0xA000000
        private const val EFFECT_PARAM_SET_PROFILE_PARAMETER = 0x1000000
        private const val EFFECT_PARAM_GET_PROFILE_PARAMETER = 0x1000005
        private const val EFFECT_PARAM_RESET_PROFILE_SETTINGS = 0xC000000

        private fun int32ToByteArray(value: Int, dst: ByteArray, index: Int) {
            var idx = index
            dst[idx++] = (value and 0xff).toByte()
            dst[idx++] = ((value ushr 8) and 0xff).toByte()
            dst[idx++] = ((value ushr 16) and 0xff).toByte()
            dst[idx] = ((value ushr 24) and 0xff).toByte()
        }

        private fun byteArrayToInt32(ba: ByteArray): Int {
            return ((ba[3].toInt() and 0xff) shl 24) or
                    ((ba[2].toInt() and 0xff) shl 16) or
                    ((ba[1].toInt() and 0xff) shl 8) or
                    (ba[0].toInt() and 0xff)
        }

        private fun int32ArrayToByteArray(src: IntArray, dst: ByteArray, index: Int) {
            var idx = index
            for (x in src) {
                dst[idx++] = (x and 0xff).toByte()
                dst[idx++] = ((x ushr 8) and 0xff).toByte()
                dst[idx++] = ((x ushr 16) and 0xff).toByte()
                dst[idx++] = ((x ushr 24) and 0xff).toByte()
            }
        }

        private fun byteArrayToInt32Array(ba: ByteArray, dstLength: Int): IntArray {
            val dst = IntArray(dstLength.coerceAtMost(ba.size shr 2))
            for (i in dst.indices) {
                dst[i] = ((ba[i * 4 + 3].toInt() and 0xff) shl 24) or
                        ((ba[i * 4 + 2].toInt() and 0xff) shl 16) or
                        ((ba[i * 4 + 1].toInt() and 0xff) shl 8) or
                        (ba[i * 4].toInt() and 0xff)
            }
            return dst
        }
    }
}
