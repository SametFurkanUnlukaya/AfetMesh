package com.afet.mesh.power

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.SystemClock
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Düdük sesinin kimin isteğiyle çaldığını belirtir.
 */
enum class WhistleMode {
    /** Düdük kapalı. */
    OFF,

    /** Kazazede butona basarak kendisi başlattı. */
    MANUAL,

    /** Yaklaşan arama kurtarma görevlisi BLE üzerinden uzaktan başlattı. */
    REMOTE,
}

/**
 * Acil durum triyaj uyarısı (aralıklı bip + titreşim) ve enkaz altı sesli düdük/işaret
 * sesini donanım/ses hatalarına karşı tam korumalı şekilde yöneten denetleyici.
 */
class EmergencyAlarmController(context: Context) {

    private val appContext: Context = context.applicationContext
    private var triageAlarmJob: Job? = null
    private var whistleJob: Job? = null
    private var remoteAutoStopJob: Job? = null
    private var savedAlarmVolume: Int? = null

    @Volatile
    private var remoteSilencedUntilMs: Long = 0L

    private val _whistleMode = MutableStateFlow(WhistleMode.OFF)
    val whistleMode: StateFlow<WhistleMode> = _whistleMode.asStateFlow()

    private val _remoteWhistleRescuerId = MutableStateFlow<String?>(null)

    /** Uzaktan düdüğü başlatan görevlinin ID'si (yalnızca [WhistleMode.REMOTE] iken dolu). */
    val remoteWhistleRescuerId: StateFlow<String?> = _remoteWhistleRescuerId.asStateFlow()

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
        startWhistleInternal(scope, WhistleMode.MANUAL)
    }

    /**
     * Görevlinin BLE üzerinden gönderdiği uzaktan düdük isteğini uygular.
     * Düdük [durationMs] sonra kendiliğinden susar; görevli isteği tekrarladıkça süre uzar.
     * Kazazede düdüğü zaten elle açtıysa ona dokunulmaz.
     */
    fun startRemoteWhistle(scope: CoroutineScope, rescuerId: String, durationMs: Long = REMOTE_WHISTLE_DURATION_MS) {
        // Kazazede az önce "Sustur" dediyse, görevlinin tekrarlayan isteği hemen yeniden çaldırmasın
        if (SystemClock.elapsedRealtime() < remoteSilencedUntilMs) return
        if (_whistleMode.value != WhistleMode.MANUAL) {
            if (_whistleMode.value != WhistleMode.REMOTE || whistleJob?.isActive != true) {
                startWhistleInternal(scope, WhistleMode.REMOTE)
            }
            _remoteWhistleRescuerId.value = rescuerId
        }
        remoteAutoStopJob?.cancel()
        remoteAutoStopJob = scope.launch {
            delay(durationMs)
            stopRemoteWhistle()
        }
    }

    /**
     * Kazazede uzaktan çalan düdüğü kendisi susturduğunda çağrılır; görevli isteği
     * [REMOTE_SILENCE_MS] boyunca yeniden çaldıramaz.
     */
    fun silenceRemoteWhistle() {
        remoteSilencedUntilMs = SystemClock.elapsedRealtime() + REMOTE_SILENCE_MS
        stopRemoteWhistle()
    }

    /** Görevli durdurma komutu gönderdiğinde yalnızca uzaktan başlatılmış düdüğü susturur. */
    fun stopRemoteWhistle() {
        remoteAutoStopJob?.cancel()
        remoteAutoStopJob = null
        if (_whistleMode.value == WhistleMode.REMOTE) {
            stopWhistleBeacon()
        }
    }

    private fun startWhistleInternal(scope: CoroutineScope, mode: WhistleMode) {
        stopWhistleJobOnly()
        _whistleMode.value = mode
        if (mode != WhistleMode.REMOTE) {
            _remoteWhistleRescuerId.value = null
        }
        boostAlarmVolumeSafely()
        whistleJob = scope.launch(Dispatchers.Default) {
            val toneGenerator = createToneGeneratorSafely()
            try {
                while (isActive) {
                    // Uluslararası düdük işareti: 3 kısa ötüş + ara
                    repeat(3) {
                        if (!isActive) return@repeat
                        playToneSafely(toneGenerator, ToneGenerator.TONE_CDMA_HIGH_L, 300)
                        vibratePulseSafely(150L)
                        delay(400L)
                    }
                    delay(800L)
                }
            } finally {
                releaseToneGeneratorSafely(toneGenerator)
                cancelVibrationSafely()
            }
        }
    }

    fun stopWhistleBeacon() {
        remoteAutoStopJob?.cancel()
        remoteAutoStopJob = null
        stopWhistleJobOnly()
        _whistleMode.value = WhistleMode.OFF
        _remoteWhistleRescuerId.value = null
        restoreAlarmVolumeSafely()
    }

    private fun stopWhistleJobOnly() {
        whistleJob?.cancel()
        whistleJob = null
        cancelVibrationSafely()
    }

    /** Enkaz altında duyulabilmek için alarm ses kanalını en yükseğe çeker (önceki değeri saklar). */
    private fun boostAlarmVolumeSafely() {
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            if (savedAlarmVolume == null) {
                savedAlarmVolume = audioManager.getStreamVolume(AudioManager.STREAM_ALARM)
            }
            val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, max, 0)
        } catch (_: Exception) {
            // Rahatsız Etmeyin modu vb. nedeniyle izin verilmezse mevcut seviyede çal
        }
    }

    private fun restoreAlarmVolumeSafely() {
        val previous = savedAlarmVolume ?: return
        savedAlarmVolume = null
        try {
            val audioManager = appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return
            audioManager.setStreamVolume(AudioManager.STREAM_ALARM, previous, 0)
        } catch (_: Exception) {
            // Yoksay
        }
    }

    fun stopAll() {
        stopTriageAlarm()
        stopWhistleBeacon()
    }

    companion object {
        /** Tek bir uzaktan düdük isteğinin çalma süresi; görevli tekrar yayınladıkça uzar. */
        const val REMOTE_WHISTLE_DURATION_MS: Long = 20_000L

        /** Kazazede uzaktan düdüğü susturduktan sonra yeni isteklerin yoksayılacağı süre. */
        const val REMOTE_SILENCE_MS: Long = 30_000L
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
