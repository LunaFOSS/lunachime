package com.lunachime.app.runtime

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import androidx.annotation.MainThread
import androidx.core.net.toUri
import com.lunachime.app.R
import com.lunachime.app.data.AppRepository
import java.lang.ref.WeakReference
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@MainThread
internal class AlarmSoundPreview(
    context: Context,
    private val onPlayingChanged: (Boolean) -> Unit,
    private val onError: (String) -> Unit,
) {
    private val context = context.applicationContext
    private val audio = this.context.getSystemService(AudioManager::class.java)
    private val handler = Handler(Looper.getMainLooper())
    private val stopPlayback = Runnable {
        if (prepared) stop() else fail("Sound took too long to load")
    }
    private val attributes = alarmAudioAttributes()
    private var focus: AudioFocusRequest? = null
    private var player: MediaPlayer? = null
    private var loadJob: Job? = null
    private var prepared = false
    private var generation = 0
    private var dragFinished = false
    private var source = "default"
    private var requestedVolume: Int? = null
    private var muteUnlessNormal = false
    private var baseVolume: Int? = null
    private var setVolume: Int? = null

    fun play(source: String, volumePercent: Int?, muteUnlessNormal: Boolean) {
        if (hasActiveAlarm()) {
            stop()
            onError("An alarm is already ringing")
            return
        }
        if (source == "silent" || isMuted(muteUnlessNormal)) {
            stop()
            onError(if (source == "silent") "Alarm sound is silent" else "Muted by ringer setting")
            return
        }
        if (owner === this && this.source == source && (requestedVolume == null) == (volumePercent == null)) {
            requestedVolume = volumePercent
            this.muteUnlessNormal = muteUnlessNormal
            dragFinished = false
            if (prepared && !applyVolume()) return
        } else {
            owner?.stop()
            activePreview = WeakReference(this)
            generation++
            this.source = source
            requestedVolume = volumePercent
            this.muteUnlessNormal = muteUnlessNormal
            dragFinished = false
            onPlayingChanged(true)
            open(alarmSoundUri(source), fallback = false)
        }
        if (owner === this) scheduleStop(PREVIEW_DURATION)
    }

    fun finishDrag() {
        if (owner !== this) return
        dragFinished = true
        if (prepared) scheduleStop(DRAG_TAIL_DURATION)
    }

    fun stop() {
        if (owner !== this) return
        activePreview = null
        handler.removeCallbacks(stopPlayback)
        loadJob?.cancel()
        loadJob = null
        releasePlayer()
        focus?.let { runCatching { audio.abandonAudioFocusRequest(it) } }
        focus = null
        restoreVolume()
        onPlayingChanged(false)
    }

    private fun open(uri: Uri, fallback: Boolean) {
        val media = try {
            MediaPlayer()
        } catch (_: RuntimeException) {
            fail("Sound preview unavailable")
            return
        }
        player = media
        try {
            media.setAudioAttributes(attributes)
            media.setOnPreparedListener { ready ->
                if (player === ready && owner === this) start(ready, fallback)
            }
            media.setOnErrorListener { failed, _, _ ->
                if (player === failed && owner === this) retry(fallback)
                true
            }
            if (uri.scheme == "content" && uri.authority != "settings") {
                loadJob = CoroutineScope(Dispatchers.Main.immediate).launch {
                    try {
                        withContext(Dispatchers.IO) {
                            val file = context.contentResolver.openAssetFileDescriptor(uri, "r")
                                ?: throw IllegalStateException("No file descriptor")
                            file.use {
                                withContext(Dispatchers.Main.immediate) {
                                    if (player === media && owner === this@AlarmSoundPreview) {
                                        media.setDataSource(it)
                                        media.prepareAsync()
                                    }
                                }
                            }
                        }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Exception) {
                        if (player === media && owner === this@AlarmSoundPreview) retry(fallback)
                    }
                }
            } else {
                media.setDataSource(context, uri)
                media.prepareAsync()
            }
        } catch (_: Exception) {
            retry(fallback)
        }
    }

    private fun retry(fallback: Boolean) {
        releasePlayer()
        if (fallback) fail("Sound preview unavailable") else open(bundledAlarmSoundUri(context), fallback = true)
    }

    private fun start(media: MediaPlayer, fallback: Boolean) {
        if (hasActiveAlarm()) {
            stop()
            return
        }
        if (isMuted(muteUnlessNormal)) {
            fail("Muted by ringer setting")
            return
        }
        if (focus == null) {
            val playbackGeneration = generation
            val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(attributes)
                .setOnAudioFocusChangeListener({ change ->
                    if (change < 0 && generation == playbackGeneration) stop()
                }, handler)
                .build()
            if (runCatching { audio.requestAudioFocus(request) }.getOrNull() != AudioManager.AUDIOFOCUS_REQUEST_GRANTED) {
                fail("Sound preview unavailable")
                return
            }
            focus = request
        }
        prepared = true
        if (!applyVolume()) return
        try {
            media.isLooping = true
            media.start()
        } catch (_: IllegalStateException) {
            retry(fallback)
            return
        }
        if (fallback) onError("Playing fallback chime")
        scheduleStop(if (dragFinished) DRAG_TAIL_DURATION else PREVIEW_DURATION)
    }

    private fun applyVolume(): Boolean {
        val media = player ?: return false
        return try {
            val step = requestedVolume?.let { percent -> if (percent == 0) 0 else audio.alarmVolumeStep(percent) }
            if (step == null || step == 0) {
                val gain = if (step == 0) 0f else 1f
                media.setVolume(gain, gain)
                restoreVolume()
            } else {
                val current = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                if (current != setVolume) {
                    baseVolume = current
                    setVolume = null
                }
                if (current != step) {
                    audio.setStreamVolume(AudioManager.STREAM_ALARM, step, 0)
                    val applied = audio.getStreamVolume(AudioManager.STREAM_ALARM)
                    if (applied != current) setVolume = applied
                    if (applied != step) {
                        fail("Android blocked the alarm volume change")
                        return false
                    }
                }
                media.setVolume(1f, 1f)
            }
            true
        } catch (_: SecurityException) {
            fail("Android blocked the alarm volume change")
            false
        } catch (_: RuntimeException) {
            fail("Sound preview unavailable")
            false
        }
    }

    private fun restoreVolume() {
        val original = baseVolume
        val applied = setVolume
        baseVolume = null
        setVolume = null
        if (original == null || applied == null) return
        runCatching {
            if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == applied) {
                audio.setStreamVolume(AudioManager.STREAM_ALARM, original, 0)
            }
        }
    }

    private fun releasePlayer() {
        prepared = false
        player?.let { runCatching { it.release() } }
        player = null
    }

    private fun scheduleStop(delayMillis: Long) {
        handler.removeCallbacks(stopPlayback)
        handler.postDelayed(stopPlayback, delayMillis)
    }

    private fun fail(message: String) {
        stop()
        onError(message)
    }

    private fun hasActiveAlarm() = AppRepository.get(context).runtime.value.active != null

    private fun isMuted(muteUnlessNormal: Boolean) =
        muteUnlessNormal && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL

    companion object {
        private const val PREVIEW_DURATION = 4_000L
        private const val DRAG_TAIL_DURATION = 700L
        // The editor owns playback. A ringing alarm only needs to stop a live preview.
        private var activePreview: WeakReference<AlarmSoundPreview>? = null
        private val owner get() = activePreview?.get()

        fun stopForAlarm() {
            owner?.stop()
        }
    }
}

internal fun alarmAudioAttributes(): AudioAttributes = AudioAttributes.Builder()
    .setUsage(AudioAttributes.USAGE_ALARM)
    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
    .build()

internal fun alarmSoundUri(source: String): Uri =
    if (source == "default") RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM) else source.toUri()

internal fun bundledAlarmSoundUri(context: Context): Uri =
    "android.resource://${context.packageName}/${R.raw.lunachime_alarm}".toUri()

internal fun AudioManager.alarmVolumeStep(percent: Int): Int {
    val stream = AudioManager.STREAM_ALARM
    val maximum = getStreamMaxVolume(stream)
    val minimum = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) getStreamMinVolume(stream) else 0
    return (maximum * percent.coerceIn(0, 100) / 100).coerceIn(minimum, maximum)
}
