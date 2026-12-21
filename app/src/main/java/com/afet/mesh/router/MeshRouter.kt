package com.afet.mesh.router

import com.afet.mesh.ble.BleTransport
import com.afet.mesh.model.BloodType
import com.afet.mesh.model.CityCatalog
import com.afet.mesh.model.DiscoveredNode
import com.afet.mesh.model.MeshEdge
import com.afet.mesh.model.MeshPacket
import com.afet.mesh.model.RssiDistanceEstimator
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Görevli cihazından bu cihaza ulaşan uzaktan düdük komutu.
 *
 * @property rescuerDeviceId Komutu gönderen görevlinin cihaz ID'si
 * @property start `true` = düdüğü başlat / süresini uzat, `false` = durdur
 */
data class RemoteBeepCommand(
    val rescuerDeviceId: String,
    val start: Boolean,
)

/**
 * Çok sekmeli (multi-hop) BLE Mesh yönlendirme, yayın fırtınası engelleme,
 * şehir izolasyonu (Geofenced Mesh), gerçek zamanlı işbirlikçi topoloji (graph) çıkarımı,
 * zaman bölmeli çoklama (TDM Round-Robin) ve akıllı triyaj listesi yöneticisi.
 */
class MeshRouter(
    private val localDeviceIdProvider: () -> String,
    private val bleTransport: BleTransport,
    private val scope: CoroutineScope,
    private val localCityCodeProvider: () -> Int = { CityCatalog.NATIONAL_CODE },
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val deduplicationTtlMs: Long = DEFAULT_DEDUP_TTL_MS,
    private val relaySlotDurationMs: Long = DEFAULT_RELAY_SLOT_MS,
    private val staleThresholdMs: Long = DEFAULT_STALE_THRESHOLD_MS,
    private val edgeExpireThresholdMs: Long = DEFAULT_EDGE_EXPIRE_THRESHOLD_MS,
    private val wakeUpRelayDurationMs: Long = DEFAULT_WAKE_UP_RELAY_MS,
    private val maxRelayHopCount: Int = MAX_RELAY_HOP_COUNT,
    private val maxCacheSize: Int = DEFAULT_MAX_CACHE_SIZE,
) {

    private data class DedupEntry(
        val timestampMs: Long,
        val packetType: Byte,
        val status: Byte,
        val hopCount: Byte,
    )

    private data class RelaySlotEntry(
        val packet: MeshPacket,
        val updatedAtMs: Long,
    )

    private data class WakeUpRelayEntry(
        val packet: MeshPacket,
        val expiresAtMs: Long,
    )

    /** Uzaktan düdük (BEEP_REQUEST) yayın girdisi. `expiresAtMs = null` ise görevli durdurana kadar sürer. */
    private data class BeepBroadcastEntry(
        val packet: MeshPacket,
        val createdAtMs: Long,
        val expiresAtMs: Long,
    )

    private val lock = Any()

    // Edge Case 4: deviceId bazlı zaman damgalı LRU önbelleği
    private val dedupCache = object : LinkedHashMap<String, DedupEntry>(maxCacheSize, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, DedupEntry>?): Boolean {
            return size > maxCacheSize
        }
    }

    // BEEP_REQUEST aktarımı için (görevli>hedef:komut) bazlı kısa süreli tekrar önbelleği
    private val beepDedupCache = object : LinkedHashMap<String, Long>(64, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean {
            return size > 64
        }
    }

    // Görevlinin kendi gönderdiği düdük istekleri (hedef ID -> paket)
    private val ownBeepRequests = LinkedHashMap<String, BeepBroadcastEntry>()

    // Köprü cihazların başkaları adına aktardığı düdük istekleri (hedef ID -> paket)
    private val beepRelays = LinkedHashMap<String, BeepBroadcastEntry>()
    private var beepSlotToggle: Boolean = false
    private var beepCursor: Int = 0

    private val discoveredMap = LinkedHashMap<String, DiscoveredNode>()
    private val edgeMap = LinkedHashMap<String, MeshEdge>()
    private val relayPool = LinkedHashMap<String, RelaySlotEntry>()

    private var ownPacket: MeshPacket? = null
    private var activeWakeUpRelay: WakeUpRelayEntry? = null
    private var isSelfishMode: Boolean = false
    private var isRescuerRole: Boolean = false
    private var roundRobinCursor: Int = 0
    private var isStarted: Boolean = false
    private var tdmLoopJob: Job? = null

    private val _discoveredNodes = MutableStateFlow<List<DiscoveredNode>>(emptyList())
    val discoveredNodes: StateFlow<List<DiscoveredNode>> = _discoveredNodes.asStateFlow()

    private val _meshEdges = MutableStateFlow<List<MeshEdge>>(emptyList())
    val meshEdges: StateFlow<List<MeshEdge>> = _meshEdges.asStateFlow()

    private val _isEmergencyMode = MutableStateFlow(false)
    val isEmergencyMode: StateFlow<Boolean> = _isEmergencyMode.asStateFlow()

    private val _wakeUpEvents = MutableSharedFlow<MeshPacket>(extraBufferCapacity = 16)
    val wakeUpEvents: SharedFlow<MeshPacket> = _wakeUpEvents.asSharedFlow()

    private val _beepEvents = MutableSharedFlow<RemoteBeepCommand>(extraBufferCapacity = 16)

    /** Bu cihazı hedefleyen uzaktan düdük komutları (kazazede tarafı). */
    val beepEvents: SharedFlow<RemoteBeepCommand> = _beepEvents.asSharedFlow()

    private val _activeBeepTargets = MutableStateFlow<Set<String>>(emptySet())

    /** Görevlinin şu an düdük çalmasını istediği hedef cihaz ID'leri (görevli tarafı). */
    val activeBeepTargets: StateFlow<Set<String>> = _activeBeepTargets.asStateFlow()

    private val _activeBroadcastPacket = MutableStateFlow<MeshPacket?>(null)
    val activeBroadcastPacket: StateFlow<MeshPacket?> = _activeBroadcastPacket.asStateFlow()

    private val _relayPoolSize = MutableStateFlow(0)
    val relayPoolSize: StateFlow<Int> = _relayPoolSize.asStateFlow()

    private val _relayedPacketCount = MutableStateFlow(0)
    val relayedPacketCount: StateFlow<Int> = _relayedPacketCount.asStateFlow()

    private val _operationCityCode = MutableStateFlow(CityCatalog.NATIONAL_CODE)
    val operationCityCode: StateFlow<Int> = _operationCityCode.asStateFlow()

    private val _includeGuestCities = MutableStateFlow(false)
    val includeGuestCities: StateFlow<Boolean> = _includeGuestCities.asStateFlow()

    private val _filteredOutCityPacketCount = MutableStateFlow(0)
    val filteredOutCityPacketCount: StateFlow<Int> = _filteredOutCityPacketCount.asStateFlow()

    fun start() {
        synchronized(lock) {
            if (isStarted) return
            isStarted = true
        }
        bleTransport.startScanning { packet, rssi ->
            onPacketReceived(packet, rssi)
        }
        tdmLoopJob = scope.launch {
            advanceBroadcastSlot()
            while (isActive) {
                delay(relaySlotDurationMs)
                advanceBroadcastSlot()
            }
        }
    }

    fun stop() {
        synchronized(lock) {
            if (!isStarted) return
            isStarted = false
        }
        tdmLoopJob?.cancel()
        tdmLoopJob = null
        synchronized(lock) {
            ownBeepRequests.clear()
            beepRelays.clear()
            publishActiveBeepTargetsLocked()
        }
        bleTransport.stopScanning()
        bleTransport.stopAdvertising()
        _activeBroadcastPacket.value = null
    }

    fun updateOwnPacket(packet: MeshPacket?) {
        val shouldBroadcastImmediately = synchronized(lock) {
            ownPacket = packet
            isStarted && (_activeBroadcastPacket.value == null || relayPool.isEmpty() && activeWakeUpRelay == null)
        }
        if (shouldBroadcastImmediately) {
            advanceBroadcastSlot()
        }
    }

    fun setSelfishMode(enabled: Boolean) {
        val changed = synchronized(lock) {
            if (isSelfishMode == enabled) return@synchronized false
            isSelfishMode = enabled
            if (enabled) {
                roundRobinCursor = 0
            }
            true
        }
        if (changed && isStarted) {
            advanceBroadcastSlot()
        }
    }

    fun setRescuerRole(isRescuer: Boolean) {
        synchronized(lock) {
            if (isRescuerRole == isRescuer) return
            isRescuerRole = isRescuer
            publishDiscoveredNodesLocked()
            publishMeshEdgesLocked()
        }
    }

    fun setOperationCityCode(cityCode: Int) {
        require(cityCode in CityCatalog.NATIONAL_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            "Operasyon şehri 0..81 aralığında olmalıdır: $cityCode"
        }
        synchronized(lock) {
            _operationCityCode.value = cityCode
            publishDiscoveredNodesLocked()
            publishMeshEdgesLocked()
        }
    }

    fun setIncludeGuestCities(include: Boolean) {
        synchronized(lock) {
            _includeGuestCities.value = include
            publishDiscoveredNodesLocked()
            publishMeshEdgesLocked()
        }
    }

    /**
     * BLE taramasından veya saha simülatöründen gelen bir [MeshPacket] ve RSSI ölçümünü işler.
     *
     * Önemli Topoloji Kuralı:
     * - Fiziksel radyo bağlantısını kanıtlayan kenar kayıtları (`recordTopologyEdgesLocked`),
     *   12 saniyelik `dedupCache` relay kontrolünden ÖNCE güncellenir; böylece üçgen/mesh
     *   çevrimlerindeki alternatif köprü bağlantıları asla kaybolmaz.
     */
    fun onPacketReceived(
        packet: MeshPacket,
        rssi: Int,
        nowMs: Long = clockMs(),
    ) {
        val localId = localDeviceIdProvider()
        if (packet.deviceId == localId) return

        var wakeUpToEmit: MeshPacket? = null
        var beepToEmit: RemoteBeepCommand? = null
        var needImmediateBroadcast = false

        synchronized(lock) {
            val localCity = localCityCodeProvider()
            val opCity = _operationCityCode.value

            if (!isRescuerRole) {
                val cityMismatch = packet.cityCode != CityCatalog.NATIONAL_CODE &&
                    localCity != CityCatalog.NATIONAL_CODE &&
                    packet.cityCode != localCity
                if (cityMismatch) {
                    _filteredOutCityPacketCount.value = _filteredOutCityPacketCount.value + 1
                    return
                }
            } else {
                val rescuerCityMismatch = opCity != CityCatalog.NATIONAL_CODE &&
                    packet.cityCode != CityCatalog.NATIONAL_CODE &&
                    packet.cityCode != opCity
                if (rescuerCityMismatch) {
                    _filteredOutCityPacketCount.value = _filteredOutCityPacketCount.value + 1
                }
            }

            // Uzaktan düdük isteği: topoloji/triyaj listesine girmez, yalnızca hedefe iletilir
            if (packet.isBeepRequest) {
                if (isRescuerRole) return
                val target = packet.targetDeviceId ?: return
                if (target == localId) {
                    // Hedef bu cihaz: her alımda komutu ilet (start tekrarları süreyi uzatır)
                    beepToEmit = RemoteBeepCommand(
                        rescuerDeviceId = packet.deviceId,
                        start = packet.isBeepStart,
                    )
                } else if (!isSelfishMode && packet.hopCount < maxRelayHopCount) {
                    val dedupKey = "${packet.deviceId}>$target:${packet.status}"
                    val lastSeen = beepDedupCache[dedupKey]
                    if (lastSeen == null || nowMs - lastSeen >= BEEP_DEDUP_TTL_MS) {
                        beepDedupCache[dedupKey] = nowMs
                        prepareRelayPacket(packet, rssi)?.let { relayed ->
                            beepRelays[target] = BeepBroadcastEntry(
                                packet = relayed,
                                createdAtMs = nowMs,
                                expiresAtMs = nowMs + BEEP_RELAY_DURATION_MS,
                            )
                            if (isStarted && _activeBroadcastPacket.value == null) {
                                needImmediateBroadcast = true
                            }
                        }
                    }
                }
                return@synchronized
            }

            // Kritik Edge-Case: Dedup kontrolünden ÖNCE fiziksel radyo kenarlarını graf içine kaydet
            recordTopologyEdgesLocked(
                localDeviceId = localId,
                packet = packet,
                measuredRssi = rssi,
                nowMs = nowMs,
            )

            if (packet.isVictimData) {
                updateDiscoveredNodeLocked(packet, rssi, nowMs)
            }

            val wakeUpMatchesRescuerCity = !isRescuerRole ||
                opCity == CityCatalog.NATIONAL_CODE ||
                packet.cityCode == CityCatalog.NATIONAL_CODE ||
                packet.cityCode == opCity

            if (packet.isWakeUp && wakeUpMatchesRescuerCity) {
                _isEmergencyMode.value = true
            }

            if (shouldRelayLocked(packet, nowMs)) {
                recordDedupLocked(packet, nowMs)
                val relayed = prepareRelayPacket(packet, rssi)
                if (packet.isWakeUp) {
                    if (wakeUpMatchesRescuerCity) {
                        wakeUpToEmit = packet
                    }
                    if (relayed != null && !isSelfishMode && wakeUpMatchesRescuerCity) {
                        activeWakeUpRelay = WakeUpRelayEntry(
                            packet = relayed,
                            expiresAtMs = nowMs + wakeUpRelayDurationMs,
                        )
                        if (isStarted && _activeBroadcastPacket.value == null) {
                            needImmediateBroadcast = true
                        }
                    }
                } else if (relayed != null && !isSelfishMode) {
                    relayPool[packet.deviceId] = RelaySlotEntry(
                        packet = relayed,
                        updatedAtMs = nowMs,
                    )
                    _relayPoolSize.value = relayPool.size
                    if (isStarted && _activeBroadcastPacket.value == null) {
                        needImmediateBroadcast = true
                    }
                }
            }
        }

        wakeUpToEmit?.let { event ->
            _wakeUpEvents.tryEmit(event)
        }
        beepToEmit?.let { command ->
            _beepEvents.tryEmit(command)
        }
        if (needImmediateBroadcast) {
            advanceBroadcastSlot()
        }
    }

    /**
     * Görevli: seçilen [packet] (BEEP_REQUEST) komutunu yayın döngüsüne koyar.
     * Başlatma komutu görevli durdurana kadar (en fazla [BEEP_SESSION_MAX_MS]) tekrar yayınlanır;
     * durdurma komutu ise [BEEP_STOP_BROADCAST_MS] boyunca yayınlanıp kendiliğinden düşer.
     */
    fun sendBeepRequest(packet: MeshPacket) {
        require(packet.isBeepRequest) { "sendBeepRequest yalnızca BEEP_REQUEST paketi kabul eder." }
        val target = requireNotNull(packet.targetDeviceId)
        val shouldBroadcastNow = synchronized(lock) {
            val now = clockMs()
            ownBeepRequests[target] = BeepBroadcastEntry(
                packet = packet,
                createdAtMs = now,
                expiresAtMs = now + if (packet.isBeepStart) BEEP_SESSION_MAX_MS else BEEP_STOP_BROADCAST_MS,
            )
            publishActiveBeepTargetsLocked()
            beepSlotToggle = false
            isStarted
        }
        if (shouldBroadcastNow) {
            advanceBroadcastSlot()
        }
    }

    /**
     * Tek cihazlı demo: görevliden bu cihaza gelmiş gibi uzaktan düdük komutu enjekte eder.
     */
    fun simulateIncomingBeepRequest(start: Boolean, rescuerId: String = "AFAD") {
        onPacketReceived(
            packet = MeshPacket.beepRequest(
                rescuerDeviceId = rescuerId,
                targetDeviceId = localDeviceIdProvider(),
                start = start,
                cityCode = localCityCodeProvider(),
                batteryLevel = 90,
            ),
            rssi = -60,
        )
    }

    fun shouldRelay(packet: MeshPacket): Boolean = synchronized(lock) {
        shouldRelayLocked(packet, clockMs())
    }

    fun prepareRelayPacket(
        packet: MeshPacket,
        measuredRssi: Int = DEFAULT_RELAY_RSSI,
    ): MeshPacket? {
        if (packet.hopCount >= maxRelayHopCount) return null
        return packet.nextHop(
            relayDeviceId = localDeviceIdProvider(),
            measuredRssi = measuredRssi,
        )
    }

    fun buildActiveBroadcastCycle(): List<MeshPacket> = synchronized(lock) {
        buildActiveBroadcastCycleLocked(clockMs())
    }

    fun refreshStaleNodes() {
        synchronized(lock) {
            val now = clockMs()
            refreshStaleNodesLocked(now)
            refreshStaleEdgesLocked(now)
        }
    }

    /**
     * Simülasyonda bir cihazın bağlantısı kesildiğinde düğümü ve ona bağlı kenarları
     * anında bayat (`isStale = true`) duruma alır.
     */
    fun markNodeStale(deviceId: String) {
        synchronized(lock) {
            val existing = discoveredMap[deviceId]
            if (existing != null && !existing.isStale) {
                discoveredMap[deviceId] = existing.copy(isStale = true)
                publishDiscoveredNodesLocked()
            }
            var edgeChanged = false
            for ((key, edge) in edgeMap) {
                if ((edge.nodeA == deviceId || edge.nodeB == deviceId) && !edge.isStale) {
                    edgeMap[key] = edge.copy(isStale = true)
                    edgeChanged = true
                }
            }
            if (edgeChanged) {
                publishMeshEdgesLocked()
            }
            if (relayPool.remove(deviceId) != null) {
                _relayPoolSize.value = relayPool.size
            }
        }
    }

    /**
     * İki düğüm arasındaki kenarı anında bayat (`isStale = true`) olarak işaretler (ör. köprü Bencil Moda geçince).
     */
    fun markEdgeStale(id1: String, id2: String) {
        synchronized(lock) {
            val key = MeshEdge.keyOf(id1, id2)
            val existing = edgeMap[key] ?: return
            if (!existing.isStale) {
                edgeMap[key] = existing.copy(isStale = true)
                publishMeshEdgesLocked()
            }
        }
    }

    fun removeDiscoveredNode(deviceId: String) {
        synchronized(lock) {
            val removedNode = discoveredMap.remove(deviceId)
            dedupCache.remove(deviceId)
            if (relayPool.remove(deviceId) != null) {
                _relayPoolSize.value = relayPool.size
            }
            val edgeIterator = edgeMap.entries.iterator()
            var edgeRemoved = false
            while (edgeIterator.hasNext()) {
                val edge = edgeIterator.next().value
                if (edge.nodeA == deviceId || edge.nodeB == deviceId) {
                    edgeIterator.remove()
                    edgeRemoved = true
                }
            }
            if (removedNode != null) {
                publishDiscoveredNodesLocked()
            }
            if (edgeRemoved) {
                publishMeshEdgesLocked()
            }
        }
    }

    fun clearCache() {
        synchronized(lock) {
            dedupCache.clear()
            discoveredMap.clear()
            edgeMap.clear()
            relayPool.clear()
            ownBeepRequests.clear()
            beepRelays.clear()
            beepDedupCache.clear()
            publishActiveBeepTargetsLocked()
            activeWakeUpRelay = null
            roundRobinCursor = 0
            _discoveredNodes.value = emptyList()
            _meshEdges.value = emptyList()
            _relayPoolSize.value = 0
            _relayedPacketCount.value = 0
            _filteredOutCityPacketCount.value = 0
            _isEmergencyMode.value = false
        }
    }

    /**
     * Tek cihazlı demo için belirtilen `cityCode` ile sahte bir `WAKE_UP` paketi enjekte eder.
     */
    fun simulateIncomingWakeUp(
        senderId: String = "AFAD",
        cityCode: Int = localCityCodeProvider(),
    ) {
        synchronized(lock) {
            dedupCache.remove(senderId)
        }
        onPacketReceived(
            packet = MeshPacket(
                packetType = MeshPacket.PACKET_TYPE_WAKE_UP,
                deviceId = senderId,
                status = MeshPacket.STATUS_SAFE_RELAY_ONLY,
                batteryLevel = 95,
                bloodType = BloodType.O_POSITIVE.code,
                hopCount = 0,
                cityCode = cityCode,
                medicalFlags = 0,
            ),
            rssi = -52,
        )
    }

    private fun recordTopologyEdgesLocked(
        localDeviceId: String,
        packet: MeshPacket,
        measuredRssi: Int,
        nowMs: Long,
    ) {
        when (packet.hopCount.toInt()) {
            0 -> {
                upsertEdgeLocked(localDeviceId, packet.deviceId, measuredRssi, nowMs)
            }
            1 -> {
                upsertEdgeLocked(localDeviceId, packet.lastHopRelayId, measuredRssi, nowMs)
                upsertEdgeLocked(packet.lastHopRelayId, packet.deviceId, packet.firstHopRssi, nowMs)
            }
            else -> {
                upsertEdgeLocked(localDeviceId, packet.lastHopRelayId, measuredRssi, nowMs)
                upsertEdgeLocked(packet.firstHopRelayId, packet.deviceId, packet.firstHopRssi, nowMs)
            }
        }
    }

    private fun upsertEdgeLocked(
        id1: String,
        id2: String,
        measuredRssi: Int,
        nowMs: Long,
    ) {
        if (id1 == id2) return
        if (id1 == MeshPacket.NO_RELAY_ID || id2 == MeshPacket.NO_RELAY_ID) return
        if (measuredRssi >= 0) return

        val key = MeshEdge.keyOf(id1, id2)
        val existing = edgeMap[key]
        val smoothedRssi = if (existing != null) {
            existing.smoothedRssi * EMA_OLD_WEIGHT + measuredRssi.toDouble() * EMA_NEW_WEIGHT
        } else {
            measuredRssi.toDouble()
        }

        edgeMap[key] = MeshEdge.create(
            id1 = id1,
            id2 = id2,
            smoothedRssi = smoothedRssi,
            lastSeenTimestamp = nowMs,
            isStale = false,
        )
        publishMeshEdgesLocked()
    }

    private fun shouldRelayLocked(packet: MeshPacket, now: Long): Boolean {
        if (packet.deviceId == localDeviceIdProvider()) return false
        if (packet.hopCount >= maxRelayHopCount) return false

        val effectiveCity = if (isRescuerRole) _operationCityCode.value else localCityCodeProvider()
        if (packet.cityCode != CityCatalog.NATIONAL_CODE &&
            effectiveCity != CityCatalog.NATIONAL_CODE &&
            packet.cityCode != effectiveCity
        ) {
            return false
        }

        val existing = dedupCache[packet.deviceId] ?: return true
        val elapsed = now - existing.timestampMs
        if (elapsed >= deduplicationTtlMs) {
            return true
        }

        if (packet.packetType != existing.packetType) return true
        if (packet.status > existing.status) return true

        return false
    }

    private fun recordDedupLocked(packet: MeshPacket, now: Long) {
        dedupCache[packet.deviceId] = DedupEntry(
            timestampMs = now,
            packetType = packet.packetType,
            status = packet.status,
            hopCount = packet.hopCount,
        )
    }

    private fun updateDiscoveredNodeLocked(packet: MeshPacket, rssi: Int, now: Long) {
        val previous = discoveredMap[packet.deviceId]
        val node = DiscoveredNode(
            deviceId = packet.deviceId,
            packet = packet,
            rssi = rssi,
            estimatedDistanceMeters = RssiDistanceEstimator.estimateDistanceMeters(rssi),
            proximityLabel = RssiDistanceEstimator.classifyProximity(rssi),
            lastSeenTimestampMs = now,
            firstSeenTimestampMs = previous?.firstSeenTimestampMs ?: now,
            isStale = false,
        )
        discoveredMap[packet.deviceId] = node
        publishDiscoveredNodesLocked()
    }

    private fun refreshStaleNodesLocked(now: Long) {
        if (discoveredMap.isEmpty()) return
        var anyChanged = false
        for ((id, node) in discoveredMap) {
            val shouldBeStale = (now - node.lastSeenTimestampMs) >= staleThresholdMs
            if (node.isStale != shouldBeStale) {
                discoveredMap[id] = node.copy(isStale = shouldBeStale)
                anyChanged = true
            }
        }
        if (anyChanged) {
            publishDiscoveredNodesLocked()
        }
    }

    private fun refreshStaleEdgesLocked(now: Long) {
        if (edgeMap.isEmpty()) return
        var anyChanged = false
        val iterator = edgeMap.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next()
            val edge = entry.value
            val age = now - edge.lastSeenTimestamp
            if (age >= edgeExpireThresholdMs) {
                iterator.remove()
                anyChanged = true
            } else {
                val shouldBeStale = age >= staleThresholdMs
                if (edge.isStale != shouldBeStale) {
                    entry.setValue(edge.copy(isStale = shouldBeStale))
                    anyChanged = true
                }
            }
        }
        if (anyChanged) {
            publishMeshEdgesLocked()
        }
    }

    private fun isNodeVisibleToRescuerLocked(node: DiscoveredNode): Boolean {
        val opCity = _operationCityCode.value
        val showGuests = _includeGuestCities.value
        return !isRescuerRole ||
            opCity == CityCatalog.NATIONAL_CODE ||
            showGuests ||
            node.cityCode == CityCatalog.NATIONAL_CODE ||
            node.cityCode == opCity
    }

    private fun isEndpointVisibleLocked(nodeId: String): Boolean {
        val discovered = discoveredMap[nodeId] ?: return true
        return isNodeVisibleToRescuerLocked(discovered)
    }

    private fun publishDiscoveredNodesLocked() {
        _discoveredNodes.value = discoveredMap.values
            .filter { node -> isNodeVisibleToRescuerLocked(node) }
            .sortedWith(
                compareBy<DiscoveredNode> { it.isStale }
                    .thenByDescending { it.isTrapped }
                    .thenByDescending { it.triageUrgencyScore }
                    .thenByDescending { it.rssi }
                    .thenByDescending { it.lastSeenTimestampMs },
            )
    }

    private fun publishMeshEdgesLocked() {
        _meshEdges.value = edgeMap.values
            .filter { edge -> isEndpointVisibleLocked(edge.nodeA) && isEndpointVisibleLocked(edge.nodeB) }
            .sortedWith(
                compareBy<MeshEdge> { it.isStale }
                    .thenByDescending { it.smoothedRssi },
            )
    }

    private fun publishActiveBeepTargetsLocked() {
        _activeBeepTargets.value = ownBeepRequests.values
            .filter { it.packet.isBeepStart }
            .mapNotNullTo(LinkedHashSet()) { it.packet.targetDeviceId }
    }

    private fun pruneExpiredBeepsLocked(now: Long) {
        val ownRemoved = ownBeepRequests.values.removeAll { now >= it.expiresAtMs }
        if (ownRemoved) {
            publishActiveBeepTargetsLocked()
        }
        beepRelays.values.removeAll { now >= it.expiresAtMs }
    }

    private fun buildBeepCycleLocked(now: Long): List<MeshPacket> {
        pruneExpiredBeepsLocked(now)
        if (ownBeepRequests.isEmpty() && beepRelays.isEmpty()) return emptyList()
        val list = ArrayList<MeshPacket>(ownBeepRequests.size + beepRelays.size)
        ownBeepRequests.values.forEach { list.add(it.packet) }
        if (!isSelfishMode) {
            beepRelays.values.forEach { list.add(it.packet) }
        }
        return list
    }

    private fun pruneExpiredRelaysLocked(now: Long) {
        val wakeUp = activeWakeUpRelay
        if (wakeUp != null && now >= wakeUp.expiresAtMs) {
            activeWakeUpRelay = null
        }

        val iterator = relayPool.entries.iterator()
        var removed = false
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if ((now - entry.updatedAtMs) >= staleThresholdMs) {
                iterator.remove()
                removed = true
            }
        }
        if (removed) {
            _relayPoolSize.value = relayPool.size
        }
    }

    private fun buildActiveBroadcastCycleLocked(now: Long): List<MeshPacket> {
        pruneExpiredRelaysLocked(now)

        if (isSelfishMode) {
            return listOfNotNull(ownPacket)
        }

        val cycle = ArrayList<MeshPacket>(2 + relayPool.size)
        activeWakeUpRelay?.let { cycle.add(it.packet) }
        ownPacket?.let { cycle.add(it) }

        val sortedRelays = relayPool.values.sortedWith(
            compareByDescending<RelaySlotEntry> { it.packet.isTrapped }
                .thenBy { it.packet.hopCount.toInt() }
                .thenByDescending { it.updatedAtMs },
        )
        for (relay in sortedRelays) {
            cycle.add(relay.packet)
        }
        return cycle
    }

    private fun advanceBroadcastSlot() {
        val selectedPacket: MeshPacket? = synchronized(lock) {
            val now = clockMs()
            refreshStaleNodesLocked(now)
            refreshStaleEdgesLocked(now)
            val cycle = buildActiveBroadcastCycleLocked(now)
            val beepCycle = buildBeepCycleLocked(now)
            // Aktif düdük isteği varsa slotların yarısı düdük paketlerine ayrılır,
            // böylece kalabalık relay kuyruğunda bile hedefe hızlı ulaşır.
            val useBeepSlot = beepCycle.isNotEmpty() && (cycle.isEmpty() || !beepSlotToggle)
            beepSlotToggle = !beepSlotToggle
            if (useBeepSlot) {
                val beepIndex = beepCursor % beepCycle.size
                beepCursor = (beepIndex + 1) % beepCycle.size
                beepCycle[beepIndex]
            } else if (cycle.isEmpty()) {
                roundRobinCursor = 0
                null
            } else {
                val index = roundRobinCursor % cycle.size
                roundRobinCursor = (index + 1) % cycle.size
                cycle[index]
            }
        }

        _activeBroadcastPacket.value = selectedPacket
        if (selectedPacket != null) {
            if (selectedPacket.deviceId != localDeviceIdProvider()) {
                _relayedPacketCount.value = _relayedPacketCount.value + 1
            }
            bleTransport.enqueueBroadcast(selectedPacket)
        } else {
            bleTransport.stopAdvertising()
        }
    }

    companion object {
        const val DEFAULT_DEDUP_TTL_MS: Long = 12_000L
        const val DEFAULT_RELAY_SLOT_MS: Long = 2_500L
        const val DEFAULT_STALE_THRESHOLD_MS: Long = 30_000L
        const val DEFAULT_EDGE_EXPIRE_THRESHOLD_MS: Long = 90_000L
        const val DEFAULT_WAKE_UP_RELAY_MS: Long = 60_000L
        const val MAX_RELAY_HOP_COUNT: Int = 8

        /** Görevlinin başlattığı bir düdük oturumunun üst sınırı (durdurulmazsa). */
        const val BEEP_SESSION_MAX_MS: Long = 120_000L

        /** Durdurma komutunun ağda yayınlanma süresi. */
        const val BEEP_STOP_BROADCAST_MS: Long = 10_000L

        /** Köprülerin başkası adına düdük isteği aktarma süresi. */
        const val BEEP_RELAY_DURATION_MS: Long = 15_000L

        /** Aynı düdük komutunun köprüde tekrar aktarılmadan önce beklenen süre. */
        const val BEEP_DEDUP_TTL_MS: Long = 4_000L
        const val DEFAULT_MAX_CACHE_SIZE: Int = 128

        private const val EMA_OLD_WEIGHT: Double = 0.7
        private const val EMA_NEW_WEIGHT: Double = 0.3
        private const val DEFAULT_RELAY_RSSI: Int = -70
    }
}
