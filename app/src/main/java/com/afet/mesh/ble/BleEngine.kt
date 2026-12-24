package com.afet.mesh.ble

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.bluetooth.le.AdvertiseCallback
import android.bluetooth.le.AdvertiseData
import android.bluetooth.le.AdvertiseSettings
import android.bluetooth.le.BluetoothLeAdvertiser
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import android.os.SystemClock
import androidx.core.content.ContextCompat
import com.afet.mesh.model.MeshPacket
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * BLE yayın isteğinin donanım karşılaştırması için sadeleştirilmiş modeli.
 */
internal data class AdvertiseRequest(
    val payload: ByteArray,
    val deviceId: String,
    val isWakeUp: Boolean,
    val isSelfishMode: Boolean,
) {
    fun hasSameConfig(other: AdvertiseRequest?): Boolean {
        if (other == null) return false
        return isWakeUp == other.isWakeUp &&
            isSelfishMode == other.isSelfishMode &&
            payload.contentEquals(other.payload)
    }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AdvertiseRequest) return false
        return deviceId == other.deviceId &&
            isWakeUp == other.isWakeUp &&
            isSelfishMode == other.isSelfishMode &&
            payload.contentEquals(other.payload)
    }

    override fun hashCode(): Int {
        var result = payload.contentHashCode()
        result = 31 * result + deviceId.hashCode()
        result = 31 * result + isWakeUp.hashCode()
        result = 31 * result + isSelfishMode.hashCode()
        return result
    }
}

/**
 * [BleAdvertiseController] sınıfının Android BLE donanımından bağımsız birim test edilebilmesi
 * için soyutlanmış sürücü arayüzü.
 */
internal interface BleAdvertiseDriver {
    /**
     * Yeni reklam yayınını başlatır. Donanım hazır değilse veya senkron hata olursa `null` döner.
     */
    fun start(
        request: AdvertiseRequest,
        splitScanResponse: Boolean,
        onStarted: (handle: Any) -> Unit,
        onFailure: (handle: Any, errorCode: Int) -> Unit,
    ): Any?

    /** Verilen [handle] ile ilişkili donanım reklam slotunu serbest bırakır. */
    fun stop(handle: Any)

    fun onAdvertisingActive(request: AdvertiseRequest)
    fun onAdvertisingStopped()
    fun onHardwareUnsupported(reason: String)
    fun onAdvertiseError(errorCode: Int, willRetry: Boolean)
}

/**
 * BLE Advertising slotlarını `Mutex` ile tek sıraya alan, aynı payload için gereksiz
 * stop/start döngüsünü engelleyen, slot serbest bırakma beklemesi (`180 ms`) ve
 * `ADVERTISE_FAILED_TOO_MANY_ADVERTISERS (kod=2)` için üstel backoff uygulayan denetleyici.
 */
internal class BleAdvertiseController(
    private val scope: CoroutineScope,
    private val driver: BleAdvertiseDriver,
    private val clockElapsedMs: () -> Long,
    private val slotReleaseDelayMs: Long = DEFAULT_SLOT_RELEASE_DELAY_MS,
    private val initialBackoffMs: Long = DEFAULT_INITIAL_BACKOFF_MS,
    private val maxBackoffMs: Long = DEFAULT_MAX_BACKOFF_MS,
    private val maxRetries: Int = DEFAULT_MAX_RETRIES,
) {
    private val stateLock = Any()
    private val advertiseMutex = Mutex()

    private var pendingRequest: AdvertiseRequest? = null
    private var activeRequest: AdvertiseRequest? = null
    private var activeHandle: Any? = null
    private var isConfirmedActive: Boolean = false
    private var useSplitScanResponse: Boolean = false
    private var consecutiveFailures: Int = 0
    private var lastStopElapsedMs: Long = 0L

    private var workerJob: Job? = null
    private var retryJob: Job? = null

    fun currentDeviceId(): String? = synchronized(stateLock) {
        activeRequest?.deviceId ?: pendingRequest?.deviceId
    }

    fun isAdvertisingActive(): Boolean = synchronized(stateLock) {
        isConfirmedActive
    }

    fun hasPendingRequest(): Boolean = synchronized(stateLock) {
        pendingRequest != null
    }

    fun enqueue(request: AdvertiseRequest, forceRestart: Boolean = false) {
        var shouldLaunchWorker = false
        synchronized(stateLock) {
            val previousPending = pendingRequest
            pendingRequest = request

            // Sağlıklı aktif veya başlatılmakta olan aynı payload/mod varsa hiç stop/start yapma
            if (!forceRestart && activeHandle != null && request.hasSameConfig(activeRequest)) {
                return
            }

            // Backoff sürerken aynı istek tekrar geldiyse sayacı bozma ve donanımı spamleme
            if (!forceRestart && retryJob?.isActive == true && request.hasSameConfig(previousPending)) {
                return
            }

            if (forceRestart || !request.hasSameConfig(previousPending)) {
                retryJob?.cancel()
                retryJob = null
                consecutiveFailures = 0
            }

            if (workerJob?.isActive != true) {
                shouldLaunchWorker = true
            }
        }

        if (shouldLaunchWorker) {
            launchWorker(forceRestart = forceRestart)
        }
    }

    private fun launchWorker(forceRestart: Boolean) {
        val job = scope.launch {
            advertiseMutex.withLock {
                var applyForce = forceRestart
                while (true) {
                    val target: AdvertiseRequest
                    val handleToStop: Any?
                    val splitMode: Boolean

                    synchronized(stateLock) {
                        val next = pendingRequest ?: return@withLock
                        // Sağlıklı aktif veya in-flight aynı payload geldiyse dokunma
                        if (!applyForce && activeHandle != null && next.hasSameConfig(activeRequest)) {
                            return@withLock
                        }
                        target = next
                        handleToStop = activeHandle
                        activeHandle = null
                        activeRequest = null
                        isConfirmedActive = false
                        splitMode = useSplitScanResponse
                    }

                    if (handleToStop != null) {
                        driver.stop(handleToStop)
                        synchronized(stateLock) {
                            lastStopElapsedMs = clockElapsedMs()
                        }
                        delay(slotReleaseDelayMs)
                    } else {
                        val remaining = synchronized(stateLock) {
                            if (lastStopElapsedMs == 0L) {
                                0L
                            } else {
                                (slotReleaseDelayMs - (clockElapsedMs() - lastStopElapsedMs))
                                    .coerceAtLeast(0L)
                            }
                        }
                        if (remaining > 0L) {
                            delay(remaining)
                        }
                    }

                    // Bekleme sırasında stop() veya daha yeni bir istek gelmiş olabilir
                    val latestTarget: AdvertiseRequest = synchronized(stateLock) {
                        val latest = pendingRequest ?: return@withLock
                        if (!applyForce && activeHandle != null && latest.hasSameConfig(activeRequest)) {
                            return@withLock
                        }
                        latest
                    }
                    if (!latestTarget.hasSameConfig(target)) {
                        applyForce = false
                        continue
                    }

                    // Callback'in senkron tetiklenmesine karşı handleReferansını driver.start içinde güncelliyoruz
                    var currentAttemptHandle: Any? = null
                    val createdHandle = driver.start(
                        request = latestTarget,
                        splitScanResponse = splitMode,
                        onStarted = { handle ->
                            handleStartSuccess(handle, latestTarget)
                        },
                        onFailure = { handle, errorCode ->
                            handleStartFailure(handle, errorCode)
                        },
                    )
                    currentAttemptHandle = createdHandle

                    synchronized(stateLock) {
                        if (createdHandle == null) {
                            // İzin/donanım eksik veya senkron hata: driver gerekli state'i bildirdi
                            activeHandle = null
                            activeRequest = null
                            isConfirmedActive = false
                            return@withLock
                        }
                        // onFailure senkron dönmüş ve activeHandle zaten temizlenmiş olabilir
                        if (activeHandle == null && !isConfirmedActive && pendingRequest == latestTarget && retryJob?.isActive != true) {
                            activeHandle = currentAttemptHandle
                            activeRequest = latestTarget
                        }
                    }

                    val changedDuringStart = synchronized(stateLock) {
                        val nowPending = pendingRequest
                        nowPending != null && !nowPending.hasSameConfig(latestTarget)
                    }
                    if (!changedDuringStart) {
                        break
                    }
                    applyForce = false
                }
            }
        }
        synchronized(stateLock) {
            workerJob = job
        }
    }

    private fun handleStartSuccess(handle: Any, request: AdvertiseRequest) {
        val accepted = synchronized(stateLock) {
            // Eğer start() senkron başarı dönerse activeHandle henüz atanmamış olabilir
            if (activeHandle != null && activeHandle !== handle) {
                false
            } else if (pendingRequest == null || !request.hasSameConfig(pendingRequest)) {
                // Başarı geldiğinde istek iptal edilmişse hemen slotu bırak
                activeHandle = null
                activeRequest = null
                isConfirmedActive = false
                false
            } else {
                activeHandle = handle
                activeRequest = request
                isConfirmedActive = true
                consecutiveFailures = 0
                retryJob?.cancel()
                retryJob = null
                true
            }
        }
        if (accepted) {
            driver.onAdvertisingActive(request)
        } else {
            driver.stop(handle)
            synchronized(stateLock) {
                lastStopElapsedMs = clockElapsedMs()
            }
        }
    }

    private fun handleStartFailure(handle: Any, errorCode: Int) {
        val shouldProcess = synchronized(stateLock) {
            if (activeHandle != null && activeHandle !== handle) {
                false
            } else {
                activeHandle = null
                activeRequest = null
                isConfirmedActive = false
                true
            }
        }
        if (!shouldProcess) return

        // Başarısız callback'i de zorla temizle ki Xiaomi/Android yığınında slot sızmasın
        driver.stop(handle)
        synchronized(stateLock) {
            lastStopElapsedMs = clockElapsedMs()
        }

        if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE) {
            val shouldSplitRetry = synchronized(stateLock) {
                if (!useSplitScanResponse) {
                    useSplitScanResponse = true
                    consecutiveFailures++
                    true
                } else {
                    false
                }
            }
            if (shouldSplitRetry) {
                scheduleRetry(delayMs = DATA_TOO_LARGE_RETRY_MS)
                return
            }
        }

        if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED) {
            driver.onHardwareUnsupported("Bu cihaz BLE Advertising özelliğini desteklemiyor.")
            return
        }

        val isTransient = errorCode == AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ||
            errorCode == AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED ||
            errorCode == AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR

        val backoffDelayMs: Long? = if (isTransient) {
            synchronized(stateLock) {
                if (pendingRequest == null || consecutiveFailures >= maxRetries) {
                    null
                } else {
                    val shift = consecutiveFailures.coerceAtMost(10)
                    consecutiveFailures++
                    (initialBackoffMs shl shift).coerceAtMost(maxBackoffMs)
                }
            }
        } else {
            null
        }

        driver.onAdvertiseError(errorCode = errorCode, willRetry = backoffDelayMs != null)
        if (backoffDelayMs != null) {
            scheduleRetry(delayMs = backoffDelayMs)
        }
    }

    private fun scheduleRetry(delayMs: Long) {
        synchronized(stateLock) {
            if (pendingRequest == null || retryJob?.isActive == true) return
            retryJob = scope.launch {
                delay(delayMs)
                val shouldRun = synchronized(stateLock) {
                    retryJob = null
                    pendingRequest != null && activeHandle == null
                }
                if (shouldRun) {
                    launchWorker(forceRestart = true)
                }
            }
        }
    }

    fun stopAdvertising() {
        val prevWorker: Job?
        synchronized(stateLock) {
            pendingRequest = null
            retryJob?.cancel()
            retryJob = null
            prevWorker = workerJob
            workerJob = null
            consecutiveFailures = 0
        }
        prevWorker?.cancel()

        scope.launch {
            advertiseMutex.withLock {
                val handle = synchronized(stateLock) {
                    val current = activeHandle
                    activeHandle = null
                    activeRequest = null
                    isConfirmedActive = false
                    current
                }
                if (handle != null) {
                    driver.stop(handle)
                    synchronized(stateLock) {
                        lastStopElapsedMs = clockElapsedMs()
                    }
                }
            }
            driver.onAdvertisingStopped()
        }
    }

    fun onBluetoothTurnedOff() {
        val prevWorker: Job?
        synchronized(stateLock) {
            retryJob?.cancel()
            retryJob = null
            prevWorker = workerJob
            workerJob = null
            activeHandle = null
            activeRequest = null
            isConfirmedActive = false
            consecutiveFailures = 0
            lastStopElapsedMs = 0L
        }
        prevWorker?.cancel()
    }

    fun onBluetoothTurnedOn() {
        val pending = synchronized(stateLock) {
            consecutiveFailures = 0
            pendingRequest
        }
        if (pending != null) {
            launchWorker(forceRestart = true)
        }
    }

    companion object {
        const val DEFAULT_SLOT_RELEASE_DELAY_MS: Long = 180L
        const val DEFAULT_INITIAL_BACKOFF_MS: Long = 1_000L
        const val DEFAULT_MAX_BACKOFF_MS: Long = 8_000L
        const val DEFAULT_MAX_RETRIES: Int = 6
        const val DATA_TOO_LARGE_RETRY_MS: Long = 250L
    }
}

/**
 * BLE donanım katmanının UI ve servis tarafından gözlemlenebilir yaşam döngüsü durumu.
 */
sealed class BleEngineState {
    data object Idle : BleEngineState()
    data object BluetoothDisabled : BleEngineState()
    data class PermissionMissing(val missingPermissions: List<String>) : BleEngineState()
    data class HardwareUnsupported(val reason: String) : BleEngineState()
    data class Active(
        val isScanning: Boolean,
        val isAdvertising: Boolean,
        val isSelfishMode: Boolean,
        val currentPacketDeviceId: String? = null,
    ) : BleEngineState()

    data class Error(val message: String, val errorCode: Int? = null) : BleEngineState()
}

/**
 * [MeshRouter] katmanının Android BLE donanımından bağımsız olarak birim test edilebilmesi için
 * soyutlanmış BLE taşıma sözleşmesi.
 */
interface BleTransport {
    val bleState: StateFlow<BleEngineState>
    fun enqueueBroadcast(packet: MeshPacket)
    fun stopAdvertising()
    fun startScanning(onPacketReceived: (packet: MeshPacket, rssi: Int) -> Unit)
    fun stopScanning()
    fun updatePowerAndRolePolicy(isLowBatteryMode: Boolean, isRescuerMode: Boolean)
    fun shutdown()
}

/**
 * Sabit 16-bit Service UUID üzerinden Service Data kullanarak eşleşmesiz (connectionless)
 * BLE Advertising ve Scanning gerçekleştiren üretim kalitesinde BLE motoru.
 */
class BleEngine(
    context: Context,
    private val scope: CoroutineScope,
) : BleTransport {

    private val appContext: Context = context.applicationContext
    private val bluetoothManager: BluetoothManager? =
        appContext.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager

    private val _bleState = MutableStateFlow<BleEngineState>(BleEngineState.Idle)
    override val bleState: StateFlow<BleEngineState> = _bleState.asStateFlow()

    private val stateLock = Any()
    private val receiverRegistered = AtomicBoolean(false)

    @Volatile
    private var scanRequested = false

    @Volatile
    private var scanCallbackTarget: ((MeshPacket, Int) -> Unit)? = null

    @Volatile
    private var isHardwareScanning = false

    @Volatile
    private var isLowBatteryMode = false

    @Volatile
    private var isRescuerMode = false

    private var delayedScanRetryJob: Job? = null

    // Android 30 saniyede 5 scan başlatma sınırını (scan throttling) aşmamak için kayan pencere
    private val recentScanStartTimestamps = ArrayDeque<Long>()

    private var activeScanCallback: ScanCallback? = null

    private val advertiseDriver = object : BleAdvertiseDriver {
        override fun start(
            request: AdvertiseRequest,
            splitScanResponse: Boolean,
            onStarted: (handle: Any) -> Unit,
            onFailure: (handle: Any, errorCode: Int) -> Unit,
        ): Any? = startHardwareAdvertising(
            request = request,
            splitScanResponse = splitScanResponse,
            onStarted = onStarted,
            onFailure = onFailure,
        )

        override fun stop(handle: Any) {
            stopHardwareAdvertisingCallback(handle as? AdvertiseCallback)
        }

        override fun onAdvertisingActive(request: AdvertiseRequest) {
            publishOperationalState()
        }

        override fun onAdvertisingStopped() {
            publishOperationalState()
        }

        override fun onHardwareUnsupported(reason: String) {
            _bleState.value = BleEngineState.HardwareUnsupported(reason)
        }

        override fun onAdvertiseError(errorCode: Int, willRetry: Boolean) {
            _bleState.value = BleEngineState.Error(
                message = advertiseFailureMessage(errorCode, willRetry),
                errorCode = errorCode,
            )
        }
    }

    private val advertiseController = BleAdvertiseController(
        scope = scope,
        driver = advertiseDriver,
        clockElapsedMs = { SystemClock.elapsedRealtime() },
    )

    private val bluetoothStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != BluetoothAdapter.ACTION_STATE_CHANGED) return
            val state = intent.getIntExtra(BluetoothAdapter.EXTRA_STATE, BluetoothAdapter.ERROR)
            when (state) {
                BluetoothAdapter.STATE_OFF,
                BluetoothAdapter.STATE_TURNING_OFF -> {
                    handleBluetoothTurnedOff()
                }
                BluetoothAdapter.STATE_ON -> {
                    handleBluetoothTurnedOn()
                }
            }
        }
    }

    override fun startScanning(onPacketReceived: (packet: MeshPacket, rssi: Int) -> Unit) {
        ensureBluetoothReceiverRegistered()
        scanCallbackTarget = onPacketReceived
        scanRequested = true
        evaluateAndApplyHardwareState()
    }

    override fun stopScanning() {
        scanRequested = false
        scanCallbackTarget = null
        delayedScanRetryJob?.cancel()
        delayedScanRetryJob = null
        stopHardwareScan()
        publishOperationalState()
    }

    override fun enqueueBroadcast(packet: MeshPacket) {
        ensureBluetoothReceiverRegistered()
        advertiseController.enqueue(
            request = packet.toAdvertiseRequest(isEffectiveSelfishMode()),
            forceRestart = false,
        )
    }

    override fun stopAdvertising() {
        advertiseController.stopAdvertising()
    }

    override fun updatePowerAndRolePolicy(isLowBatteryMode: Boolean, isRescuerMode: Boolean) {
        val prevSelfish = isEffectiveSelfishMode()
        val changed = this.isLowBatteryMode != isLowBatteryMode || this.isRescuerMode != isRescuerMode
        this.isLowBatteryMode = isLowBatteryMode
        this.isRescuerMode = isRescuerMode
        if (!changed) return

        val nowSelfish = isEffectiveSelfishMode()
        evaluateAndApplyHardwareState()
        if (prevSelfish != nowSelfish && advertiseController.hasPendingRequest()) {
            // Bencil Mod geçişinde TX/interval ayarları değişeceği için son bilinen isteği yenile
            lastRequestedPacket?.let { packet ->
                advertiseController.enqueue(
                    request = packet.toAdvertiseRequest(nowSelfish),
                    forceRestart = true,
                )
            }
        }
    }

    @Volatile
    private var lastRequestedPacket: MeshPacket? = null

    private fun MeshPacket.toAdvertiseRequest(selfishMode: Boolean): AdvertiseRequest {
        lastRequestedPacket = this
        return AdvertiseRequest(
            payload = toByteArray(),
            deviceId = deviceId,
            isWakeUp = isWakeUp,
            isSelfishMode = selfishMode,
        )
    }

    override fun shutdown() {
        scanRequested = false
        scanCallbackTarget = null
        lastRequestedPacket = null
        delayedScanRetryJob?.cancel()
        delayedScanRetryJob = null
        stopHardwareScan()
        advertiseController.stopAdvertising()
        unregisterBluetoothReceiverSafely()
        _bleState.value = BleEngineState.Idle
    }

    private fun isEffectiveSelfishMode(): Boolean = isLowBatteryMode && !isRescuerMode

    private fun evaluateAndApplyHardwareState() {
        if (!hasBleFeature()) {
            _bleState.value = BleEngineState.HardwareUnsupported(
                "Cihazda Bluetooth Low Energy (BLE) donanım desteği bulunmuyor.",
            )
            return
        }

        val adapter = bluetoothManager?.adapter
        if (adapter == null) {
            _bleState.value = BleEngineState.HardwareUnsupported("Bluetooth adaptörüne erişilemiyor.")
            return
        }

        if (!isBluetoothEnabledSafe(adapter)) {
            stopHardwareScan()
            _bleState.value = BleEngineState.BluetoothDisabled
            return
        }

        val missingScanPerms = missingScanPermissions()
        if (scanRequested && missingScanPerms.isNotEmpty()) {
            stopHardwareScan()
            _bleState.value = BleEngineState.PermissionMissing(missingScanPerms)
            return
        }

        if (isEffectiveSelfishMode()) {
            // Edge Case 2: Bencil Mod aktif -> taramayı tamamen kapat, sadece düşük güç reklam yap
            if (isHardwareScanning) {
                stopHardwareScan()
            }
        } else if (scanRequested && !isHardwareScanning) {
            startHardwareScanIfAllowed(adapter)
        }

        if (advertiseController.hasPendingRequest()) {
            lastRequestedPacket?.let { packet ->
                advertiseController.enqueue(
                    request = packet.toAdvertiseRequest(isEffectiveSelfishMode()),
                    forceRestart = false,
                )
            }
        } else {
            publishOperationalState()
        }
    }

    @SuppressLint("MissingPermission")
    private fun startHardwareAdvertising(
        request: AdvertiseRequest,
        splitScanResponse: Boolean,
        onStarted: (handle: Any) -> Unit,
        onFailure: (handle: Any, errorCode: Int) -> Unit,
    ): AdvertiseCallback? {
        if (!hasBleFeature()) {
            _bleState.value = BleEngineState.HardwareUnsupported("BLE donanımı desteklenmiyor.")
            return null
        }
        val adapter = bluetoothManager?.adapter
        if (adapter == null) {
            _bleState.value = BleEngineState.HardwareUnsupported("Bluetooth adaptörü bulunamadı.")
            return null
        }
        if (!isBluetoothEnabledSafe(adapter)) {
            _bleState.value = BleEngineState.BluetoothDisabled
            return null
        }

        val missingAdvPerms = missingAdvertisePermissions()
        if (missingAdvPerms.isNotEmpty()) {
            _bleState.value = BleEngineState.PermissionMissing(missingAdvPerms)
            return null
        }

        val supported = try {
            adapter.isMultipleAdvertisementSupported
        } catch (_: SecurityException) {
            _bleState.value = BleEngineState.PermissionMissing(missingAdvPerms)
            return null
        } catch (_: Exception) {
            false
        }
        if (!supported) {
            _bleState.value = BleEngineState.HardwareUnsupported(
                "Cihaz donanımı BLE Advertising (çoklu yayın) özelliğini desteklemiyor.",
            )
            return null
        }

        val advertiser: BluetoothLeAdvertiser = try {
            adapter.bluetoothLeAdvertiser
        } catch (_: SecurityException) {
            _bleState.value = BleEngineState.PermissionMissing(missingAdvertisePermissions())
            return null
        } catch (_: Exception) {
            null
        } ?: run {
            _bleState.value = BleEngineState.HardwareUnsupported("BLE Advertiser başlatılamadı.")
            return null
        }

        val advertiseMode = when {
            request.isWakeUp -> AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
            request.isSelfishMode -> AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
            else -> AdvertiseSettings.ADVERTISE_MODE_BALANCED
        }
        val txPowerLevel = when {
            request.isSelfishMode && !request.isWakeUp -> AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM
            else -> AdvertiseSettings.ADVERTISE_TX_POWER_HIGH
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(advertiseMode)
            .setTxPowerLevel(txPowerLevel)
            .setConnectable(false)
            .setTimeout(0)
            .build()

        val data = if (splitScanResponse) {
            AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceData(SERVICE_PARCEL_UUID, request.payload)
                .build()
        } else {
            AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceUuid(SERVICE_PARCEL_UUID)
                .addServiceData(SERVICE_PARCEL_UUID, request.payload)
                .build()
        }
        val scanResponse = if (splitScanResponse) {
            AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceUuid(SERVICE_PARCEL_UUID)
                .build()
        } else {
            null
        }

        val callback = object : AdvertiseCallback() {
            override fun onStartSuccess(settingsInEffect: AdvertiseSettings?) {
                onStarted(this)
            }

            override fun onStartFailure(errorCode: Int) {
                onFailure(this, errorCode)
            }
        }

        return try {
            if (scanResponse != null) {
                advertiser.startAdvertising(settings, data, scanResponse, callback)
            } else {
                advertiser.startAdvertising(settings, data, callback)
            }
            callback
        } catch (_: SecurityException) {
            _bleState.value = BleEngineState.PermissionMissing(missingAdvertisePermissions())
            null
        } catch (e: Exception) {
            _bleState.value = BleEngineState.Error(
                message = "BLE Advertising hatası: ${e.message ?: "Bilinmeyen hata"}",
            )
            null
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopHardwareAdvertisingCallback(callback: AdvertiseCallback?) {
        if (callback == null) return
        val advertiser = try {
            bluetoothManager?.adapter?.bluetoothLeAdvertiser
        } catch (_: Exception) {
            null
        } ?: return
        try {
            advertiser.stopAdvertising(callback)
        } catch (_: SecurityException) {
            // İzin geri alınmış olabilir; sessizce temizle
        } catch (_: Exception) {
            // Bluetooth kapatılmış olabilir
        }
    }

    @SuppressLint("MissingPermission")
    private fun startHardwareScanIfAllowed(adapter: BluetoothAdapter) {
        if (isHardwareScanning) return
        val missingPerms = missingScanPermissions()
        if (missingPerms.isNotEmpty()) {
            _bleState.value = BleEngineState.PermissionMissing(missingPerms)
            return
        }

        val scanner: BluetoothLeScanner = try {
            adapter.bluetoothLeScanner
        } catch (se: SecurityException) {
            _bleState.value = BleEngineState.PermissionMissing(missingPerms)
            return
        } catch (_: Exception) {
            null
        } ?: run {
            _bleState.value = BleEngineState.HardwareUnsupported("BLE Scanner kullanılamıyor.")
            return
        }

        // Edge Case 1: 30 saniyede 5 scan başlatma sınırına takılmamak için kendi iç korumamız
        val delayMs = synchronized(stateLock) {
            val now = SystemClock.elapsedRealtime()
            while (recentScanStartTimestamps.isNotEmpty() &&
                now - recentScanStartTimestamps.first() >= SCAN_THROTTLE_WINDOW_MS
            ) {
                recentScanStartTimestamps.removeFirst()
            }
            if (recentScanStartTimestamps.size >= MAX_SCAN_STARTS_PER_WINDOW) {
                val oldest = recentScanStartTimestamps.first()
                (SCAN_THROTTLE_WINDOW_MS - (now - oldest)).coerceAtLeast(250L)
            } else {
                recentScanStartTimestamps.addLast(now)
                0L
            }
        }

        if (delayMs > 0L) {
            if (delayedScanRetryJob?.isActive != true) {
                delayedScanRetryJob = scope.launch {
                    delay(delayMs)
                    if (scanRequested && !isEffectiveSelfishMode()) {
                        evaluateAndApplyHardwareState()
                    }
                }
            }
            return
        }

        val scanFilter = ScanFilter.Builder()
            .setServiceUuid(SERVICE_PARCEL_UUID)
            .build()

        val scanSettings = ScanSettings.Builder()
            .setScanMode(
                if (isRescuerMode) {
                    ScanSettings.SCAN_MODE_LOW_LATENCY
                } else {
                    ScanSettings.SCAN_MODE_BALANCED
                },
            )
            .setReportDelay(0L)
            .build()

        val callback = object : ScanCallback() {
            override fun onScanResult(callbackType: Int, result: ScanResult) {
                handleScanResult(result)
            }

            override fun onBatchScanResults(results: MutableList<ScanResult>) {
                for (result in results) {
                    handleScanResult(result)
                }
            }

            override fun onScanFailed(errorCode: Int) {
                if (activeScanCallback !== this) return
                activeScanCallback = null
                isHardwareScanning = false
                _bleState.value = BleEngineState.Error(
                    message = scanFailureMessage(errorCode),
                    errorCode = errorCode,
                )
            }
        }

        try {
            activeScanCallback = callback
            scanner.startScan(listOf(scanFilter), scanSettings, callback)
            isHardwareScanning = true
            publishOperationalState()
        } catch (se: SecurityException) {
            activeScanCallback = null
            isHardwareScanning = false
            _bleState.value = BleEngineState.PermissionMissing(missingScanPermissions())
        } catch (e: Exception) {
            activeScanCallback = null
            isHardwareScanning = false
            _bleState.value = BleEngineState.Error(
                message = "BLE tarama hatası: ${e.message ?: "Bilinmeyen hata"}",
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopHardwareScan() {
        val callback = activeScanCallback ?: run {
            isHardwareScanning = false
            return
        }
        val scanner = try {
            bluetoothManager?.adapter?.bluetoothLeScanner
        } catch (_: Exception) {
            null
        }
        if (scanner != null) {
            try {
                scanner.stopScan(callback)
            } catch (_: SecurityException) {
                // İzin eksikse sessizce temizle
            } catch (_: Exception) {
                // Adaptör kapalıysa sessizce temizle
            }
        }
        activeScanCallback = null
        isHardwareScanning = false
    }

    private fun handleScanResult(result: ScanResult) {
        val serviceBytes = result.scanRecord?.getServiceData(SERVICE_PARCEL_UUID) ?: return
        val packet = MeshPacket.fromByteArrayOrNull(serviceBytes) ?: return
        scanCallbackTarget?.invoke(packet, result.rssi)
    }

    private fun handleBluetoothTurnedOff() {
        stopHardwareScan()
        advertiseController.onBluetoothTurnedOff()
        _bleState.value = BleEngineState.BluetoothDisabled
    }

    private fun handleBluetoothTurnedOn() {
        advertiseController.onBluetoothTurnedOn()
        evaluateAndApplyHardwareState()
    }

    private fun publishOperationalState() {
        val adapter = bluetoothManager?.adapter
        if (!hasBleFeature() || adapter == null) return
        if (!isBluetoothEnabledSafe(adapter)) {
            _bleState.value = BleEngineState.BluetoothDisabled
            return
        }
        val isAdvActive = advertiseController.isAdvertisingActive()
        val hasPendingAdv = advertiseController.hasPendingRequest()
        if (!isHardwareScanning && !isAdvActive && !scanRequested && !hasPendingAdv) {
            _bleState.value = BleEngineState.Idle
            return
        }
        _bleState.value = BleEngineState.Active(
            isScanning = isHardwareScanning,
            isAdvertising = isAdvActive,
            isSelfishMode = isEffectiveSelfishMode(),
            currentPacketDeviceId = advertiseController.currentDeviceId(),
        )
    }

    private fun advertiseFailureMessage(errorCode: Int, willRetry: Boolean): String = when (errorCode) {
        AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE ->
            "BLE yayın paketi cihaz sınırını aştı (kod=$errorCode)"
        AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ->
            if (willRetry) {
                "BLE yayın kanalları dolu, yeniden deneniyor (kod=$errorCode)"
            } else {
                "BLE yayın kanalları dolu; Bluetooth'u kapatıp açın (kod=$errorCode)"
            }
        AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED ->
            "BLE yayını yenileniyor (kod=$errorCode)"
        AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR ->
            if (willRetry) {
                "BLE donanım iç hatası, yeniden deneniyor (kod=$errorCode)"
            } else {
                "BLE donanım iç hatası (kod=$errorCode)"
            }
        AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED ->
            "Bu cihaz BLE Advertising özelliğini desteklemiyor (kod=$errorCode)"
        else ->
            "BLE Advertising başlatılamadı (kod=$errorCode)"
    }

    private fun scanFailureMessage(errorCode: Int): String = when (errorCode) {
        ScanCallback.SCAN_FAILED_ALREADY_STARTED ->
            "BLE taraması zaten çalışıyor (kod=$errorCode)"
        ScanCallback.SCAN_FAILED_APPLICATION_REGISTRATION_FAILED ->
            "BLE tarama kaydı başarısız (kod=$errorCode)"
        ScanCallback.SCAN_FAILED_FEATURE_UNSUPPORTED ->
            "Bu cihaz BLE tarama filtresini desteklemiyor (kod=$errorCode)"
        ScanCallback.SCAN_FAILED_INTERNAL_ERROR ->
            "BLE tarama donanım hatası (kod=$errorCode)"
        else ->
            "BLE taraması başlatılamadı (kod=$errorCode)"
    }

    private fun hasBleFeature(): Boolean =
        appContext.packageManager.hasSystemFeature(PackageManager.FEATURE_BLUETOOTH_LE)

    private fun isBluetoothEnabledSafe(adapter: BluetoothAdapter): Boolean = try {
        adapter.isEnabled
    } catch (_: SecurityException) {
        false
    } catch (_: Exception) {
        false
    }

    private fun missingScanPermissions(): List<String> {
        val required = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_SCAN)
        } else {
            listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        return required.filter {
            ContextCompat.checkSelfPermission(appContext, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun missingAdvertisePermissions(): List<String> {
        val required = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(Manifest.permission.BLUETOOTH_ADVERTISE)
        } else {
            emptyList()
        }
        return required.filter {
            ContextCompat.checkSelfPermission(appContext, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    private fun ensureBluetoothReceiverRegistered() {
        if (!receiverRegistered.compareAndSet(false, true)) return
        val filter = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED)
        ContextCompat.registerReceiver(
            appContext,
            bluetoothStateReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    private fun unregisterBluetoothReceiverSafely() {
        if (!receiverRegistered.compareAndSet(true, false)) return
        try {
            appContext.unregisterReceiver(bluetoothStateReceiver)
        } catch (_: IllegalArgumentException) {
            // Receiver zaten kaldırılmış
        }
    }

    companion object {
        /**
         * AfetMesh için 16-bit Service UUID (`0xAF01`) tabanlı Bluetooth Base UUID.
         * Hem `addServiceUuid` hem `addServiceData` üzerinde kullanılır; ekran kapalıyken
         * `ScanFilter.setServiceUuid` ile donanım seviyesinde taramaya izin verir.
         */
        const val AFET_MESH_SERVICE_UUID: String = "0000AF01-0000-1000-8000-00805F9B34FB"
        val SERVICE_PARCEL_UUID: ParcelUuid = ParcelUuid.fromString(AFET_MESH_SERVICE_UUID)

        private const val SCAN_THROTTLE_WINDOW_MS: Long = 30_000L
        private const val MAX_SCAN_STARTS_PER_WINDOW: Int = 4
    }
}