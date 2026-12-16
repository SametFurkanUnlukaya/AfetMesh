package com.afet.mesh

import android.content.Context
import com.afet.mesh.ble.BleEngine
import com.afet.mesh.power.AndroidCityLocationResolver
import com.afet.mesh.power.BatteryController
import com.afet.mesh.power.CityChangeDetector
import com.afet.mesh.power.EmergencyAlarmController
import com.afet.mesh.power.UserPrefs
import com.afet.mesh.router.MeshRouter
import com.afet.mesh.simulator.DisasterSimulatorEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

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

    fun initialize(context: Context) {
        if (initialized) return
        synchronized(lock) {
            if (initialized) return
            val appContext = context.applicationContext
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
            initialized = true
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
