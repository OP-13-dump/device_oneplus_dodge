/*
 * Copyright (C) 2024-2025 Lunaris AOSP
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.audio

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import org.lineageos.device.settings.R
import org.lineageos.device.settings.audio.DolbyAudioEffect.DsParam

/** Global Dolby DAP effect and the per-profile settings, from LunarisDolby. */
class DolbyController private constructor(context: Context) {

    private val appContext = context.applicationContext
    private val prefs = appContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    private var effect: DolbyAudioEffect? = null

    val available: Boolean
        get() = effect() != null

    /** The engine as AudioFlinger sees our handle; never creates the effect. */
    data class EffectState(val exists: Boolean, val hasControl: Boolean, val on: Boolean)

    @Synchronized
    fun effectState(): EffectState {
        val e = effect ?: return EffectState(false, false, false)
        return try {
            val control = e.hasControl()
            EffectState(true, control, control && e.dsOn)
        } catch (ex: RuntimeException) {
            EffectState(true, false, false)
        }
    }

    private fun profilePrefs(profile: Int): SharedPreferences =
        appContext.getSharedPreferences("$PREFS_PROFILE$profile", Context.MODE_PRIVATE)

    internal fun mainPrefs(): SharedPreferences = prefs

    internal fun profilePrefsFor(profile: Int): SharedPreferences = profilePrefs(profile)

    /** The user's own profile, whatever an app profile plays meanwhile. */
    fun getSelectedProfile(): Int = prefs.getInt(KEY_PROFILE, 0)

    @Synchronized
    private fun effect(): DolbyAudioEffect? {
        effect?.let { current ->
            val ok = try {
                current.hasControl()
            } catch (e: RuntimeException) {
                false
            }
            if (ok) return current
            current.release()
            effect = null
        }
        effect = try {
            DolbyAudioEffect(EFFECT_PRIORITY, 0).also {
                // Another client can take the session 0 DAP; take it back on the engine thread.
                it.setControlStatusListener { _, granted ->
                    if (!granted) AudioEffects.requestReapply()
                }
                restore(it)
            }
        } catch (e: RuntimeException) {
            Log.e(TAG, "Dolby effect unavailable", e)
            null
        }
        return effect
    }

    private inline fun <T> withEffect(default: T, block: (DolbyAudioEffect) -> T): T =
        synchronized(this) {
            val e = effect() ?: return default
            try {
                block(e)
            } catch (ex: RuntimeException) {
                Log.e(TAG, "Dolby call failed", ex)
                default
            }
        }

    @Volatile private var profileOverride: Int? = null

    /** Dolby is bypassed during calls without changing the stored on/off state. */
    @Volatile var communicationBypass = false
        private set

    fun setCommunicationBypass(active: Boolean) {
        if (active == communicationBypass) return
        communicationBypass = active
        Log.d(TAG, "Communication bypass active: $active")
        withEffect(Unit) { it.dsOn = isEnabled() && !active }
    }

    /** Plays [profile] instead of the user's own one until cleared (per-app profiles). */
    fun setProfileOverride(profile: Int?) {
        if (profile == profileOverride) return
        profileOverride = profile
        withEffect(Unit) {
            val active = getProfile()
            it.profile = active
            applyProfile(it, active)
        }
    }

    private fun restore(e: DolbyAudioEffect) {
        val profile = getProfile()
        try {
            e.profile = profile
            applyProfile(e, profile)
            applyOptimizer(e)
            e.dsOn = prefs.getBoolean(KEY_ENABLED, false) && !communicationBypass
        } catch (ex: RuntimeException) {
            Log.e(TAG, "Failed to restore Dolby state", ex)
        }
    }

    /** Pushes the settings the user changed in [profile]; the others keep the tuning's values. */
    private fun applyProfile(e: DolbyAudioEffect, profile: Int) {
        val p = profilePrefs(profile)
        fun int(key: String, param: DsParam) {
            if (p.contains(key)) e.setDapParameter(param, p.getInt(key, 0), profile)
        }
        fun bool(key: String, param: DsParam) {
            if (p.contains(key)) e.setDapParameter(param, p.getBoolean(key, false), profile)
        }
        int(KEY_IEQ, DsParam.IEQ_PRESET)
        bool(KEY_HP_VIRT, DsParam.HEADPHONE_VIRTUALIZER)
        bool(KEY_SPK_VIRT, DsParam.SPEAKER_VIRTUALIZER)
        int(KEY_WIDENING, DsParam.STEREO_WIDENING_AMOUNT)
        bool(KEY_DIALOGUE, DsParam.DIALOGUE_ENHANCER_ENABLE)
        int(KEY_DIALOGUE_AMOUNT, DsParam.DIALOGUE_ENHANCER_AMOUNT)
        bool(KEY_BASS, DsParam.BASS_ENHANCER_ENABLE)
        bool(KEY_LEVELER, DsParam.VOLUME_LEVELER_ENABLE)
        int(KEY_IEQ_AMOUNT, DsParam.IEQ_AMOUNT)
        int(KEY_DIALOGUE_DUCKING, DsParam.DIALOGUE_ENHANCER_DUCKING)
        int(KEY_REVERB, DsParam.REVERB_SUPPRESSION_AMOUNT)
        int(KEY_LEVELER_AMOUNT, DsParam.VOLUME_LEVELER_AMOUNT)
        if (GEQ_KEYS.any { p.contains(it) }) {
            e.setDapParameter(DsParam.GEQ_BAND_GAINS, engineGeq(profile), profile)
        }
    }

    private fun baseGeq(p: SharedPreferences): IntArray =
        p.getString(KEY_GEQ, null)?.split(",")?.mapNotNull { it.toIntOrNull() }
            ?.takeIf { it.size == GEQ_BANDS }?.toIntArray() ?: IntArray(GEQ_BANDS)

    /** The user's curve with the enhancers on top, as the engine gets it. */
    private fun engineGeq(profile: Int): IntArray {
        val p = profilePrefs(profile)
        val gains = baseGeq(p)
        val bass = p.getInt(KEY_BASS_LEVEL, 0)
        if (bass > 0) {
            val weights = BASS_CURVES.getOrElse(p.getInt(KEY_BASS_CURVE, 0)) { BASS_CURVES[0] }
            for (i in weights.indices) {
                gains[i] = (gains[i] + (bass * BASS_GAIN_MULTIPLIER * weights[i]).toInt())
                    .coerceIn(-GEQ_LIMIT, GEQ_LIMIT)
            }
        }
        boost(gains, MID_BANDS, p.getInt(KEY_MID_LEVEL, 0), MID_GAIN_MULTIPLIER)
        boost(gains, TREBLE_BANDS, p.getInt(KEY_TREBLE_LEVEL, 0), TREBLE_GAIN_MULTIPLIER)
        return gains
    }

    private fun boost(gains: IntArray, bands: IntRange, level: Int, multiplier: Float) {
        if (level <= 0) return
        val gain = (level * multiplier).toInt()
        for (i in bands) gains[i] = (gains[i] + gain).coerceIn(-GEQ_LIMIT, GEQ_LIMIT)
    }

    private fun pushGeq(profile: Int) {
        withEffect(Unit) { it.setDapParameter(DsParam.GEQ_BAND_GAINS, engineGeq(profile), profile) }
    }

    fun isEnabled(): Boolean = prefs.getBoolean(KEY_ENABLED, false)

    fun setEnabled(on: Boolean) {
        prefs.edit().putBoolean(KEY_ENABLED, on).apply()
        withEffect(Unit) { it.dsOn = on && !communicationBypass }
    }

    /** The profile playing: an app's profile while one applies, else the user's own. */
    fun getProfile(): Int = profileOverride ?: prefs.getInt(KEY_PROFILE, 0)

    fun setProfile(profile: Int) {
        prefs.edit().putInt(KEY_PROFILE, profile).apply()
        profileOverride = null
        withEffect(Unit) {
            it.profile = profile
            applyProfile(it, profile)
        }
    }

    private fun setParam(key: String, param: DsParam, value: Int) {
        val profile = getProfile()
        profilePrefs(profile).edit().putInt(key, value).apply()
        withEffect(Unit) { it.setDapParameter(param, value, profile) }
    }

    private fun setParam(key: String, param: DsParam, value: Boolean) {
        val profile = getProfile()
        profilePrefs(profile).edit().putBoolean(key, value).apply()
        withEffect(Unit) { it.setDapParameter(param, value, profile) }
    }

    /** The stored value, else the tuning's default for the profile and the current output. */
    private fun readInt(key: String, default: Int, tuning: (Int, DolbyTuning.Endpoint) -> Int?): Int {
        val profile = getProfile()
        val p = profilePrefs(profile)
        if (p.contains(key)) return p.getInt(key, default)
        return tuning(profile, DolbyTuning.currentEndpoint(appContext)) ?: default
    }

    private fun readBool(key: String, tuning: (Int, DolbyTuning.Endpoint) -> Boolean?): Boolean {
        val profile = getProfile()
        val p = profilePrefs(profile)
        if (p.contains(key)) return p.getBoolean(key, false)
        return tuning(profile, DolbyTuning.currentEndpoint(appContext)) ?: false
    }

    private fun tuningBool(tag: String) = { profile: Int, endpoint: DolbyTuning.Endpoint ->
        DolbyTuning.bool(profile, endpoint, tag)
    }

    fun getIeq() = readInt(KEY_IEQ, 0) { profile, endpoint -> DolbyTuning.ieq(profile, endpoint) }
    fun setIeq(v: Int) = setParam(KEY_IEQ, DsParam.IEQ_PRESET, v)
    fun getHeadphoneVirtualizer() = readBool(KEY_HP_VIRT) { profile, _ ->
        DolbyTuning.bool(profile, DolbyTuning.Endpoint.HEADPHONE, "virtualizer-enable")
    }
    fun setHeadphoneVirtualizer(v: Boolean) = setParam(KEY_HP_VIRT, DsParam.HEADPHONE_VIRTUALIZER, v)
    fun getSpeakerVirtualizer() = readBool(KEY_SPK_VIRT) { profile, _ ->
        DolbyTuning.bool(profile, DolbyTuning.Endpoint.SPEAKER, "virtualizer-enable")
    }
    fun setSpeakerVirtualizer(v: Boolean) = setParam(KEY_SPK_VIRT, DsParam.SPEAKER_VIRTUALIZER, v)
    fun getStereoWidening() = readInt(KEY_WIDENING, 32) { _, _ -> null }
    fun setStereoWidening(v: Int) = setParam(KEY_WIDENING, DsParam.STEREO_WIDENING_AMOUNT, v)
    fun getDialogue() = readBool(KEY_DIALOGUE, tuningBool("dialog-enhancer-enable"))
    fun setDialogue(v: Boolean) = setParam(KEY_DIALOGUE, DsParam.DIALOGUE_ENHANCER_ENABLE, v)
    fun getDialogueAmount() = readInt(KEY_DIALOGUE_AMOUNT, 6) { profile, endpoint ->
        DolbyTuning.int(profile, endpoint, "dialog-enhancer-amount")
    }
    fun setDialogueAmount(v: Int) = setParam(KEY_DIALOGUE_AMOUNT, DsParam.DIALOGUE_ENHANCER_AMOUNT, v)
    fun getIeqAmount() = readInt(KEY_IEQ_AMOUNT, 8) { profile, endpoint ->
        DolbyTuning.int(profile, endpoint, "ieq-amount")
    }
    fun setIeqAmount(v: Int) = setParam(KEY_IEQ_AMOUNT, DsParam.IEQ_AMOUNT, v)
    fun getDialogueDucking() = readInt(KEY_DIALOGUE_DUCKING, 0) { profile, endpoint ->
        DolbyTuning.int(profile, endpoint, "dialog-enhancer-ducking")
    }
    fun setDialogueDucking(v: Int) =
        setParam(KEY_DIALOGUE_DUCKING, DsParam.DIALOGUE_ENHANCER_DUCKING, v)
    fun getReverbSuppression() = readInt(KEY_REVERB, 0) { profile, _ ->
        DolbyTuning.profileInt(profile, "reverb-suppression-amount")
    }
    fun setReverbSuppression(v: Int) = setParam(KEY_REVERB, DsParam.REVERB_SUPPRESSION_AMOUNT, v)
    fun getLevelerAmount() = readInt(KEY_LEVELER_AMOUNT, 2) { profile, endpoint ->
        DolbyTuning.int(profile, endpoint, "volume-leveler-amount")
    }
    fun setLevelerAmount(v: Int) = setParam(KEY_LEVELER_AMOUNT, DsParam.VOLUME_LEVELER_AMOUNT, v)
    /** Audio optimizer for the current headphones, per port. */
    fun getAudioOptimizer(): Boolean {
        val (port, _) = DolbyTuning.currentHeadphonePort(appContext) ?: return true
        return prefs.getBoolean("$KEY_OPTIMIZER$port", true)
    }

    fun setAudioOptimizer(on: Boolean) {
        val (port, _) = DolbyTuning.currentHeadphonePort(appContext) ?: return
        prefs.edit().putBoolean("$KEY_OPTIMIZER$port", on).apply()
        withEffect(Unit) { applyOptimizer(it) }
    }

    /** The earbud tuning chosen for the Bluetooth headphones media plays to, or null (default). */
    fun getEarbudTuning(): String? {
        val address = DolbyTuning.currentBluetoothAddress(appContext) ?: return null
        return prefs.getString("$KEY_EARBUD$address", null)
            ?.takeIf { id -> DolbyTuning.earbudTunings.any { it.first == id } }
    }

    /** Plays these Bluetooth headphones with the earbud tuning [id], or the default for null. */
    fun setEarbudTuning(id: String?) {
        val address = DolbyTuning.currentBluetoothAddress(appContext) ?: return
        prefs.edit().apply {
            if (id == null) remove("$KEY_EARBUD$address") else putString("$KEY_EARBUD$address", id)
        }.apply()
        withEffect(Unit) { applyOptimizer(it) }
    }

    /** Selects the tuning for the current headphones; [restore] runs it on each output change. */
    private fun applyOptimizer(e: DolbyAudioEffect) {
        val (port, name) = DolbyTuning.currentHeadphonePort(appContext) ?: return
        val on = prefs.getBoolean("$KEY_OPTIMIZER$port", true)
        val device = getEarbudTuning().takeIf { port == DolbyAudioEffect.PORT_BLUETOOTH }
            ?: if (on) "default_$name" else "default_${name}_off"
        try {
            if (e.getSelectedTuningDevice(port) != device) e.setSelectedTuningDevice(port, device)
        } catch (ex: RuntimeException) {
            Log.w(TAG, "Cannot select tuning $device on port $port", ex)
        }
    }

    fun getBass() = readBool(KEY_BASS, tuningBool("bass-enhancer-enable"))
    fun setBass(v: Boolean) = setParam(KEY_BASS, DsParam.BASS_ENHANCER_ENABLE, v)
    /** Bass boost on the low bands, 0-100; above 0 it also turns the bass enhancer on. */
    fun getBassLevel() = profilePrefs(getProfile()).getInt(KEY_BASS_LEVEL, 0)

    fun setBassLevel(level: Int) {
        val profile = getProfile()
        profilePrefs(profile).edit().putInt(KEY_BASS_LEVEL, level.coerceIn(0, 100)).apply()
        setBass(level > 0)
        pushGeq(profile)
    }

    /** Which of [BASS_CURVES] shapes the bass boost. */
    fun getBassCurve() = profilePrefs(getProfile()).getInt(KEY_BASS_CURVE, 0)

    fun setBassCurve(curve: Int) {
        val profile = getProfile()
        profilePrefs(profile).edit().putInt(KEY_BASS_CURVE, curve.coerceIn(0, BASS_CURVES.size - 1)).apply()
        pushGeq(profile)
    }

    /** Mid boost for vocals and instruments, 0-100. */
    fun getMidLevel() = profilePrefs(getProfile()).getInt(KEY_MID_LEVEL, 0)

    fun setMidLevel(level: Int) {
        val profile = getProfile()
        profilePrefs(profile).edit().putInt(KEY_MID_LEVEL, level.coerceIn(0, 100)).apply()
        pushGeq(profile)
    }

    /** Treble boost on the top bands, 0-100. */
    fun getTrebleLevel() = profilePrefs(getProfile()).getInt(KEY_TREBLE_LEVEL, 0)

    fun setTrebleLevel(level: Int) {
        val profile = getProfile()
        profilePrefs(profile).edit().putInt(KEY_TREBLE_LEVEL, level.coerceIn(0, 100)).apply()
        pushGeq(profile)
    }

    fun getVolumeLeveler() = readBool(KEY_LEVELER, tuningBool("volume-leveler-enable"))
    fun setVolumeLeveler(v: Boolean) = setParam(KEY_LEVELER, DsParam.VOLUME_LEVELER_ENABLE, v)

    /** Full 20-band engine curve, in tenths of a dB; flat until the user shapes it. */
    fun getGeq(): IntArray {
        profilePrefs(getProfile()).getString(KEY_GEQ, null)
            ?.split(",")?.mapNotNull { it.toIntOrNull() }
            ?.takeIf { it.size == GEQ_BANDS }
            ?.let { return it.toIntArray() }
        return IntArray(GEQ_BANDS)
    }

    fun setGeq(gains: IntArray) {
        if (gains.size != GEQ_BANDS) return
        val profile = getProfile()
        profilePrefs(profile).edit().putString(KEY_GEQ, gains.joinToString(",")).apply()
        pushGeq(profile)
    }

    /** How many equalizer bands the user edits; the engine always gets 20. */
    enum class BandMode(val bands: Int, val frequencies: List<Int>, val indices: List<Int>) {
        TEN(10, BAND_FREQUENCIES_10, listOf(0, 2, 4, 6, 8, 10, 12, 14, 16, 18)),
        FIFTEEN(15, BAND_FREQUENCIES_15, listOf(0, 1, 2, 3, 4, 5, 6, 8, 11, 12, 14, 15, 17, 18, 19)),
        TWENTY(20, BAND_FREQUENCIES_20, (0 until GEQ_BANDS).toList()),
    }

    fun getBandMode(): BandMode =
        BandMode.entries.getOrElse(prefs.getInt(KEY_BAND_MODE, 0)) { BandMode.TEN }

    fun setBandMode(mode: BandMode) {
        prefs.edit().putInt(KEY_BAND_MODE, mode.ordinal).apply()
    }

    /** The stored curve as the bands of [mode]. */
    fun getBands(mode: BandMode = getBandMode()): IntArray {
        val g = getGeq()
        return IntArray(mode.bands) { g.getOrElse(mode.indices[it]) { 0 } }
    }

    /** Sets the curve from the bands of [mode], interpolating the engine bands in between. */
    fun setBands(bands: IntArray, mode: BandMode = getBandMode()) {
        setGeq(toEngineBands(bands, mode))
    }

    fun toEngineBands(bands: IntArray, mode: BandMode): IntArray {
        val result = IntArray(GEQ_BANDS)
        mode.indices.forEachIndexed { i, target -> if (i < bands.size) result[target] = bands[i] }
        when (mode) {
            BandMode.TEN -> {
                for (i in 0 until GEQ_BANDS - 2 step 2) result[i + 1] = (result[i] + result[i + 2]) / 2
                result[GEQ_BANDS - 1] = result[GEQ_BANDS - 2]
            }
            BandMode.FIFTEEN -> {
                (0 until GEQ_BANDS).filter { it !in mode.indices }.forEach { idx ->
                    val prev = mode.indices.filter { it < idx }.maxOrNull() ?: 0
                    val next = mode.indices.filter { it > idx }.minOrNull() ?: (GEQ_BANDS - 1)
                    result[idx] = if (prev < idx && next > idx) {
                        val ratio = (idx - prev).toFloat() / (next - prev)
                        (result[prev] + ratio * (result[next] - result[prev])).toInt()
                    } else {
                        result[prev]
                    }
                }
            }
            BandMode.TWENTY -> Unit
        }
        return result
    }

    fun getGeq10(): IntArray = getBands(BandMode.TEN)

    fun setGeq10(bands: IntArray) = setBands(bands, BandMode.TEN)

    /** Index into R.array.dolby_preset_values whose curve matches the current one, or -1. */
    fun matchingPreset(): Int {
        val current = getGeq10().toList()
        appContext.resources.getStringArray(R.array.dolby_preset_values).forEachIndexed { i, s ->
            val g = s.split(",").mapNotNull { it.trim().toIntOrNull() }
            if (g.size == GEQ_BANDS && g.filterIndexed { j, _ -> j % 2 == 0 } == current) return i
        }
        return -1
    }

    fun applyPreset(index: Int) {
        val values = appContext.resources.getStringArray(R.array.dolby_preset_values)
        val g = values.getOrNull(index)?.split(",")?.mapNotNull { it.trim().toIntOrNull() } ?: return
        if (g.size == GEQ_BANDS) setGeq(g.toIntArray())
    }

    fun resetProfile() {
        val profile = getProfile()
        withEffect(Unit) { it.resetProfileSpecificSettings(profile) }
        appContext.deleteSharedPreferences("$PREFS_PROFILE$profile")
    }

    /** Turns Dolby off without creating the effect, so other modes never load the engine. */
    @Synchronized
    fun disable() {
        prefs.edit().putBoolean(KEY_ENABLED, false).apply()
        val e = effect ?: return
        try {
            e.dsOn = false
        } catch (ex: RuntimeException) {
            Log.e(TAG, "Dolby call failed", ex)
        }
    }

    /** Pushes the stored profile, settings and on/off state to the engine again. */
    fun reapply() {
        withEffect(Unit) { restore(it) }
    }

    companion object {
        private const val TAG = "DolbyController"
        private const val EFFECT_PRIORITY = 100
        const val GEQ_BANDS = 20
        /** The engine's 20 graphic equalizer bands (geq presets in dax-default.xml). */
        val BAND_FREQUENCIES_20 = listOf(
            47, 141, 234, 328, 469, 656, 844, 1031, 1313, 1688,
            2250, 3000, 3750, 4688, 5813, 7125, 9000, 11250, 13875, 19688,
        )
        val BAND_FREQUENCIES_10 = listOf(0, 2, 4, 6, 8, 10, 12, 14, 16, 18).map { BAND_FREQUENCIES_20[it] }
        val BAND_FREQUENCIES_15 =
            listOf(0, 1, 2, 3, 4, 5, 6, 8, 11, 12, 14, 15, 17, 18, 19).map { BAND_FREQUENCIES_20[it] }
        val BAND_FREQUENCIES = BAND_FREQUENCIES_10
        private const val KEY_BAND_MODE = "band_mode"

        private const val PREFS = "dolby"
        private const val PREFS_PROFILE = "dolby_profile_"
        private const val KEY_ENABLED = "enabled"
        private const val KEY_PROFILE = "profile"
        private const val KEY_IEQ = "ieq"
        private const val KEY_HP_VIRT = "hp_virtualizer"
        private const val KEY_SPK_VIRT = "spk_virtualizer"
        private const val KEY_WIDENING = "stereo_widening"
        private const val KEY_DIALOGUE = "dialogue"
        private const val KEY_DIALOGUE_AMOUNT = "dialogue_amount"
        private const val KEY_BASS = "bass"
        private const val KEY_LEVELER = "volume_leveler"
        private const val KEY_LEVELER_AMOUNT = "volume_leveler_amount"
        private const val KEY_OPTIMIZER = "audio_optimizer_port_"
        private const val KEY_EARBUD = "earbud_tuning_"
        private const val KEY_IEQ_AMOUNT = "ieq_amount"
        private const val KEY_DIALOGUE_DUCKING = "dialogue_ducking"
        private const val KEY_REVERB = "reverb_suppression"
        private const val KEY_GEQ = "geq"
        private const val KEY_BASS_LEVEL = "bass_level"
        private const val KEY_BASS_CURVE = "bass_curve"
        private const val KEY_TREBLE_LEVEL = "treble_level"
        private const val KEY_MID_LEVEL = "mid_level"
        private val GEQ_KEYS = listOf(KEY_GEQ, KEY_BASS_LEVEL, KEY_MID_LEVEL, KEY_TREBLE_LEVEL)
        private val MID_BANDS = 5..13
        private const val MID_GAIN_MULTIPLIER = 1.3f
        private val TREBLE_BANDS = 14..19
        private const val TREBLE_GAIN_MULTIPLIER = 1.5f

        const val GEQ_LIMIT = 150
        private const val BASS_GAIN_MULTIPLIER = 1.4f

        /** Per-band weights of the bass boost: balanced, sub boost and punch. */
        val BASS_CURVES = listOf(
            floatArrayOf(
                1.00f, 1.00f, 0.95f, 0.90f, 0.80f, 0.70f, 0.55f, 0.40f, 0.25f, 0.15f,
                0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f,
            ),
            floatArrayOf(
                1.20f, 1.15f, 1.05f, 0.90f, 0.70f, 0.55f, 0.40f, 0.25f, 0.10f, 0.05f,
                0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f,
            ),
            floatArrayOf(
                0.90f, 0.95f, 1.00f, 1.00f, 0.90f, 0.75f, 0.60f, 0.45f, 0.30f, 0.20f,
                0.10f, 0.05f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f, 0.00f,
            ),
        )

        @Volatile private var instance: DolbyController? = null

        fun get(context: Context): DolbyController =
            instance ?: synchronized(this) {
                instance ?: DolbyController(context).also { instance = it }
            }
    }
}
