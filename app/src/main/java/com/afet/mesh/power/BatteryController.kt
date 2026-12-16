package com.afet.mesh.power

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import androidx.core.content.ContextCompat
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Gerçek pil yüzdesi ile jüri/sunum testleri için simüle edilmiş pil bilgisini birleştiren durum modeli.
 */
data class BatteryState(
    val realLevel: Int,
    val simulatedLevel: Int? = null,
    val isCharging: Boolean = false,
) {
    /** Aktif pil yüzdesi (simülasyon varsa simüle değer, yoksa gerçek cihaz pil yüzdesi). */
    val effectiveLevel: Int = (simulatedLevel ?: realLevel).coerceIn(0, 100)

    val effectiveLevelByte: Byte = effectiveLevel.toByte()

    val isSimulated: Boolean = simulatedLevel != null

    /** Pil %25'in altındaysa Bencil Mod (Selfish Mode) aktiftir. */
    val isLowBatteryMode: Boolean = effectiveLevel < BatteryController.LOW_BATTERY_THRESHOLD
}

/**
 * `Intent.ACTION_BATTERY_CHANGED` yayını ile gerçek pil yüzdesini izleyen ve
 * test/jüri sunumları için `setSimulatedBattery` override desteği sunan güç yöneticisi.
 */
class BatteryController(context: Context) {

    private val appContext: Context = context.applicationContext
    private val isMonitoring = AtomicBoolean(false)

    private val _batteryState = MutableStateFlow(readInitialBatteryState())
    val batteryState: StateFlow<BatteryState> = _batteryState.asStateFlow()

    private val _batteryLevel = MutableStateFlow(_batteryState.value.effectiveLevel)
    val batteryLevel: StateFlow<Int> = _batteryLevel.asStateFlow()

    private val _isLowBatteryMode = MutableStateFlow(_batteryState.value.isLowBatteryMode)
    val isLowBatteryMode: StateFlow<Boolean> = _isLowBatteryMode.asStateFlow()

    private val batteryReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == Intent.ACTION_BATTERY_CHANGED) {
                updateFromIntent(intent)
            }
        }
    }

    /**
     * `ACTION_BATTERY_CHANGED` dinleyicisini kaydeder. Birden fazla kez çağrılması güvenlidir.
     */
    fun startMonitoring() {
        if (!isMonitoring.compareAndSet(false, true)) return
        val filter = IntentFilter(Intent.ACTION_BATTERY_CHANGED)
        val stickyIntent = ContextCompat.registerReceiver(
            appContext,
            batteryReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        if (stickyIntent != null) {
            updateFromIntent(stickyIntent)
        }
    }

    /**
     * Kayıtlı pil dinleyicisini güvenli şekilde kaldırır.
     */
    fun stopMonitoring() {
        if (!isMonitoring.compareAndSet(true, false)) return
        try {
            appContext.unregisterReceiver(batteryReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver zaten kayıtlı değilse sessizce yoksay
        }
    }

    /**
     * Jüri/sunum testleri için gerçek pil yüzdesini geçici olarak ezer.
     * `null` verildiğinde gerçek pil seviyesine geri döner.
     */
    fun setSimulatedBattery(level: Int?) {
        val normalized = level?.coerceIn(0, 100)
        val current = _batteryState.value
        val updated = current.copy(simulatedLevel = normalized)
        publishState(updated)
    }

    /** Güncel efektif pil yüzdesini 0..100 aralığında [Byte] olarak döner. */
    fun getBatteryPercentage(): Byte = _batteryState.value.effectiveLevelByte

    /** Pil %25'in altındaysa (`isLowBatteryMode == true`) true döner. */
    fun isLowPowerMode(): Boolean = _batteryState.value.isLowBatteryMode

    /**
     * Pil seviyesine göre önerilen BLE tarama/yenileme aralığını milisaniye cinsinden döner.
     * Bencil Modda tarama kapatıldığı için uzun aralık döner.
     */
    fun getRecommendedScanIntervalMs(): Long {
        val state = _batteryState.value
        return when {
            state.isLowBatteryMode -> SELFISH_MODE_ADVERTISE_REFRESH_MS
            state.effectiveLevel < 50 -> BALANCED_SCAN_WINDOW_MS
            else -> NORMAL_SCAN_WINDOW_MS
        }
    }

    private fun readInitialBatteryState(): BatteryState {
        val manager = appContext.getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
        val initialPct = manager?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            ?.takeIf { it in 0..100 }
            ?: DEFAULT_FALLBACK_BATTERY
        val isCharging = manager?.isCharging == true
        return BatteryState(realLevel = initialPct, isCharging = isCharging)
    }

    private fun updateFromIntent(intent: Intent) {
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, -1)
        if (level < 0 || scale <= 0) return

        val percent = ((level * 100f) / scale).toInt().coerceIn(0, 100)
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val isCharging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL

        val current = _batteryState.value
        publishState(current.copy(realLevel = percent, isCharging = isCharging))
    }

    private fun publishState(state: BatteryState) {
        _batteryState.value = state
        _batteryLevel.value = state.effectiveLevel
        _isLowBatteryMode.value = state.isLowBatteryMode
    }

    companion object {
        const val LOW_BATTERY_THRESHOLD: Int = 25
        private const val DEFAULT_FALLBACK_BATTERY: Int = 100
        private const val NORMAL_SCAN_WINDOW_MS: Long = 2_500L
        private const val BALANCED_SCAN_WINDOW_MS: Long = 5_000L
        private const val SELFISH_MODE_ADVERTISE_REFRESH_MS: Long = 15_000L
    }
}
