package com.afet.mesh

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.afet.mesh.ble.BleEngineState
import com.afet.mesh.model.BloodType
import com.afet.mesh.model.CityCatalog
import com.afet.mesh.model.DiscoveredNode
import com.afet.mesh.model.MeshEdge
import com.afet.mesh.model.MeshPacket
import com.afet.mesh.power.BatteryState
import com.afet.mesh.power.CityChangeProposal
import com.afet.mesh.power.UserProfile
import com.afet.mesh.power.WhistleMode
import com.afet.mesh.service.MeshForegroundService
import com.afet.mesh.simulator.SimulatedFieldNode
import com.afet.mesh.simulator.SimulatedNodeState
import com.afet.mesh.simulator.SimulatorConfig
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * Kazazede / Köprü kullanıcısının arayüz durum akışı.
 */
enum class VictimUiPhase {
    STANDBY,
    EMERGENCY_TRIAGE,
    RELAY_SAFE,
    TRAPPED_SOS,
}

/**
 * UI katmanı ile [AfetMeshContainer] içindeki çekirdek ağ, şehir izolasyonu,
 * güç yönetimi, 24 saatlik şehir değişim algılayıcısı ve dinamik saha simülatörünü bağlayan [ViewModel].
 */
class AfetMeshViewModel : ViewModel() {

    private val userPrefs = AfetMeshContainer.userPrefs
    private val batteryController = AfetMeshContainer.batteryController
    private val alarmController = AfetMeshContainer.alarmController
    private val bleEngine = AfetMeshContainer.bleEngine
    private val meshRouter = AfetMeshContainer.meshRouter
    private val cityChangeDetector = AfetMeshContainer.cityChangeDetector
    private val simulatorEngine = AfetMeshContainer.simulatorEngine

    val userProfile: StateFlow<UserProfile> = userPrefs.profileFlow
    val batteryState: StateFlow<BatteryState> = batteryController.batteryState
    val bleState: StateFlow<BleEngineState> = bleEngine.bleState
    val discoveredNodes: StateFlow<List<DiscoveredNode>> = meshRouter.discoveredNodes
    val meshEdges: StateFlow<List<MeshEdge>> = meshRouter.meshEdges
    val operatingMode: StateFlow<OperatingMode> = AfetMeshContainer.operatingMode
    val activeBroadcastPacket: StateFlow<MeshPacket?> = meshRouter.activeBroadcastPacket
    val relayPoolSize: StateFlow<Int> = meshRouter.relayPoolSize
    val relayedPacketCount: StateFlow<Int> = meshRouter.relayedPacketCount
    val isEmergencyMode: StateFlow<Boolean> = meshRouter.isEmergencyMode

    val operationCityCode: StateFlow<Int> = meshRouter.operationCityCode
    val includeGuestCities: StateFlow<Boolean> = meshRouter.includeGuestCities
    val filteredOutCityPacketCount: StateFlow<Int> = meshRouter.filteredOutCityPacketCount

    val simulatedNodes: StateFlow<List<SimulatedFieldNode>> = simulatorEngine.nodes
    val simulatorConfig: StateFlow<SimulatorConfig> = simulatorEngine.config
    val simulatorTickCount: StateFlow<Int> = simulatorEngine.tickCount

    private val _victimPhase = MutableStateFlow(resolveInitialVictimPhase())
    val victimPhase: StateFlow<VictimUiPhase> = _victimPhase.asStateFlow()

    private val _triageCountdownSeconds = MutableStateFlow(TRIAGE_COUNTDOWN_SECONDS)
    val triageCountdownSeconds: StateFlow<Int> = _triageCountdownSeconds.asStateFlow()

    private val _isTriageAlarmMuted = MutableStateFlow(false)
    val isTriageAlarmMuted: StateFlow<Boolean> = _isTriageAlarmMuted.asStateFlow()

    /** Kazazede cihazında düdüğün durumu (kapalı / elle / görevli tarafından uzaktan). */
    val whistleMode: StateFlow<WhistleMode> = alarmController.whistleMode
    val remoteWhistleRescuerId: StateFlow<String?> = alarmController.remoteWhistleRescuerId
    val isWhistleActive: StateFlow<Boolean> = alarmController.whistleMode
        .map { it != WhistleMode.OFF }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** Görevlinin şu an uzaktan düdük çaldırdığı hedef cihazlar. */
    val activeBeepTargets: StateFlow<Set<String>> = meshRouter.activeBeepTargets

    private val _isRescuerScanning = MutableStateFlow(false)
    val isRescuerScanning: StateFlow<Boolean> = _isRescuerScanning.asStateFlow()

    private val _isTopologyGraphMode = MutableStateFlow(true)
    val isTopologyGraphMode: StateFlow<Boolean> = _isTopologyGraphMode.asStateFlow()

    private val _isRescuerAuthenticated = MutableStateFlow(userPrefs.isRescuerLoggedIn())
    val isRescuerAuthenticated: StateFlow<Boolean> = _isRescuerAuthenticated.asStateFlow()

    private val _rescuerAuthError = MutableStateFlow<String?>(null)
    val rescuerAuthError: StateFlow<String?> = _rescuerAuthError.asStateFlow()

    private val _profileSavedBanner = MutableStateFlow(false)
    val profileSavedBanner: StateFlow<Boolean> = _profileSavedBanner.asStateFlow()

    private val _pendingCityChangeProposal = MutableStateFlow<CityChangeProposal?>(null)
    val pendingCityChangeProposal: StateFlow<CityChangeProposal?> =
        _pendingCityChangeProposal.asStateFlow()

    private var countdownJob: Job? = null
    private var profileSavedResetJob: Job? = null

    init {
        batteryController.startMonitoring()

        viewModelScope.launch {
            combine(
                batteryController.batteryState,
                AfetMeshContainer.operatingMode,
                userPrefs.profileFlow,
                meshRouter.operationCityCode,
            ) { battery, mode, profile, opCity ->
                val isRescuer = mode == OperatingMode.RESCUER
                bleEngine.updatePowerAndRolePolicy(
                    isLowBatteryMode = battery.isLowBatteryMode,
                    isRescuerMode = isRescuer,
                )
                meshRouter.setRescuerRole(isRescuer)
                meshRouter.setSelfishMode(battery.isLowBatteryMode && !isRescuer)

                if (mode == OperatingMode.RESCUER) {
                    if (_isRescuerScanning.value) {
                        meshRouter.updateOwnPacket(
                            MeshPacket(
                                packetType = MeshPacket.PACKET_TYPE_WAKE_UP,
                                deviceId = profile.deviceId,
                                status = MeshPacket.STATUS_SAFE_RELAY_ONLY,
                                batteryLevel = battery.effectiveLevelByte,
                                bloodType = profile.bloodType.code,
                                hopCount = 0,
                                cityCode = opCity,
                                medicalFlags = 0,
                            ),
                        )
                    }
                } else {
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
                }
            }.collect {}
        }

        // Aynı şehre (veya Ulusal 0'a) ait WAKE_UP geldiğinde Kazazede Triyaj ekranını aç
        viewModelScope.launch {
            meshRouter.wakeUpEvents.collect {
                val isRescuer = operatingMode.value == OperatingMode.RESCUER
                if (!isRescuer && _victimPhase.value == VictimUiPhase.STANDBY) {
                    enterEmergencyTriage()
                }
            }
        }
    }

    fun onPermissionsAndBluetoothReady(context: Context) {
        val currentMode = operatingMode.value
        try {
            when (currentMode) {
                OperatingMode.RESCUER -> MeshForegroundService.startRescuerMode(context)
                OperatingMode.VICTIM, OperatingMode.IDLE -> MeshForegroundService.startVictimMode(context)
            }
        } catch (_: Exception) {
            meshRouter.start()
        }
    }

    fun enterVictimMode(context: Context, gateReady: Boolean) {
        AfetMeshContainer.setOperatingMode(OperatingMode.VICTIM)
        _isRescuerScanning.value = false
        if (gateReady) {
            try {
                MeshForegroundService.startVictimMode(context)
            } catch (_: Exception) {
                meshRouter.start()
            }
        } else {
            meshRouter.start()
        }
    }

    fun enterRescuerMode(context: Context, gateReady: Boolean) {
        stopTriageCountdownAndAlarm()
        alarmController.stopAll()
        AfetMeshContainer.setOperatingMode(OperatingMode.RESCUER)
        if (_isRescuerAuthenticated.value && gateReady && _isRescuerScanning.value) {
            try {
                MeshForegroundService.startRescuerMode(context)
            } catch (_: Exception) {
                startRescuerWakeUpDirect()
            }
        }
    }

    fun returnToModeSelection() {
        stopTriageCountdownAndAlarm()
        alarmController.stopAll()
        _isRescuerScanning.value = false
        meshRouter.stop()
        AfetMeshContainer.setOperatingMode(OperatingMode.IDLE)
    }

    // --- Görevli Kurumsal Giriş & Operasyon Şehri ---

    fun loginRescuer(
        username: String,
        password: String,
        operationCityCode: Int,
    ): Boolean {
        val valid = username.trim().equals(RESCUER_USERNAME, ignoreCase = true) &&
            password == RESCUER_PASSWORD
        if (!valid) {
            _rescuerAuthError.value = "Hatalı kullanıcı adı veya şifre. (Yetkili: afad / 1122)"
            return false
        }
        _rescuerAuthError.value = null
        userPrefs.setRescuerOperationCityCode(operationCityCode)
        userPrefs.setRescuerLoggedIn(true)
        meshRouter.setOperationCityCode(operationCityCode)
        _isRescuerAuthenticated.value = true
        return true
    }

    fun clearRescuerAuthError() {
        _rescuerAuthError.value = null
    }

    fun logoutRescuer(context: Context) {
        _isRescuerScanning.value = false
        meshRouter.stop()
        meshRouter.updateOwnPacket(null)
        userPrefs.setRescuerLoggedIn(false)
        _isRescuerAuthenticated.value = false
        _rescuerAuthError.value = null
        try {
            MeshForegroundService.stop(context)
        } catch (_: Exception) {
            // Yoksay
        }
    }

    fun setRescuerOperationCity(cityCode: Int) {
        userPrefs.setRescuerOperationCityCode(cityCode)
        meshRouter.setOperationCityCode(cityCode)
        if (_isRescuerScanning.value) {
            startRescuerWakeUpDirect()
        }
    }

    fun setIncludeGuestCities(include: Boolean) {
        meshRouter.setIncludeGuestCities(include)
    }

    fun setTopologyGraphMode(enabled: Boolean) {
        _isTopologyGraphMode.value = enabled
    }

    fun toggleTopologyGraphMode() {
        _isTopologyGraphMode.value = !_isTopologyGraphMode.value
    }

    // --- Kazazede Profili & Triyaj ---

    fun saveProfile(
        fullName: String,
        bloodType: BloodType,
        cityCode: Int,
        medicalFlags: Int,
    ) {
        userPrefs.setFullName(fullName)
        userPrefs.setBloodType(bloodType)
        userPrefs.setCityCode(cityCode)
        userPrefs.setMedicalFlags(medicalFlags)

        _profileSavedBanner.value = true
        profileSavedResetJob?.cancel()
        profileSavedResetJob = viewModelScope.launch {
            delay(2_500L)
            _profileSavedBanner.value = false
        }
    }

    fun enterEmergencyTriage() {
        if (_victimPhase.value == VictimUiPhase.EMERGENCY_TRIAGE && countdownJob?.isActive == true) {
            return
        }
        alarmController.stopWhistleBeacon()
        _isTriageAlarmMuted.value = false
        _victimPhase.value = VictimUiPhase.EMERGENCY_TRIAGE
        _triageCountdownSeconds.value = TRIAGE_COUNTDOWN_SECONDS

        alarmController.startTriageAlarm(viewModelScope)
        countdownJob?.cancel()
        countdownJob = viewModelScope.launch {
            for (remaining in TRIAGE_COUNTDOWN_SECONDS downTo 1) {
                _triageCountdownSeconds.value = remaining
                delay(1_000L)
            }
            _triageCountdownSeconds.value = 0
            confirmTrappedSos()
        }
    }

    fun toggleMuteTriageAlarm() {
        val nextMuted = !_isTriageAlarmMuted.value
        _isTriageAlarmMuted.value = nextMuted
        if (nextMuted) {
            alarmController.stopTriageAlarm()
        } else if (_victimPhase.value == VictimUiPhase.EMERGENCY_TRIAGE) {
            alarmController.startTriageAlarm(viewModelScope)
        }
    }

    fun confirmSafeRelay() {
        stopTriageCountdownAndAlarm()
        alarmController.stopWhistleBeacon()
        userPrefs.setUserStatus(MeshPacket.STATUS_SAFE_RELAY_ONLY)
        _victimPhase.value = VictimUiPhase.RELAY_SAFE
        meshRouter.start()
        pushCurrentVictimPacket(MeshPacket.STATUS_SAFE_RELAY_ONLY)
    }

    fun confirmTrappedSos() {
        stopTriageCountdownAndAlarm()
        userPrefs.setUserStatus(MeshPacket.STATUS_TRAPPED_NEED_HELP)
        _victimPhase.value = VictimUiPhase.TRAPPED_SOS
        meshRouter.start()
        pushCurrentVictimPacket(MeshPacket.STATUS_TRAPPED_NEED_HELP)
    }

    fun returnToStandby() {
        stopTriageCountdownAndAlarm()
        alarmController.stopAll()
        userPrefs.resetStatusSelection()
        _victimPhase.value = VictimUiPhase.STANDBY
        pushCurrentVictimPacket(MeshPacket.STATUS_SAFE_RELAY_ONLY)
    }

    fun toggleWhistleBeacon() {
        if (alarmController.whistleMode.value == WhistleMode.REMOTE) {
            alarmController.silenceRemoteWhistle()
            return
        }
        if (alarmController.whistleMode.value == WhistleMode.OFF) {
            // viewModelScope yerine uygulama kapsamı: ekran dönse / arka plana geçse de düdük sürer
            alarmController.startWhistleBeacon(AfetMeshContainer.appScope)
        } else {
            alarmController.stopWhistleBeacon()
        }
    }

    // --- Görevli: Seçili Kazazedeye Uzaktan Düdük Çaldırma ---

    /**
     * Görevli radarda seçtiği [targetDeviceId] cihazına BLE üzerinden düdük başlat/durdur komutu yollar.
     */
    fun toggleRemoteBeep(targetDeviceId: String) {
        val start = targetDeviceId !in meshRouter.activeBeepTargets.value
        sendRemoteBeep(targetDeviceId, start)
    }

    fun sendRemoteBeep(targetDeviceId: String, start: Boolean) {
        if (operatingMode.value != OperatingMode.RESCUER || !_isRescuerAuthenticated.value) return
        val profile = userPrefs.profileFlow.value
        val packet = MeshPacket.beepRequest(
            rescuerDeviceId = profile.deviceId,
            targetDeviceId = targetDeviceId,
            start = start,
            cityCode = meshRouter.operationCityCode.value,
            batteryLevel = batteryController.getBatteryPercentage().toInt(),
        )
        meshRouter.start()
        meshRouter.sendBeepRequest(packet)
    }

    /** Tek cihaz demosu: görevliden bu cihaza düdük isteği gelmiş gibi davran. */
    fun simulateIncomingBeepRequest(start: Boolean) {
        meshRouter.simulateIncomingBeepRequest(start)
    }

    fun toggleRescuerScanning(context: Context, gateReady: Boolean) {
        if (!_isRescuerAuthenticated.value) return
        val nextActive = !_isRescuerScanning.value
        _isRescuerScanning.value = nextActive
        if (nextActive) {
            AfetMeshContainer.setOperatingMode(OperatingMode.RESCUER)
            startRescuerWakeUpDirect()
            if (gateReady) {
                try {
                    MeshForegroundService.triggerWakeUp(context)
                } catch (_: Exception) {
                    // Doğrudan Router zaten başlatıldı
                }
            }
        } else {
            meshRouter.stop()
            meshRouter.updateOwnPacket(null)
            try {
                MeshForegroundService.stop(context)
            } catch (_: Exception) {
                // Yoksay
            }
        }
    }

    fun refreshStaleNodes() {
        meshRouter.refreshStaleNodes()
    }

    // --- 24 Saatlik Akıllı Şehir Değişikliği Algılama ---

    fun checkCityChangeIfDue() {
        viewModelScope.launch {
            val proposal = cityChangeDetector.checkIfDue(force = false)
            if (proposal != null) {
                _pendingCityChangeProposal.value = proposal
            }
        }
    }

    fun triggerSimulatedCityChange(targetCityCode: Int = 6) {
        _pendingCityChangeProposal.value = cityChangeDetector.createSimulatedProposal(targetCityCode)
    }

    fun acceptCityChange() {
        val proposal = _pendingCityChangeProposal.value ?: return
        cityChangeDetector.onUserAccepted(proposal)
        _pendingCityChangeProposal.value = null
    }

    fun declineCityChange() {
        cityChangeDetector.onUserDeclined()
        _pendingCityChangeProposal.value = null
    }

    // --- Dinamik Saha Simülatörü Kontrolleri ---

    fun simulateWakeUpForCity(context: Context, gateReady: Boolean, targetCityCode: Int) {
        val registeredCity = userPrefs.getCityCode()
        val matchesLocal = targetCityCode == CityCatalog.NATIONAL_CODE || targetCityCode == registeredCity
        if (matchesLocal) {
            userPrefs.resetStatusSelection()
            _victimPhase.value = VictimUiPhase.STANDBY
            enterVictimMode(context, gateReady)
        }
        meshRouter.simulateIncomingWakeUp(cityCode = targetCityCode)
    }

    fun setSimulatedBattery(level: Int?) {
        batteryController.setSimulatedBattery(level)
    }

    fun loadMajorEarthquakeScenario() {
        val opCity = userPrefs.getRescuerOperationCityCode()
        meshRouter.setOperationCityCode(opCity)
        simulatorEngine.loadMajorEarthquakeScenario(opCity)
    }

    fun clearSimulatorField() {
        simulatorEngine.clearField()
    }

    fun setSimulatorAutoTick(enabled: Boolean) {
        simulatorEngine.setAutoTickEnabled(enabled)
    }

    fun setSimulatorSpeed(multiplier: Int) {
        simulatorEngine.setSpeedMultiplier(multiplier)
    }

    fun setRescuerWalkDeltaDb(deltaDb: Int) {
        simulatorEngine.setRescuerWalkDeltaDb(deltaDb)
    }

    fun setRubbleAttenuationDb(attenuationDb: Int) {
        simulatorEngine.setRubbleAttenuationDb(attenuationDb)
    }

    fun addCustomSimulatedNode(
        deviceId: String,
        label: String,
        cityCode: Int,
        bloodType: BloodType,
        medicalFlags: Int,
        batteryLevel: Int,
        state: SimulatedNodeState,
        baseRssi: Int,
        baseHopCount: Int,
    ) {
        simulatorEngine.addCustomNode(
            deviceId = deviceId,
            label = label,
            cityCode = cityCode,
            bloodType = bloodType,
            medicalFlags = medicalFlags,
            batteryLevel = batteryLevel,
            state = state,
            baseRssi = baseRssi,
            baseHopCount = baseHopCount,
        )
    }

    fun dropSimulatedNodeBattery(deviceId: String, delta: Int = 15) {
        simulatorEngine.dropNodeBattery(deviceId, delta)
    }

    fun updateSimulatedNodeState(deviceId: String, state: SimulatedNodeState) {
        simulatorEngine.updateNodeState(deviceId, state)
    }

    fun updateSimulatedNodeRssiOffset(deviceId: String, offsetDb: Int) {
        simulatorEngine.updateNodeRssiOffset(deviceId, offsetDb)
    }

    fun removeSimulatedNode(deviceId: String) {
        simulatorEngine.removeNode(deviceId)
    }

    private fun startRescuerWakeUpDirect() {
        val profile = userPrefs.profileFlow.value
        val opCity = userPrefs.getRescuerOperationCityCode()
        val wakeUpPacket = MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_WAKE_UP,
            deviceId = profile.deviceId,
            status = MeshPacket.STATUS_SAFE_RELAY_ONLY,
            batteryLevel = batteryController.getBatteryPercentage(),
            bloodType = profile.bloodType.code,
            hopCount = 0,
            cityCode = opCity,
            medicalFlags = 0,
        )
        meshRouter.updateOwnPacket(wakeUpPacket)
        meshRouter.start()
    }

    private fun pushCurrentVictimPacket(status: Byte) {
        val profile = userPrefs.profileFlow.value
        meshRouter.updateOwnPacket(
            MeshPacket(
                packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
                deviceId = profile.deviceId,
                status = status,
                batteryLevel = batteryController.getBatteryPercentage(),
                bloodType = profile.bloodType.code,
                hopCount = 0,
                cityCode = profile.cityCode,
                medicalFlags = profile.medicalFlags,
            ),
        )
    }

    private fun stopTriageCountdownAndAlarm() {
        countdownJob?.cancel()
        countdownJob = null
        alarmController.stopTriageAlarm()
        _isTriageAlarmMuted.value = false
    }

    private fun resolveInitialVictimPhase(): VictimUiPhase {
        val profile = userPrefs.profileFlow.value
        if (!profile.hasUserSelectedStatus) return VictimUiPhase.STANDBY
        return if (profile.status == MeshPacket.STATUS_TRAPPED_NEED_HELP) {
            VictimUiPhase.TRAPPED_SOS
        } else {
            VictimUiPhase.RELAY_SAFE
        }
    }

    override fun onCleared() {
        stopTriageCountdownAndAlarm()
        alarmController.stopAll()
        simulatorEngine.setAutoTickEnabled(false)
        super.onCleared()
    }

    companion object {
        const val TRIAGE_COUNTDOWN_SECONDS: Int = 30
        const val RESCUER_USERNAME: String = "afad"
        const val RESCUER_PASSWORD: String = "1122"
    }
}
