package com.afet.mesh.power

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Acil durum triyaj uyarısı (aralıklı bip + titreşim) ve enkaz altı sesli düdük/işaret
 * sesini donanım/ses hatalarına karşı tam korumalı şekilde yöneten denetleyici.
 */
class EmergencyAlarmController(context: Context) {

    private val appContext: Context = context.applicationContext
    private var triageAlarmJob: Job? = null
    private var whistleJob: Job? = null

    /**
     * WAKE_UP triyaj ekranı açıldığında aralıklı alarm sesi ve titreşim başlatır.
     */
    fun startTriageAlarm(scope: CoroutineScope) {
        stopTriageAlarm()
        triageAlarmJob = scope.launch(Dispatchers.Default) {
            val toneGenerator = createToneGeneratorSafely()
            try {
                while (isActive) {
                    playToneSafely(toneGenerator, ToneGenerator.TONE_PROP_BEEP2, 350)
                    vibratePulseSafely(450L)
                    delay(1_250L)
                }
            } finally {
                releaseToneGeneratorSafely(toneGenerator)
                cancelVibrationSafely()
            }
        }
    }

    fun stopTriageAlarm() {
        triageAlarmJob?.cancel()
        triageAlarmJob = null
        cancelVibrationSafely()
    }

    /**
     * Kazazede "Enkaz Altındayım" ekranında kurtarma ekiplerine sesli yer belli etmek için
     * isteğe bağlı SOS düdük/bip döngüsünü başlatır.
     */
    fun startWhistleBeacon(scope: CoroutineScope) {
        stopWhistleBeacon()
        whistleJob = scope.launch(Dispatchers.Default) {
            val toneGenerator = createToneGeneratorSafely()
            try {
                while (isActive) {
                    // SOS ritmine benzer belirgin yüksek frekanslı bip
                    repeat(3) {
                        if (!isActive) return@repeat
                        playToneSafely(toneGenerator, ToneGenerator.TONE_DTMF_D, 250)
                        vibratePulseSafely(150L)
                        delay(350L)
                    }
                    delay(900L)
                }
            } finally {
                releaseToneGeneratorSafely(toneGenerator)
                cancelVibrationSafely()
            }
        }
    }

    fun stopWhistleBeacon() {
        whistleJob?.cancel()
        whistleJob = null
        cancelVibrationSafely()
    }

    fun stopAll() {
        stopTriageAlarm()
        stopWhistleBeacon()
    }

    private fun createToneGeneratorSafely(): ToneGenerator? = try {
        ToneGenerator(AudioManager.STREAM_ALARM, 100)
    } catch (_: Exception) {
        null
    }

    private fun playToneSafely(generator: ToneGenerator?, toneType: Int, durationMs: Int) {
        try {
            generator?.startTone(toneType, durationMs)
        } catch (_: Exception) {
            // Ses donanımı veya emülatör ses servisi yoksa çökmeden devam et
        }
    }

    private fun releaseToneGeneratorSafely(generator: ToneGenerator?) {
        try {
            generator?.stopTone()
            generator?.release()
        } catch (_: Exception) {
            // Yoksay
        }
    }

    @SuppressLint("MissingPermission")
    private fun vibratePulseSafely(durationMs: Long) {
        try {
            val effect = VibrationEffect.createOneShot(durationMs, VibrationEffect.DEFAULT_AMPLITUDE)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator?.vibrate(effect)
            } else {
                @Suppress("DEPRECATION")
                val vibrator = appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                vibrator?.vibrate(effect)
            }
        } catch (_: SecurityException) {
            // İzin yoksa sessizce yoksay
        } catch (_: Exception) {
            // Donanım yoksa sessizce yoksay
        }
    }

    @SuppressLint("MissingPermission")
    private fun cancelVibrationSafely() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                manager?.defaultVibrator?.cancel()
            } else {
                @Suppress("DEPRECATION")
                val vibrator = appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                vibrator?.cancel()
            }
        } catch (_: Exception) {
            // Yoksay
        }
    }
}
