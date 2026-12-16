package com.afet.mesh.simulator

import com.afet.mesh.model.BloodType
import com.afet.mesh.model.CityCatalog
import com.afet.mesh.model.MedicalCondition
import com.afet.mesh.model.MeshPacket
import com.afet.mesh.router.MeshRouter
import kotlin.math.roundToInt
import kotlin.random.Random
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Simülatördeki bir sanal cihazın saha durumu.
 */
enum class SimulatedNodeState(val label: String) {
    TRAPPED("Enkazda"),
    RELAY_SAFE("Köprü / Güvende"),
    DISCONNECTED("Sinyal Kesildi"),
}

/**
 * Dinamik deprem saha simülatöründe yaşayan sanal cihaz modeli.
 */
data class SimulatedFieldNode(
    val deviceId: String,
    val label: String,
    val cityCode: Int,
    val bloodType: BloodType,
    val medicalFlags: Int,
    val batteryLevel: Float,
    val state: SimulatedNodeState,
    val baseRssi: Int,
    val baseHopCount: Int,
    val rssiOffsetDb: Int = 0,
    val preferredPrimaryBridgeId: String? = null,
    val firstHopRssiToBridge: Int = -68,
) {
    val batteryPercent: Int
        get() = batteryLevel.roundToInt().coerceIn(0, 100)

    val isSelfishMode: Boolean
        get() = batteryPercent < 25
}

/**
 * Saha simülatörünün fiziksel ve zamansal kontrol parametreleri.
 */
data class SimulatorConfig(
    val autoTickEnabled: Boolean = false,
    val speedMultiplier: Int = 1,
    val rescuerWalkDeltaDb: Int = 0,
    val rubbleAttenuationDb: Int = 0,
)

/**
 * Gerçekçi Büyük Deprem Saha Simülatörü:
 * - 14 cihazlık hazır deprem senaryosu + 30+ cihaza kadar dinamik ekleme
 * - Auto-Tick döngüsü (1x / 5x / 10x): ±3 dBm RSSI dalgalanması, gerçekçi pil tüketimi ve < %25 Bencil Mod geçişi
 * - Çevresel fizik: Görevli yürüyüşü (yaklaşma/uzaklaşma) ve enkaz/beton kalınlığı zayıflaması
 * - Gerçekçi Multi-Hop Zincirleri & Köprü Devri (Failover): 20 byte'lık topoloji alanlarını
 *   (`firstHopRelayId`, `firstHopRssi`, `lastHopRelayId`) doldurarak hem `hop 1` hem `hop 2`
 *   zincirleri üretir; bir köprü <%25 Bencil Moda düşerse ona ait kenarı `isStale = true` yapar
 *   ve varsa aynı şehirdeki alternatif köprü üzerinden yeni kenar oluşturur.
 */
class DisasterSimulatorEngine(
    private val meshRouter: MeshRouter,
    private val scope: CoroutineScope,
    private val random: Random = Random.Default,
    private val tickIntervalMs: Long = DEFAULT_TICK_INTERVAL_MS,
) {

    private val lock = Any()
    private val activeRelayBinding = HashMap<String, String>()

    private val _nodes = MutableStateFlow<List<SimulatedFieldNode>>(emptyList())
    val nodes: StateFlow<List<SimulatedFieldNode>> = _nodes.asStateFlow()

    private val _config = MutableStateFlow(SimulatorConfig())
    val config: StateFlow<SimulatorConfig> = _config.asStateFlow()

    private val _tickCount = MutableStateFlow(0)
    val tickCount: StateFlow<Int> = _tickCount.asStateFlow()

    private var autoTickJob: Job? = null

    /**
     * Farklı apartman katlarında sıkışmış kazazedeler, aktif köprü yayaları (biri %29 pille Bencil Mod
     * sınırına yakın) ve komşu şehir yolcularını içeren 14 cihazlık Büyük Deprem Senaryosu başlatır.
     */
    fun loadMajorEarthquakeScenario(operationCityCode: Int) {
        val targetCity = if (operationCityCode in CityCatalog.MIN_PROVINCE_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            operationCityCode
        } else {
            CityCatalog.DEFAULT_CITY_CODE
        }
        val neighbor1 = if (targetCity == 61) 25 else 61 // Trabzon veya Erzurum
        val neighbor2 = if (targetCity == 6) 35 else 6   // Ankara veya İzmir

        val scenario = listOf(
            // Enkaz altındaki 8 kazazede (doğrudan + 1-hop + 2-hop gerçekçi topoloji zincirleri)
            SimulatedFieldNode(
                deviceId = "K912",
                label = "A Blok Zemin Kat",
                cityCode = targetCity,
                bloodType = BloodType.O_NEGATIVE,
                medicalFlags = MedicalCondition.encodeFlags(
                    listOf(MedicalCondition.HEART_VASCULAR, MedicalCondition.REGULAR_MEDS_DIALYSIS),
                ),
                batteryLevel = 11f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -56,
                baseHopCount = 0,
            ),
            SimulatedFieldNode(
                deviceId = "E405",
                label = "A Blok 2. Kat",
                cityCode = targetCity,
                bloodType = BloodType.B_NEGATIVE,
                medicalFlags = MedicalCondition.encodeFlags(
                    listOf(MedicalCondition.ASTHMA_COPD, MedicalCondition.HEARING_SPEECH_IMPAIRMENT),
                ),
                batteryLevel = 19f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -78,
                baseHopCount = 1,
                preferredPrimaryBridgeId = "R771",
                firstHopRssiToBridge = -69,
            ),
            SimulatedFieldNode(
                deviceId = "B308",
                label = "B Blok Bodrum",
                cityCode = targetCity,
                bloodType = BloodType.A_POSITIVE,
                medicalFlags = MedicalCondition.encodeFlags(listOf(MedicalCondition.PREGNANT_INFANT)),
                batteryLevel = 27f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -86,
                baseHopCount = 1,
                preferredPrimaryBridgeId = "R290",
                firstHopRssiToBridge = -74,
            ),
            SimulatedFieldNode(
                deviceId = "E218",
                label = "B Blok 3. Kat",
                cityCode = targetCity,
                bloodType = BloodType.A_NEGATIVE,
                medicalFlags = MedicalCondition.encodeFlags(listOf(MedicalCondition.DIABETES_INSULIN)),
                batteryLevel = 64f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -72,
                baseHopCount = 0,
            ),
            SimulatedFieldNode(
                deviceId = "C104",
                label = "C Blok Asma Kat",
                cityCode = targetCity,
                bloodType = BloodType.AB_NEGATIVE,
                medicalFlags = MedicalCondition.encodeFlags(listOf(MedicalCondition.EPILEPSY)),
                batteryLevel = 42f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -81,
                baseHopCount = 2,
                preferredPrimaryBridgeId = "R290",
                firstHopRssiToBridge = -77,
            ),
            SimulatedFieldNode(
                deviceId = "D512",
                label = "D Blok Çöküntü",
                cityCode = targetCity,
                bloodType = BloodType.O_POSITIVE,
                medicalFlags = MedicalCondition.encodeFlags(listOf(MedicalCondition.PHYSICAL_DISABILITY)),
                batteryLevel = 58f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -90,
                baseHopCount = 2,
                preferredPrimaryBridgeId = "R554",
                firstHopRssiToBridge = -81,
            ),
            SimulatedFieldNode(
                deviceId = "F601",
                label = "E Blok Merdiven",
                cityCode = targetCity,
                bloodType = BloodType.B_POSITIVE,
                medicalFlags = 0,
                batteryLevel = 74f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -63,
                baseHopCount = 0,
            ),
            SimulatedFieldNode(
                deviceId = "G719",
                label = "F Blok Garaj",
                cityCode = targetCity,
                bloodType = BloodType.AB_POSITIVE,
                medicalFlags = MedicalCondition.encodeFlags(listOf(MedicalCondition.ASTHMA_COPD)),
                batteryLevel = 88f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -92,
                baseHopCount = 1,
                preferredPrimaryBridgeId = "R771",
                firstHopRssiToBridge = -83,
            ),
            // 3 Köprü / Yaya cihaz (R290 pille %29'dan başlayıp Auto-Tick ile Bencil Moda düşer)
            SimulatedFieldNode(
                deviceId = "R771",
                label = "Avlu Köprü Gönüllüsü",
                cityCode = targetCity,
                bloodType = BloodType.A_POSITIVE,
                medicalFlags = 0,
                batteryLevel = 82f,
                state = SimulatedNodeState.RELAY_SAFE,
                baseRssi = -61,
                baseHopCount = 0,
            ),
            SimulatedFieldNode(
                deviceId = "R290",
                label = "Sokak Köprü (%29 Sınır)",
                cityCode = targetCity,
                bloodType = BloodType.O_POSITIVE,
                medicalFlags = 0,
                batteryLevel = 29f,
                state = SimulatedNodeState.RELAY_SAFE,
                baseRssi = -66,
                baseHopCount = 0,
            ),
            SimulatedFieldNode(
                deviceId = "R554",
                label = "Park Güvenli Bölge",
                cityCode = targetCity,
                bloodType = BloodType.B_POSITIVE,
                medicalFlags = 0,
                batteryLevel = 91f,
                state = SimulatedNodeState.RELAY_SAFE,
                baseRssi = -70,
                baseHopCount = 1,
                preferredPrimaryBridgeId = "R771",
                firstHopRssiToBridge = -65,
            ),
            // Komşu şehirlerden gelen 3 misafir/yolcu cihazı (şehir filtresi testi için)
            SimulatedFieldNode(
                deviceId = "M101",
                label = "Misafir Yolcu #1",
                cityCode = neighbor1,
                bloodType = BloodType.O_NEGATIVE,
                medicalFlags = MedicalCondition.encodeFlags(listOf(MedicalCondition.HEART_VASCULAR)),
                batteryLevel = 22f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -65,
                baseHopCount = 0,
            ),
            SimulatedFieldNode(
                deviceId = "M202",
                label = "Misafir Yolcu #2",
                cityCode = neighbor2,
                bloodType = BloodType.A_POSITIVE,
                medicalFlags = 0,
                batteryLevel = 67f,
                state = SimulatedNodeState.TRAPPED,
                baseRssi = -77,
                baseHopCount = 1,
                preferredPrimaryBridgeId = "M303",
                firstHopRssiToBridge = -71,
            ),
            SimulatedFieldNode(
                deviceId = "M303",
                label = "Misafir Köprü",
                cityCode = neighbor1,
                bloodType = BloodType.AB_POSITIVE,
                medicalFlags = 0,
                batteryLevel = 76f,
                state = SimulatedNodeState.RELAY_SAFE,
                baseRssi = -68,
                baseHopCount = 0,
            ),
        )

        synchronized(lock) {
            activeRelayBinding.clear()
            meshRouter.clearCache()
            _nodes.value = scenario
            _tickCount.value = 0
        }
        stepSimulationTick(applyDrainAndJitter = false)
    }

    fun addCustomNode(
        deviceId: String,
        label: String,
        cityCode: Int,
        bloodType: BloodType,
        medicalFlags: Int,
        batteryLevel: Int,
        state: SimulatedNodeState,
        baseRssi: Int,
        baseHopCount: Int,
        preferredPrimaryBridgeId: String? = null,
        firstHopRssiToBridge: Int = -68,
    ) {
        val sanitizedId = deviceId.trim()
            .uppercase()
            .filter { it.code in 0x20..0x7E }
            .padEnd(MeshPacket.DEVICE_ID_LENGTH, '0')
            .take(MeshPacket.DEVICE_ID_LENGTH)

        val newNode = SimulatedFieldNode(
            deviceId = sanitizedId,
            label = label.ifBlank { "Sanal Cihaz $sanitizedId" },
            cityCode = cityCode.coerceIn(CityCatalog.NATIONAL_CODE, CityCatalog.MAX_PROVINCE_CODE),
            bloodType = bloodType,
            medicalFlags = medicalFlags and 0xFF,
            batteryLevel = batteryLevel.coerceIn(0, 100).toFloat(),
            state = state,
            baseRssi = baseRssi.coerceIn(-100, -40),
            baseHopCount = baseHopCount.coerceIn(0, MeshPacket.MAX_HOP_COUNT.toInt()),
            preferredPrimaryBridgeId = preferredPrimaryBridgeId,
            firstHopRssiToBridge = firstHopRssiToBridge.coerceIn(
                MeshPacket.MIN_SIGNED_RSSI,
                MeshPacket.MAX_SIGNED_RSSI,
            ),
        )

        synchronized(lock) {
            val current = _nodes.value.filterNot { it.deviceId == sanitizedId }
            _nodes.value = listOf(newNode) + current
        }
        stepSimulationTick(applyDrainAndJitter = false)
    }

    fun updateNodeBattery(deviceId: String, newPercent: Int) {
        synchronized(lock) {
            _nodes.value = _nodes.value.map { node ->
                if (node.deviceId != deviceId) {
                    node
                } else {
                    val clamped = newPercent.coerceIn(0, 100).toFloat()
                    val nextState = if (clamped <= 0f) SimulatedNodeState.DISCONNECTED else node.state
                    node.copy(batteryLevel = clamped, state = nextState)
                }
            }
        }
        stepSimulationTick(applyDrainAndJitter = false)
    }

    fun dropNodeBattery(deviceId: String, deltaPercent: Int = 15) {
        val current = _nodes.value.firstOrNull { it.deviceId == deviceId } ?: return
        updateNodeBattery(deviceId, (current.batteryPercent - deltaPercent).coerceAtLeast(0))
    }

    fun updateNodeState(deviceId: String, newState: SimulatedNodeState) {
        synchronized(lock) {
            _nodes.value = _nodes.value.map { node ->
                if (node.deviceId == deviceId) node.copy(state = newState) else node
            }
        }
        stepSimulationTick(applyDrainAndJitter = false)
    }

    fun updateNodeRssiOffset(deviceId: String, offsetDb: Int) {
        synchronized(lock) {
            _nodes.value = _nodes.value.map { node ->
                if (node.deviceId == deviceId) {
                    node.copy(rssiOffsetDb = offsetDb.coerceIn(-25, 25))
                } else {
                    node
                }
            }
        }
        stepSimulationTick(applyDrainAndJitter = false)
    }

    fun removeNode(deviceId: String) {
        synchronized(lock) {
            activeRelayBinding.remove(deviceId)
            _nodes.value = _nodes.value.filterNot { it.deviceId == deviceId }
        }
        meshRouter.removeDiscoveredNode(deviceId)
    }

    fun clearField() {
        setAutoTickEnabled(false)
        synchronized(lock) {
            activeRelayBinding.clear()
            _nodes.value = emptyList()
            _tickCount.value = 0
        }
        meshRouter.clearCache()
    }

    fun setAutoTickEnabled(enabled: Boolean) {
        _config.value = _config.value.copy(autoTickEnabled = enabled)
        if (enabled) {
            if (autoTickJob?.isActive == true) return
            autoTickJob = scope.launch {
                while (isActive) {
                    delay(tickIntervalMs)
                    if (_nodes.value.isNotEmpty()) {
                        stepSimulationTick(applyDrainAndJitter = true)
                    }
                }
            }
        } else {
            autoTickJob?.cancel()
            autoTickJob = null
        }
    }

    fun setSpeedMultiplier(multiplier: Int) {
        val valid = if (multiplier in listOf(1, 5, 10)) multiplier else 1
        _config.value = _config.value.copy(speedMultiplier = valid)
    }

    fun setRescuerWalkDeltaDb(deltaDb: Int) {
        _config.value = _config.value.copy(rescuerWalkDeltaDb = deltaDb.coerceIn(-20, 20))
        stepSimulationTick(applyDrainAndJitter = false)
    }

    fun setRubbleAttenuationDb(attenuationDb: Int) {
        _config.value = _config.value.copy(rubbleAttenuationDb = attenuationDb.coerceIn(0, 35))
        stepSimulationTick(applyDrainAndJitter = false)
    }

    /**
     * Bir simülasyon adımı çalıştırır: pilleri azaltır, RSSI dalgalanması ve duvar/enkaz
     * zayıflamasını uygular; aktif köprülerin (<%25 Bencil Mod kontrolü dahil) üzerinden
     * 20 byte'lık topoloji alanları (`firstHopRelayId`, `firstHopRssi`, `lastHopRelayId`)
     * doldurulmuş paketleri [MeshRouter]'a besler.
     */
    fun stepSimulationTick(applyDrainAndJitter: Boolean = true) {
        val currentConfig = _config.value
        val updatedNodes: List<SimulatedFieldNode>
        val effectiveRssiMap = HashMap<String, Int>()
        val jitterMap = HashMap<String, Int>()

        synchronized(lock) {
            val sourceNodes = _nodes.value
            if (sourceNodes.isEmpty()) return

            updatedNodes = sourceNodes.map { node ->
                val drained = if (applyDrainAndJitter && node.state != SimulatedNodeState.DISCONNECTED) {
                    val baseRate = if (node.isSelfishMode) 0.25f else 0.65f
                    val nextBat = (node.batteryLevel - baseRate * currentConfig.speedMultiplier).coerceAtLeast(0f)
                    val nextState = if (nextBat <= 0f) SimulatedNodeState.DISCONNECTED else node.state
                    node.copy(batteryLevel = nextBat, state = nextState)
                } else {
                    node
                }
                val jitter = if (applyDrainAndJitter) random.nextInt(-3, 4) else 0
                val rawRssi = drained.baseRssi +
                    drained.rssiOffsetDb +
                    currentConfig.rescuerWalkDeltaDb -
                    currentConfig.rubbleAttenuationDb +
                    jitter
                effectiveRssiMap[drained.deviceId] = rawRssi
                jitterMap[drained.deviceId] = jitter
                drained
            }
            _nodes.value = updatedNodes
            if (applyDrainAndJitter) {
                _tickCount.value = _tickCount.value + 1
            }
        }

        // Aynı şehirde pili >= %25 (Bencil Modda OLMAYAN) ve menzilde aktif köprüleri bul
        val activeBridgesAll = updatedNodes.filter { node ->
            node.state == SimulatedNodeState.RELAY_SAFE &&
                !node.isSelfishMode &&
                (effectiveRssiMap[node.deviceId] ?: -120) >= DIRECT_RANGE_MIN_RSSI
        }
        val activeBridgesById = activeBridgesAll.associateBy { it.deviceId }
        val activeBridgesByCity = activeBridgesAll.groupBy { it.cityCode }

        // Önce köprü düğümleri (hop 0 olanlar) gönderilsin ki son görülme zamanları güncel kalsın
        val orderedEmission = updatedNodes.sortedBy { it.baseHopCount }

        for (node in orderedEmission) {
            if (node.state == SimulatedNodeState.DISCONNECTED || node.batteryPercent <= 0) {
                val previousBridge = synchronized(lock) { activeRelayBinding.remove(node.deviceId) }
                if (previousBridge != null) {
                    meshRouter.markEdgeStale(node.deviceId, previousBridge)
                }
                meshRouter.markNodeStale(node.deviceId)
                continue
            }

            val directRssi = effectiveRssiMap[node.deviceId] ?: -120
            val statusByte = if (node.state == SimulatedNodeState.TRAPPED) {
                MeshPacket.STATUS_TRAPPED_NEED_HELP
            } else {
                MeshPacket.STATUS_SAFE_RELAY_ONLY
            }

            // Doğrudan ulaşabilen hop=0 cihazlar (ve beton zayıflaması doğrudan menzili kesmemişse)
            if (node.baseHopCount == 0 && directRssi >= DIRECT_RANGE_MIN_RSSI) {
                val previousBridge = synchronized(lock) { activeRelayBinding.remove(node.deviceId) }
                if (previousBridge != null) {
                    meshRouter.markEdgeStale(node.deviceId, previousBridge)
                }
                meshRouter.onPacketReceived(
                    packet = MeshPacket(
                        packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
                        deviceId = node.deviceId,
                        status = statusByte,
                        batteryLevel = node.batteryPercent.toByte(),
                        bloodType = node.bloodType.code,
                        hopCount = 0,
                        cityCode = node.cityCode,
                        medicalFlags = node.medicalFlags,
                    ),
                    rssi = directRssi.coerceIn(-100, -40),
                )
                continue
            }

            // Çok sekmeli veya enkaz kalınlığı nedeniyle köprü gerektiren cihazlar
            val sameCityBridges = (activeBridgesByCity[node.cityCode].orEmpty() +
                activeBridgesByCity[CityCatalog.NATIONAL_CODE].orEmpty())
                .distinctBy { it.deviceId }
                .filter { it.deviceId != node.deviceId }

            val preferredBridge = node.preferredPrimaryBridgeId?.let { prefId ->
                val candidate = activeBridgesById[prefId]
                if (candidate != null &&
                    candidate.deviceId != node.deviceId &&
                    (candidate.cityCode == node.cityCode || candidate.cityCode == CityCatalog.NATIONAL_CODE || node.cityCode == CityCatalog.NATIONAL_CODE)
                ) {
                    candidate
                } else {
                    null
                }
            }

            val firstBridge = preferredBridge
                ?: sameCityBridges.maxByOrNull { effectiveRssiMap[it.deviceId] ?: -100 }
                // Misafir şehir yolcusu için aynı şehirde köprü yoksa doğrudan menzilindeki genel köprüyü kullanma şansı (cityCode eşleşmesi yoksa null)

            if (firstBridge != null) {
                val previousBridge = synchronized(lock) {
                    val prev = activeRelayBinding[node.deviceId]
                    activeRelayBinding[node.deviceId] = firstBridge.deviceId
                    prev
                }
                if (previousBridge != null && previousBridge != firstBridge.deviceId) {
                    meshRouter.markEdgeStale(node.deviceId, previousBridge)
                }

                // İstenen sekme >= 2 ve ikinci bir aktif köprü varsa gerçekçi 2-hop zinciri kur
                val secondBridge = if (node.baseHopCount >= 2) {
                    sameCityBridges
                        .filter { it.deviceId != firstBridge.deviceId }
                        .maxByOrNull { effectiveRssiMap[it.deviceId] ?: -100 }
                } else {
                    null
                }

                val lastBridge = secondBridge ?: firstBridge
                val effectiveHop = if (secondBridge != null) {
                    node.baseHopCount.coerceIn(2, MeshPacket.MAX_HOP_COUNT.toInt())
                } else {
                    1
                }
                val firstHopRssi = (node.firstHopRssiToBridge + (jitterMap[node.deviceId] ?: 0))
                    .coerceIn(MeshPacket.MIN_SIGNED_RSSI, MeshPacket.MAX_SIGNED_RSSI)
                val arrivalRssi = ((effectiveRssiMap[lastBridge.deviceId] ?: -70) - 4)
                    .coerceIn(-94, -45)

                meshRouter.onPacketReceived(
                    packet = MeshPacket(
                        packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
                        deviceId = node.deviceId,
                        status = statusByte,
                        batteryLevel = node.batteryPercent.toByte(),
                        bloodType = node.bloodType.code,
                        hopCount = effectiveHop.toByte(),
                        cityCode = node.cityCode,
                        medicalFlags = node.medicalFlags,
                        firstHopRelayId = firstBridge.deviceId,
                        firstHopRssi = firstHopRssi,
                        lastHopRelayId = lastBridge.deviceId,
                    ),
                    rssi = arrivalRssi,
                )
            } else if (directRssi >= DIRECT_RANGE_MIN_RSSI) {
                // Çok sekmeli tanımlı olsa da köprü kalmadıysa ve cihaz yine de doğrudan menzildeyse doğrudan al
                val previousBridge = synchronized(lock) { activeRelayBinding.remove(node.deviceId) }
                if (previousBridge != null) {
                    meshRouter.markEdgeStale(node.deviceId, previousBridge)
                }
                meshRouter.onPacketReceived(
                    packet = MeshPacket(
                        packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
                        deviceId = node.deviceId,
                        status = statusByte,
                        batteryLevel = node.batteryPercent.toByte(),
                        bloodType = node.bloodType.code,
                        hopCount = 0,
                        cityCode = node.cityCode,
                        medicalFlags = node.medicalFlags,
                    ),
                    rssi = directRssi.coerceIn(-100, -40),
                )
            } else {
                // Ne doğrudan menzilde ne de aktif (non-selfish) köprü var -> hem düğüm hem eski köprü kenarı bayatlar
                val previousBridge = synchronized(lock) { activeRelayBinding.remove(node.deviceId) }
                if (previousBridge != null) {
                    meshRouter.markEdgeStale(node.deviceId, previousBridge)
                }
                meshRouter.markNodeStale(node.deviceId)
            }
        }
    }

    companion object {
        const val DEFAULT_TICK_INTERVAL_MS: Long = 2_000L
        const val DIRECT_RANGE_MIN_RSSI: Int = -95
    }
}
