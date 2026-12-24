package com.afet.mesh

import android.content.Context
import com.afet.mesh.ble.BleEngine
import com.afet.mesh.model.MeshPacket
import com.afet.mesh.power.AndroidCityLocationResolver
import com.afet.mesh.power.BatteryController
import com.afet.mesh.power.CityChangeDetector
import com.afet.mesh.power.EmergencyAlarmController
import com.afet.mesh.power.UserPrefs
import com.afet.mesh.router.MeshRouter
import com.afet.mesh.service.MeshForegroundService
import com.afet.mesh.simulator.DisasterSimulatorEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Görevli tarama oturumunun aktiflik ve artan `wakeUpWaveSeq` sıra numarası durumu.
 */
private data class RescuerScanSession(
    val isScanning: Boolean = false,
    val waveSeq: Int = 0,
)

/**
 * Uygulama genelindeki çalışma modunu temsil eder.
 */
enum class OperatingMode {
    IDLE,
    VICTIM,
    RESCUER,
}

/**
 * AfetMesh çekirdek bileşenlerini tek bir yerden yöneten hafif Service Locator / DI konteyneri.
 */
object AfetMeshContainer {

    private val lock = Any()

    @Volatile
    private var initialized = false

    private lateinit var appContext: Context

    val appScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    lateinit var userPrefs: UserPrefs
        private set

    lateinit var batteryController: BatteryController
        private set

    lateinit var alarmController: EmergencyAlarmController
        private set

    lateinit var bleEngine: BleEngine
        private set

    lateinit var meshRouter: MeshRouter
        private set

    lateinit var cityChangeDetector: CityChangeDetector
        private set

    lateinit var simulatorEngine: DisasterSimulatorEngine
        private set

    private val _operatingMode = MutableStateFlow(OperatingMode.IDLE)
    val operatingMode: StateFlow<OperatingMode> = _operatingMode.asStateFlow()

    private val _rescuerScanSession = MutableStateFlow(RescuerScanSession())
    val isRescuerScanning: StateFlow<Boolean> = _rescuerScanSession
        .map { it.isScanning }
        .stateIn(appScope, SharingStarted.Eagerly, false)

    private val _isAppInForeground = MutableStateFlow(false)
    val isAppInForeground: StateFlow<Boolean> = _isAppInForeground.asStateFlow()

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val appContext = context.applicationContext
            this.appContext = appContext
            userPrefs = UserPrefs(appContext)
            batteryController = BatteryController(appContext)
            alarmController = EmergencyAlarmController(appContext)
            bleEngine = BleEngine(appContext, appScope)
            meshRouter = MeshRouter(
                localDeviceIdProvider = { userPrefs.getOrCreateDeviceId() },
                bleTransport = bleEngine,
                scope = appScope,
                localCityCodeProvider = { userPrefs.getCityCode() },
            )
            meshRouter.setOperationCityCode(userPrefs.getRescuerOperationCityCode())

            val locationResolver = AndroidCityLocationResolver(appContext)
            cityChangeDetector = CityChangeDetector(
                registeredCityProvider = { userPrefs.getCityCode() },
                updateRegisteredCity = { newCity -> userPrefs.setCityCode(newCity) },
                lastCheckTimestampProvider = { userPrefs.getLastCityCheckTimestampMs() },
                saveLastCheckTimestamp = { ts -> userPrefs.setLastCityCheckTimestampMs(ts) },
                locationCityResolver = { locationResolver.resolveCurrentCityCode() },
            )
            simulatorEngine = DisasterSimulatorEngine(
                meshRouter = meshRouter,
                scope = appScope,
            )
            startRemoteBeepListener()
            startPolicyAndPacketCoordinator()
            initialized = true
        }
    }

    /**
     * Görevliden gelen uzaktan düdük komutlarını uygulama genelinde dinler.
     * UI açık olmasa da (ön plan servisi çalışırken) düdük çalabilsin diye ViewModel yerine burada tutulur.
     */
    private fun startRemoteBeepListener() {
        appScope.launch {
            meshRouter.beepEvents.collect { command ->
                if (_operatingMode.value == OperatingMode.RESCUER) return@collect
                if (command.start) {
                    alarmController.startRemoteWhistle(
                        scope = appScope,
                        rescuerId = command.rescuerDeviceId,
                        sessionSeq = command.sessionSeq,
                    )
                } else {
                    alarmController.stopRemoteWhistle(clearSilenceLock = true)
                }
            }
        }
    }

    /** Uygulama ön plan durumunu günceller (`MainActivity.onStart` / `onStop`). */
    fun setAppInForeground(inForeground: Boolean) {
        _isAppInForeground.value = inForeground
    }

    fun cancelWakeUpNotification() {
        if (!initialized) return
        MeshForegroundService.cancelWakeUpNotification(appContext)
    }

    fun cancelRemoteWhistleNotification() {
        if (!initialized) return
        MeshForegroundService.cancelRemoteWhistleNotification(appContext)
    }

    /**
     * Kazazede şeritten, bildirimden veya durum değiştirerek uzaktan düdüğü susturduğunda
     * kullanılan tek merkez metot: sesi durdurur, bildirimi kapatır ve görevliye `SILENCED` gönderir.
     */
    fun silenceRemoteWhistleAndNotifyRescuer() {
        if (!initialized) return
        val session = alarmController.silenceRemoteWhistle()
        cancelRemoteWhistleNotification()
        if (session != null && _operatingMode.value != OperatingMode.RESCUER) {
            meshRouter.sendBeepSilenced(
                rescuerDeviceId = session.first,
                sessionSeq = session.second,
                cityCode = userPrefs.getCityCode(),
                batteryLevel = batteryController.getBatteryPercentage().toInt(),
            )
        }
    }

    /**
     * Güç politikası (Bencil Mod), rol ve yerel yayın paketini tek bir merkezden yönetir.
     * Hem ön plan servisi hem de simülasyon/fallback akışı bu tek kaynağı kullanır.
     */
    private fun startPolicyAndPacketCoordinator() {
        appScope.launch {
            combine(
                batteryController.batteryState,
                _operatingMode,
                _rescuerScanSession,
                userPrefs.profileFlow,
                meshRouter.operationCityCode,
            ) { battery, mode, scanSession, profile, opCity ->
                val isRescuer = mode == OperatingMode.RESCUER
                bleEngine.updatePowerAndRolePolicy(
                    isLowBatteryMode = battery.isLowBatteryMode,
                    isRescuerMode = isRescuer,
                )
                meshRouter.setRescuerRole(isRescuer)
                meshRouter.setSelfishMode(battery.isLowBatteryMode && !isRescuer)

                when (mode) {
                    OperatingMode.RESCUER -> {
                        if (scanSession.isScanning) {
                            meshRouter.updateOwnPacket(
                                MeshPacket.wakeUp(
                                    rescuerDeviceId = profile.deviceId,
                                    cityCode = opCity,
                                    batteryLevel = battery.effectiveLevel,
                                    bloodType = profile.bloodType.code,
                                    waveSeq = scanSession.waveSeq,
                                ),
                            )
                        } else {
                            meshRouter.updateOwnPacket(null)
                        }
                    }

                    OperatingMode.VICTIM -> {
                        // STANDBY (hasUserSelectedStatus == false) iken pasif dinleme yapılır;
                        // henüz uyanmamış telefon görevli ekranında "KÖPRÜ" olarak görünmez.
                        if (profile.hasUserSelectedStatus) {
                            meshRouter.updateOwnPacket(
                                MeshPacket(
                                    packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
                                    deviceId = profile.deviceId,
                                    status = profile.status,
                                    batteryLevel = battery.effectiveLevelByte,
                                    bloodType = profile.bloodType.code,
                                    hopCount = 0,
                                    cityCode = profile.cityCode,
                                    medicalFlags = profile.medicalFlags,
                                ),
                            )
                        } else {
                            meshRouter.updateOwnPacket(null)
                        }
                    }

                    OperatingMode.IDLE -> {
                        meshRouter.updateOwnPacket(null)
                    }
                }
            }.collect {}
        }
    }

    fun setRescuerScanning(scanning: Boolean) {
        _rescuerScanSession.update { current ->
            if (current.isScanning == scanning) {
                current
            } else if (scanning) {
                val nextSeq = (current.waveSeq % MeshPacket.MAX_WAKE_UP_WAVE_SEQ) + 1
                RescuerScanSession(isScanning = true, waveSeq = nextSeq)
            } else {
                current.copy(isScanning = false)
            }
        }
    }

    fun setOperatingMode(mode: OperatingMode) {
        _operatingMode.value = mode
        if (!initialized) return
        val isRescuer = mode == OperatingMode.RESCUER
        val isLowBattery = batteryController.isLowPowerMode()
        bleEngine.updatePowerAndRolePolicy(
            isLowBatteryMode = isLowBattery,
            isRescuerMode = isRescuer,
        )
        meshRouter.setRescuerRole(isRescuer)
        meshRouter.setSelfishMode(isLowBattery && !isRescuer)
        if (isRescuer) {
            meshRouter.setOperationCityCode(userPrefs.getRescuerOperationCityCode())
        }
    }
}