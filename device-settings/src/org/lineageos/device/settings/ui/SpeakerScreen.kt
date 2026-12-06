/*
 * SPDX-FileCopyrightText: 2026 The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.lineageos.device.settings.ui

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularWavyProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.LargeFloatingActionButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.lineageos.device.settings.R
import org.lineageos.device.settings.ui.theme.ExpressiveShapes

private const val CYCLE_SECONDS = 30

private class SpeakerPlayback(private val context: Context) {
    private val manager = context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val attributes = AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA)
        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
        .build()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { change -> if (change < 0) stop() }
        .build()
    private var player: MediaPlayer? = null
    private var focusHeld = false

    var active by mutableStateOf(false)
        private set
    var remaining by mutableIntStateOf(CYCLE_SECONDS)
        private set

    private val tick = object : Runnable {
        override fun run() {
            if (--remaining <= 0) stop() else handler.postDelayed(this, 1000)
        }
    }

    fun start() {
        val audio = manager ?: return fail()
        val speaker = audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER } ?: return fail()
        if (audio.requestAudioFocus(focus) != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
            fail()
            return
        }
        focusHeld = true
        try {
            val current = MediaPlayer.create(
                context,
                R.raw.clear_speaker_sound,
                attributes,
                AudioManager.AUDIO_SESSION_ID_GENERATE,
            ) ?: return fail()
            player = current
            if (!current.setPreferredDevice(speaker)) return fail()
            current.setVolume(0f, 0f)
            current.isLooping = true
            current.setOnErrorListener { _, _, _ -> fail(); true }
            current.addOnRoutingChangedListener({ checkRoute(current, timedOut = false) }, handler)
            current.start()
            active = true
            checkRoute(current, timedOut = false)
            handler.postDelayed({ checkRoute(current, timedOut = true) }, 1000)
        } catch (e: RuntimeException) {
            Log.w("DodgeHub", "Cannot play speaker cleaning tone", e)
            fail()
        }
    }

    private fun checkRoute(current: MediaPlayer, timedOut: Boolean) {
        if (player !== current) return
        val route = current.routedDevice
        if (route?.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) {
            current.setVolume(1f, 1f)
            if (!handler.hasCallbacks(tick)) handler.postDelayed(tick, 1000)
        } else {
            current.setVolume(0f, 0f)
            if (route != null || timedOut) fail()
        }
    }

    private fun fail() {
        stop()
        Toast.makeText(context, R.string.speaker_unavailable, Toast.LENGTH_SHORT).show()
    }

    fun stop() {
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        if (focusHeld) manager?.abandonAudioFocusRequest(focus)
        focusHeld = false
        active = false
        remaining = CYCLE_SECONDS
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun SpeakerScreen(onBack: () -> Unit) {
    val context = LocalContext.current
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val playback = remember { SpeakerPlayback(context) }
    DisposableEffect(lifecycle, playback) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE) playback.stop()
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            playback.stop()
        }
    }
    val progress by animateFloatAsState(
        if (playback.active) 1f - playback.remaining.toFloat() / CYCLE_SECONDS else 0f,
        label = "speaker_cycle_progress",
    )
    val playbackAction = stringResource(
        if (playback.active) R.string.speaker_stop else R.string.speaker_start,
    )
    PartsScaffold(R.string.clear_speaker_title, onBack) { padding ->
        ScrollControls(padding) {
            Text(
                stringResource(R.string.speaker_cycle_summary),
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp),
            )
            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(0.8f)
                        .aspectRatio(1f),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularWavyProgressIndicator(
                        progress = { progress },
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        amplitude = { if (playback.active) 1f else 0.1f },
                    )
                    LargeFloatingActionButton(
                        onClick = { if (playback.active) playback.stop() else playback.start() },
                        shape = ExpressiveShapes.ShapeExtraLarge,
                        modifier = Modifier
                            .size(96.dp)
                            .semantics { contentDescription = playbackAction },
                    ) {
                        AnimatedPlayPauseIcon(
                            isPlaying = playback.active,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.size(32.dp),
                        )
                    }
                }
                if (playback.active) {
                    Text(
                        stringResource(R.string.speaker_remaining, playback.remaining),
                        style = MaterialTheme.typography.titleMedium,
                    )
                }
            }
        }
    }
}
