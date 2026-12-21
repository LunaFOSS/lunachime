package com.lunachime.app.runtime

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import com.lunachime.app.data.AppRepository
import java.util.Locale

internal class AlarmOutput(private val context: Context, private val session: AlarmSession) {
    private val settings = session.settings
    private val handler = Handler(Looper.getMainLooper())
    private val vibrationHandler = Handler(Looper.getMainLooper())
    private val audio = context.getSystemService(AudioManager::class.java)
    private val vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java)?.defaultVibrator
    } else {
        context.getSystemService(Vibrator::class.java)
    }
    private val attributes = alarmAudioAttributes()
    private val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
        .setAudioAttributes(attributes)
        .setOnAudioFocusChangeListener { }
        .build()
    private var player: MediaPlayer? = null
    private var speech: TextToSpeech? = null
    private var originalVolume: Int? = null
    private var appliedVolume: Int? = null
    private var closed = false
    private var fallbackUsed = false
    private var audioRunning = false
    private var audioGeneration = 0
    private val startedElapsed = SystemClock.elapsedRealtime() - (System.currentTimeMillis() - session.startedAt).coerceAtLeast(0)

    fun start() {
        AlarmSoundPreview.stopForAlarm()
        updateRingerMode()
        if (settings.bool("vibrationEnabled")) vibrationHandler.postDelayed({ vibrate() }, settings.int("vibrationDelaySeconds") * 1000L)
    }

    fun updateRingerMode() {
        if (closed) return
        val muted = settings.bool("muteUnlessNormal") && audio.ringerMode != AudioManager.RINGER_MODE_NORMAL
        if (muted) {
            if (audioRunning) stopAudio()
            return
        }
        if (audioRunning) return
        audioRunning = true
        audioGeneration++
        fallbackUsed = false
        audio.requestAudioFocus(focus)
        val customVolume = settings.volumeForSnooze(session.snoozeCount).takeUnless { settings.bool("useSystemVolume") }
        applyVolume(customVolume)
        val source = settings.string("soundUri")
        if (customVolume != 0 && source != "silent") play(source)
        if (settings.bool("ttsEnabled") && session.message.isNotBlank()) startSpeech()
    }

    private fun applyVolume(customVolume: Int?) {
        val baseVolume = session.systemVolumeBase ?: audio.getStreamVolume(AudioManager.STREAM_ALARM).also { base ->
            AppRepository.get(context).transaction { state, runtime ->
                state to runtime.copy(sessions = runtime.sessions.map {
                    if (it.id == session.id) it.copy(systemVolumeBase = base) else it
                })
            }
        }
        val increase = settings.int("snoozeVolumeIncrease")
        if (customVolume == null && (session.snoozeCount == 0 || increase == 0)) return
        val before = session.systemVolumeBase ?: audio.getStreamVolume(AudioManager.STREAM_ALARM)
        val volume = if (customVolume != null) audio.alarmVolumeStep(customVolume) else {
            val maximum = audio.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            (baseVolume + maximum * increase * session.snoozeCount / 100f).toInt().coerceAtMost(maximum)
        }
        try {
            audio.setStreamVolume(AudioManager.STREAM_ALARM, volume, 0)
            originalVolume = before
            appliedVolume = volume
        } catch (_: SecurityException) {
            // Some devices restrict volume changes during Do Not Disturb.
        }
    }

    private fun play(source: String) {
        if (closed) return
        val media = MediaPlayer()
        player = media
        try {
            media.setAudioAttributes(attributes)
            media.setDataSource(context, alarmSoundUri(source))
            media.isLooping = settings.bool("loop")
            media.setOnPreparedListener {
                if (closed || player !== it) return@setOnPreparedListener
                val gain = gain()
                it.setVolume(gain, gain)
                it.start()
                fade()
            }
            media.setOnErrorListener { failing, _, _ ->
                if (player === failing) fallback()
                true
            }
            media.prepareAsync()
        } catch (_: Exception) {
            fallback()
        }
    }

    private fun fallback() {
        player?.release()
        player = null
        if (closed || fallbackUsed) return
        fallbackUsed = true
        play(bundledAlarmSoundUri(context).toString())
    }

    private fun gain(): Float {
        val fade = settings.int("fadeInSeconds") * 1000L
        return if (fade == 0L) 1f else ((SystemClock.elapsedRealtime() - startedElapsed).toFloat() / fade).coerceIn(0f, 1f)
    }

    private fun fade() {
        if (closed) return
        val gain = gain()
        runCatching { player?.setVolume(gain, gain) }
        if (gain < 1f) handler.postDelayed({ fade() }, 200)
    }

    private fun vibrate() {
        val vibrator = this.vibrator ?: return
        if (closed || !vibrator.hasVibrator()) return
        val timings = when (settings.string("vibrationPattern")) {
            "SHORT" -> longArrayOf(0, 150, 400)
            "LONG" -> longArrayOf(0, 1200, 700)
            "HEARTBEAT" -> longArrayOf(0, 150, 120, 250, 900)
            else -> longArrayOf(0, 500, 500)
        }
        val strength = if (vibrator.hasAmplitudeControl()) {
            (settings.int("vibrationIntensity") * 255 / 100).coerceIn(1, 255)
        } else VibrationEffect.DEFAULT_AMPLITUDE
        val amplitudes = IntArray(timings.size) { if (it % 2 == 0) 0 else strength }
        val effect = VibrationEffect.createWaveform(timings, amplitudes, 0)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            vibrator.vibrate(effect, VibrationAttributes.createForUsage(VibrationAttributes.USAGE_ALARM))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(effect, attributes)
        }
    }

    private fun startSpeech() {
        val generation = audioGeneration
        speech = TextToSpeech(context) { result ->
            if (result != TextToSpeech.SUCCESS || closed || !audioRunning || generation != audioGeneration) return@TextToSpeech
            speech?.apply {
                language = Locale.getDefault()
                setAudioAttributes(attributes)
                setSpeechRate(settings.float("ttsRate"))
                setPitch(settings.float("ttsPitch"))
            }
            handler.postDelayed({ speak() }, settings.int("ttsDelaySeconds") * 1000L)
        }
    }

    private fun speak() {
        if (closed) return
        val params = Bundle().apply { putInt(TextToSpeech.Engine.KEY_PARAM_STREAM, AudioManager.STREAM_ALARM) }
        speech?.speak(session.message, TextToSpeech.QUEUE_FLUSH, params, session.id)
        val repeat = settings.int("ttsRepeatSeconds")
        if (repeat > 0) handler.postDelayed({ speak() }, repeat * 1000L)
    }

    fun close() {
        if (closed) return
        closed = true
        vibrationHandler.removeCallbacksAndMessages(null)
        vibrator?.cancel()
        stopAudio()
    }

    private fun stopAudio() {
        audioRunning = false
        audioGeneration++
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
        speech?.stop()
        speech?.shutdown()
        speech = null
        audio.abandonAudioFocusRequest(focus)
        // Leave any volume adjustment made while ringing in place.
        originalVolume?.let { volume ->
            if (audio.getStreamVolume(AudioManager.STREAM_ALARM) == appliedVolume) {
                runCatching { audio.setStreamVolume(AudioManager.STREAM_ALARM, volume, 0) }
            }
        }
        originalVolume = null
        appliedVolume = null
    }
}
