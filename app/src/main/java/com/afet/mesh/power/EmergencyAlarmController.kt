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
 * Kazazede uzaktan düdüğü susturduğunda yalnızca aynı `(rescuerId, sessionSeq)` oturumunun
 * gecikmeli tekrarlarını engelleyen, yeni `sessionSeq` veya görevli `STOP` sonrası anında
 * çalmaya izin veren saf Kotlin koruyucu.
 */
internal class RemoteWhistleSessionGuard(
    private val silenceDurationMs: Long = EmergencyAlarmController.REMOTE_SILENCE_MS,
) {
    private var silencedRescuerId: String? = null
    private var silencedSessionSeq: Int = 0
    private var silencedUntilMs: Long = 0L

    fun shouldAllowStart(rescuerId: String, sessionSeq: Int, nowMs: Long): Boolean {
        val activeRescuer = silencedRescuerId ?: return true
        if (nowMs >= silencedUntilMs) {
            clear()
            return true
        }
        if (rescuerId != activeRescuer) {
            return true
        }
        if (sessionSeq > 0 && silencedSessionSeq > 0) {
            if (sessionSeq == silencedSessionSeq) {
                return false
            }
            // Görevli yeni bir oturum sıra numarasıyla çağırdı: kilidi kaldır ve hemen çal
            clear()
            return true
        }
        return false
    }

    fun recordSilence(rescuerId: String?, sessionSeq: Int, nowMs: Long) {
        if (rescuerId == null) return
        silencedRescuerId = rescuerId
        silencedSessionSeq = sessionSeq
        silencedUntilMs = nowMs + silenceDurationMs
    }

    fun clearOnRescuerStop() {
        clear()
    }

    private fun clear() {
        silencedRescuerId = null
        silencedSessionSeq = 0
        silencedUntilMs = 0L
    }
}

/**
 * Acil durum triyaj uyarısı (aralıklı bip + titreşim) ve enkaz altı sesli düdük/işaret
 * sesini donanım/ses hatalarına karşı tam korumalı şekilde yöneten denetleyici.
 */
class EmergencyAlarmController(context: Context) {

    private val appContext: Context = context.applicationContext
    private val lock = Any()
    private val sessionGuard = RemoteWhistleSessionGuard(REMOTE_SILENCE_MS)

    private var triageAlarmJob: Job? = null
    private var whistleJob: Job? = null
    private var remoteAutoStopJob: Job? = null
    private var savedAlarmVolume: Int? = null
    private var activeRemoteRescuerId: String? = null
    private var activeRemoteSessionSeq: Int = 0

    private val _whistleMode = MutableStateFlow(WhistleMode.OFF)
    val whistleMode: StateFlow<WhistleMode> = _whistleMode.asStateFlow()

    private val _remoteWhistleRescuerId = MutableStateFlow<String?>(null)

    /** Uzaktan düdüğü başlatan görevlinin ID'si (yalnızca [WhistleMode.REMOTE] iken dolu). */
    val remoteWhistleRescuerId: StateFlow<String?> = _remoteWhistleRescuerId.asStateFlow()

    /**
     * WAKE_UP triyaj ekranı açıldığında aralıklı alarm sesi ve titreşim başlatır.
     * Zaten aktifse ikinci bir alarm döngüsü açmaz.
     */
    fun startTriageAlarm(scope: CoroutineScope) {
        synchronized(lock) {
            if (triageAlarmJob?.isActive == true) return
            // Çift ToneGenerator ve ses çakışmasını önlemek için aktif düdüğü durdur
            stopWhistleBeaconLocked()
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
    }

    fun stopTriageAlarm() {
        synchronized(lock) {
            stopTriageAlarmLocked()
        }
    }

    private fun stopTriageAlarmLocked() {
        triageAlarmJob?.cancel()
        triageAlarmJob = null
        cancelVibrationSafely()
    }

    /**
     * Kazazede "Enkaz Altındayım" ekranında kurtarma ekiplerine sesli yer belli etmek için
     * isteğe bağlı SOS düdük/bip döngüsünü başlatır.
     */
    fun startWhistleBeacon(scope: CoroutineScope) {
        synchronized(lock) {
            stopTriageAlarmLocked()
            startWhistleInternalLocked(scope, WhistleMode.MANUAL)
        }
    }

    /**
     * Görevlinin BLE üzerinden gönderdiği uzaktan düdük isteğini uygular.
     * Düdük [durationMs] sonra kendiliğinden susar; görevli isteği tekrarladıkça süre uzar.
     * Kazazede düdüğü zaten elle açtıysa ona dokunulmaz.
     */
    fun startRemoteWhistle(
        scope: CoroutineScope,
        rescuerId: String,
        sessionSeq: Int = 0,
        durationMs: Long = REMOTE_WHISTLE_DURATION_MS,
    ) {
        synchronized(lock) {
            val nowMs = SystemClock.elapsedRealtime()
            if (!sessionGuard.shouldAllowStart(rescuerId, sessionSeq, nowMs)) return
            if (_whistleMode.value != WhistleMode.MANUAL) {
                stopTriageAlarmLocked()
                activeRemoteRescuerId = rescuerId
                activeRemoteSessionSeq = sessionSeq
                if (_whistleMode.value != WhistleMode.REMOTE || whistleJob?.isActive != true) {
                    startWhistleInternalLocked(scope, WhistleMode.REMOTE)
                }
                _remoteWhistleRescuerId.value = rescuerId
            }
            remoteAutoStopJob?.cancel()
            remoteAutoStopJob = scope.launch {
                delay(durationMs)
                stopRemoteWhistle(clearSilenceLock = false)
            }
        }
    }

    /**
     * Kazazede uzaktan çalan düdüğü kendisi susturduğunda çağrılır.
     * Yalnızca aynı `(rescuerId, sessionSeq)` oturumu [REMOTE_SILENCE_MS] boyunca engellenir.
     * Geri bildirim göndermek için `(rescuerId, sessionSeq)` çiftini döner.
     */
    fun silenceRemoteWhistle(): Pair<String, Int>? = synchronized(lock) {
        val rescuerId = activeRemoteRescuerId ?: _remoteWhistleRescuerId.value
        val sessionSeq = activeRemoteSessionSeq
        sessionGuard.recordSilence(rescuerId, sessionSeq, SystemClock.elapsedRealtime())
        stopRemoteWhistleLocked(clearSilenceLock = false)
        rescuerId?.let { it to sessionSeq }
    }

    /** Görevli durdurma komutu gönderdiğinde yalnızca uzaktan başlatılmış düdüğü susturur. */
    fun stopRemoteWhistle(clearSilenceLock: Boolean = true) {
        synchronized(lock) {
            stopRemoteWhistleLocked(clearSilenceLock)
        }
    }

    private fun stopRemoteWhistleLocked(clearSilenceLock: Boolean) {
        if (clearSilenceLock) {
            sessionGuard.clearOnRescuerStop()
        }
        remoteAutoStopJob?.cancel()
        remoteAutoStopJob = null
        if (_whistleMode.value == WhistleMode.REMOTE) {
            stopWhistleBeaconLocked()
        }
    }

    private fun startWhistleInternalLocked(scope: CoroutineScope, mode: WhistleMode) {
        stopWhistleJobOnlyLocked()
        _whistleMode.value = mode
        if (mode != WhistleMode.REMOTE) {
            _remoteWhistleRescuerId.value = null
            activeRemoteRescuerId = null
            activeRemoteSessionSeq = 0
        }
        boostAlarmVolumeSafelyLocked()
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
        synchronized(lock) {
            stopWhistleBeaconLocked()
        }
    }

    private fun stopWhistleBeaconLocked() {
        remoteAutoStopJob?.cancel()
        remoteAutoStopJob = null
        stopWhistleJobOnlyLocked()
        _whistleMode.value = WhistleMode.OFF
        _remoteWhistleRescuerId.value = null
        activeRemoteRescuerId = null
        activeRemoteSessionSeq = 0
        restoreAlarmVolumeSafelyLocked()
    }

    private fun stopWhistleJobOnlyLocked() {
        whistleJob?.cancel()
        whistleJob = null
        cancelVibrationSafely()
    }

    /** Enkaz altında duyulabilmek için alarm ses kanalını en yükseğe çeker (önceki değeri saklar). */
    private fun boostAlarmVolumeSafelyLocked() {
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

    private fun restoreAlarmVolumeSafelyLocked() {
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
        synchronized(lock) {
            stopTriageAlarmLocked()
            stopWhistleBeaconLocked()
        }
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
