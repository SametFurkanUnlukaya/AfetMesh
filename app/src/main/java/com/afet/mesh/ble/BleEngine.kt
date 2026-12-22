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
    private val advertiseMutex = Mutex()
    private val receiverRegistered = AtomicBoolean(false)

    @Volatile
    private var scanRequested = false

    @Volatile
    private var scanCallbackTarget: ((MeshPacket, Int) -> Unit)? = null

    @Volatile
    private var isHardwareScanning = false

    @Volatile
    private var isHardwareAdvertising = false

    @Volatile
    private var isLowBatteryMode = false

    @Volatile
    private var isRescuerMode = false

    @Volatile
    private var pendingPacket: MeshPacket? = null

    @Volatile
    private var lastAdvertisedPacket: MeshPacket? = null

    @Volatile
    private var lastAdvertisedLowPower: Boolean? = null

    @Volatile
    private var lastAdvertiseStartElapsedMs: Long = 0L

    // 31 byte sınırında DATA_TOO_LARGE dönen katı cihazlarda Service UUID'yi Scan Response'a böler
    @Volatile
    private var useSplitScanResponse: Boolean = false

    @Volatile
    private var consecutiveAdvertiseFailures: Int = 0

    private var advertiseWorkerJob: Job? = null
    private var advertiseRefreshJob: Job? = null
    private var advertiseRetryJob: Job? = null
    private var delayedScanRetryJob: Job? = null

    // Android 30 saniyede 5 scan başlatma sınırını (scan throttling) aşmamak için kayan pencere
    private val recentScanStartTimestamps = ArrayDeque<Long>()

    private var activeAdvertiseCallback: AdvertiseCallback? = null
    private var activeScanCallback: ScanCallback? = null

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
        pendingPacket = packet
        scheduleAdvertiseProcessing(forceRefresh = false)
    }

    override fun stopAdvertising() {
        pendingPacket = null
        advertiseWorkerJob?.cancel()
        advertiseWorkerJob = null
        advertiseRefreshJob?.cancel()
        advertiseRefreshJob = null
        advertiseRetryJob?.cancel()
        advertiseRetryJob = null
        consecutiveAdvertiseFailures = 0
        scope.launch {
            advertiseMutex.withLock {
                stopHardwareAdvertisingLocked()
            }
            publishOperationalState()
        }
    }

    override fun updatePowerAndRolePolicy(isLowBatteryMode: Boolean, isRescuerMode: Boolean) {
        val prevSelfish = isEffectiveSelfishMode()
        val changed = this.isLowBatteryMode != isLowBatteryMode || this.isRescuerMode != isRescuerMode
        this.isLowBatteryMode = isLowBatteryMode
        this.isRescuerMode = isRescuerMode
        if (!changed) return

        val nowSelfish = isEffectiveSelfishMode()
        evaluateAndApplyHardwareState()
        if (prevSelfish != nowSelfish && pendingPacket != null) {
            scheduleAdvertiseProcessing(forceRefresh = true)
        }
    }

    override fun shutdown() {
        scanRequested = false
        scanCallbackTarget = null
        pendingPacket = null
        consecutiveAdvertiseFailures = 0
        delayedScanRetryJob?.cancel()
        delayedScanRetryJob = null
        advertiseWorkerJob?.cancel()
        advertiseWorkerJob = null
        advertiseRefreshJob?.cancel()
        advertiseRefreshJob = null
        advertiseRetryJob?.cancel()
        advertiseRetryJob = null
        stopHardwareScan()
        scope.launch {
            advertiseMutex.withLock {
                stopHardwareAdvertisingLocked()
            }
        }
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

        if (pendingPacket != null) {
            scheduleAdvertiseProcessing(forceRefresh = false)
        } else {
            publishOperationalState()
        }
    }

    private fun scheduleAdvertiseProcessing(forceRefresh: Boolean) {
        if (advertiseWorkerJob?.isActive == true && !forceRefresh) {
            // Conflated pendingPacket zaten güncellendi; aktif işçi döngüsü sıradakini işleyecek
            return
        }

        if (forceRefresh) {
            advertiseWorkerJob?.cancel()
        }

        advertiseWorkerJob = scope.launch {
            advertiseMutex.withLock {
                while (true) {
                    val target = pendingPacket ?: break
                    val now = SystemClock.elapsedRealtime()
                    val elapsedSinceLastStart = now - lastAdvertiseStartElapsedMs
                    if (isHardwareAdvertising && elapsedSinceLastStart < ADVERTISE_DEBOUNCE_MS) {
                        delay(ADVERTISE_DEBOUNCE_MS - elapsedSinceLastStart)
                    }
                    // Gecikme sırasında daha yeni bir paket kuyruğa girmiş olabilir
                    val latestTarget = pendingPacket ?: break
                    val selfish = isEffectiveSelfishMode()
                    val sameBytes = lastAdvertisedPacket?.let {
                        it.toByteArray().contentEquals(latestTarget.toByteArray())
                    } == true
                    val refreshDue = (SystemClock.elapsedRealtime() - lastAdvertiseStartElapsedMs) >=
                            ADVERTISE_REFRESH_INTERVAL_MS

                    if (isHardwareAdvertising && sameBytes && lastAdvertisedLowPower == selfish && !refreshDue && !forceRefresh) {
                        break
                    }

                    startHardwareAdvertisingLocked(latestTarget, selfish)
                    // Döngü içinde başka bir güncelleme geldiyse tekrar değerlendir, gelmediyse çık
                    if (pendingPacket == latestTarget) {
                        break
                    }
                }
            }
            ensurePeriodicAdvertiseRefresh()
        }
    }

    private fun ensurePeriodicAdvertiseRefresh() {
        if (pendingPacket == null) {
            advertiseRefreshJob?.cancel()
            advertiseRefreshJob = null
            return
        }
        if (advertiseRefreshJob?.isActive == true) return
        advertiseRefreshJob = scope.launch {
            while (pendingPacket != null) {
                delay(ADVERTISE_REFRESH_INTERVAL_MS)
                if (pendingPacket != null) {
                    scheduleAdvertiseProcessing(forceRefresh = true)
                }
            }
        }
    }

    private fun scheduleAdvertiseRetry(delayMs: Long) {
        if (pendingPacket == null) return
        if (consecutiveAdvertiseFailures > MAX_ADVERTISE_RETRIES) return
        if (advertiseRetryJob?.isActive == true) return
        advertiseRetryJob = scope.launch {
            delay(delayMs)
            advertiseRetryJob = null
            if (pendingPacket != null) {
                scheduleAdvertiseProcessing(forceRefresh = true)
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun startHardwareAdvertisingLocked(packet: MeshPacket, selfishMode: Boolean) {
        if (!hasBleFeature()) {
            _bleState.value = BleEngineState.HardwareUnsupported("BLE donanımı desteklenmiyor.")
            return
        }
        val adapter = bluetoothManager?.adapter
        if (adapter == null) {
            _bleState.value = BleEngineState.HardwareUnsupported("Bluetooth adaptörü bulunamadı.")
            return
        }
        if (!isBluetoothEnabledSafe(adapter)) {
            _bleState.value = BleEngineState.BluetoothDisabled
            return
        }

        val missingAdvPerms = missingAdvertisePermissions()
        if (missingAdvPerms.isNotEmpty()) {
            _bleState.value = BleEngineState.PermissionMissing(missingAdvPerms)
            return
        }

        val supported = try {
            adapter.isMultipleAdvertisementSupported
        } catch (se: SecurityException) {
            _bleState.value = BleEngineState.PermissionMissing(missingAdvPerms)
            return
        } catch (_: Exception) {
            false
        }
        if (!supported) {
            _bleState.value = BleEngineState.HardwareUnsupported(
                "Cihaz donanımı BLE Advertising (çoklu yayın) özelliğini desteklemiyor.",
            )
            return
        }

        val advertiser: BluetoothLeAdvertiser = try {
            adapter.bluetoothLeAdvertiser
        } catch (se: SecurityException) {
            _bleState.value = BleEngineState.PermissionMissing(missingAdvertisePermissions())
            return
        } catch (_: Exception) {
            null
        } ?: run {
            _bleState.value = BleEngineState.HardwareUnsupported("BLE Advertiser başlatılamadı.")
            return
        }

        stopHardwareAdvertisingLockedInternal(advertiser)

        val advertiseMode = when {
            packet.isWakeUp -> AdvertiseSettings.ADVERTISE_MODE_LOW_LATENCY
            selfishMode -> AdvertiseSettings.ADVERTISE_MODE_LOW_POWER
            else -> AdvertiseSettings.ADVERTISE_MODE_BALANCED
        }
        val txPowerLevel = when {
            selfishMode && !packet.isWakeUp -> AdvertiseSettings.ADVERTISE_TX_POWER_MEDIUM
            else -> AdvertiseSettings.ADVERTISE_TX_POWER_HIGH
        }

        val settings = AdvertiseSettings.Builder()
            .setAdvertiseMode(advertiseMode)
            .setTxPowerLevel(txPowerLevel)
            .setConnectable(false)
            .setTimeout(0)
            .build()

        val splitMode = useSplitScanResponse
        val data = if (splitMode) {
            AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceData(SERVICE_PARCEL_UUID, packet.toByteArray())
                .build()
        } else {
            AdvertiseData.Builder()
                .setIncludeDeviceName(false)
                .setIncludeTxPowerLevel(false)
                .addServiceUuid(SERVICE_PARCEL_UUID)
                .addServiceData(SERVICE_PARCEL_UUID, packet.toByteArray())
                .build()
        }
        val scanResponse = if (splitMode) {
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
                if (activeAdvertiseCallback !== this) return
                consecutiveAdvertiseFailures = 0
                advertiseRetryJob?.cancel()
                advertiseRetryJob = null
                isHardwareAdvertising = true
                lastAdvertisedPacket = packet
                lastAdvertisedLowPower = selfishMode
                lastAdvertiseStartElapsedMs = SystemClock.elapsedRealtime()
                publishOperationalState()
            }

            override fun onStartFailure(errorCode: Int) {
                if (activeAdvertiseCallback !== this) return
                activeAdvertiseCallback = null
                isHardwareAdvertising = false
                lastAdvertisedPacket = null
                lastAdvertisedLowPower = null

                // 31 byte sınırına takılan cihazlarda Service UUID'yi Scan Response'a taşıyıp hemen yeniden dene
                if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE && !useSplitScanResponse) {
                    useSplitScanResponse = true
                    consecutiveAdvertiseFailures++
                    scheduleAdvertiseRetry(delayMs = 250L)
                    return
                }

                if (errorCode == AdvertiseCallback.ADVERTISE_FAILED_FEATURE_UNSUPPORTED) {
                    _bleState.value = BleEngineState.HardwareUnsupported(
                        "Bu cihaz BLE Advertising özelliğini desteklemiyor.",
                    )
                    return
                }

                _bleState.value = BleEngineState.Error(
                    message = advertiseFailureMessage(errorCode),
                    errorCode = errorCode,
                )

                val isTransient = errorCode == AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ||
                        errorCode == AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED ||
                        errorCode == AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR
                if (isTransient) {
                    consecutiveAdvertiseFailures++
                    scheduleAdvertiseRetry(delayMs = ADVERTISE_RETRY_DELAY_MS)
                }
            }
        }

        try {
            activeAdvertiseCallback = callback
            if (scanResponse != null) {
                advertiser.startAdvertising(settings, data, scanResponse, callback)
            } else {
                advertiser.startAdvertising(settings, data, callback)
            }
        } catch (se: SecurityException) {
            activeAdvertiseCallback = null
            isHardwareAdvertising = false
            _bleState.value = BleEngineState.PermissionMissing(missingAdvertisePermissions())
        } catch (e: Exception) {
            activeAdvertiseCallback = null
            isHardwareAdvertising = false
            _bleState.value = BleEngineState.Error(
                message = "BLE Advertising hatası: ${e.message ?: "Bilinmeyen hata"}",
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun stopHardwareAdvertisingLocked() {
        val adapter = bluetoothManager?.adapter ?: run {
            activeAdvertiseCallback = null
            isHardwareAdvertising = false
            lastAdvertisedPacket = null
            lastAdvertisedLowPower = null
            return
        }
        val advertiser = try {
            adapter.bluetoothLeAdvertiser
        } catch (_: Exception) {
            null
        }
        stopHardwareAdvertisingLockedInternal(advertiser)
    }

    @SuppressLint("MissingPermission")
    private fun stopHardwareAdvertisingLockedInternal(advertiser: BluetoothLeAdvertiser?) {
        val callback = activeAdvertiseCallback
        if (callback != null && advertiser != null) {
            try {
                advertiser.stopAdvertising(callback)
            } catch (_: SecurityException) {
                // İzin geri alınmış olabilir; sessizce temizle
            } catch (_: Exception) {
                // Bluetooth kapatılmış olabilir
            }
        }
        activeAdvertiseCallback = null
        isHardwareAdvertising = false
        lastAdvertisedPacket = null
        lastAdvertisedLowPower = null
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
        advertiseRetryJob?.cancel()
        advertiseRetryJob = null
        consecutiveAdvertiseFailures = 0
        scope.launch {
            advertiseMutex.withLock {
                activeAdvertiseCallback = null
                isHardwareAdvertising = false
                lastAdvertisedPacket = null
                lastAdvertisedLowPower = null
            }
            _bleState.value = BleEngineState.BluetoothDisabled
        }
    }

    private fun handleBluetoothTurnedOn() {
        consecutiveAdvertiseFailures = 0
        evaluateAndApplyHardwareState()
    }

    private fun publishOperationalState() {
        val adapter = bluetoothManager?.adapter
        if (!hasBleFeature() || adapter == null) return
        if (!isBluetoothEnabledSafe(adapter)) {
            _bleState.value = BleEngineState.BluetoothDisabled
            return
        }
        if (!isHardwareScanning && !isHardwareAdvertising && !scanRequested && pendingPacket == null) {
            _bleState.value = BleEngineState.Idle
            return
        }
        _bleState.value = BleEngineState.Active(
            isScanning = isHardwareScanning,
            isAdvertising = isHardwareAdvertising,
            isSelfishMode = isEffectiveSelfishMode(),
            currentPacketDeviceId = lastAdvertisedPacket?.deviceId ?: pendingPacket?.deviceId,
        )
    }

    private fun advertiseFailureMessage(errorCode: Int): String = when (errorCode) {
        AdvertiseCallback.ADVERTISE_FAILED_DATA_TOO_LARGE ->
            "BLE yayın paketi cihaz sınırını aştı (kod=$errorCode)"
        AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS ->
            "BLE yayın kanalları dolu, yeniden deneniyor (kod=$errorCode)"
        AdvertiseCallback.ADVERTISE_FAILED_ALREADY_STARTED ->
            "BLE yayını yenileniyor (kod=$errorCode)"
        AdvertiseCallback.ADVERTISE_FAILED_INTERNAL_ERROR ->
            "BLE donanım iç hatası, yeniden deneniyor (kod=$errorCode)"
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

        private const val ADVERTISE_DEBOUNCE_MS: Long = 500L
        private const val ADVERTISE_REFRESH_INTERVAL_MS: Long = 15_000L
        private const val ADVERTISE_RETRY_DELAY_MS: Long = 2_000L
        private const val MAX_ADVERTISE_RETRIES: Int = 5
        private const val SCAN_THROTTLE_WINDOW_MS: Long = 30_000L
        private const val MAX_SCAN_STARTS_PER_WINDOW: Int = 4
    }
}