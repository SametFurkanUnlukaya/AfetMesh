package com.afet.mesh.router

import com.afet.mesh.ble.BleEngineState
import com.afet.mesh.ble.BleTransport
import com.afet.mesh.model.BloodType
import com.afet.mesh.model.CityCatalog
import com.afet.mesh.model.MedicalCondition
import com.afet.mesh.model.MeshEdge
import com.afet.mesh.model.MeshPacket
import com.afet.mesh.model.ProximityLabel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class MeshRouterTest {

    private class FakeBleTransport : BleTransport {
        private val _bleState = MutableStateFlow<BleEngineState>(BleEngineState.Idle)
        override val bleState: StateFlow<BleEngineState> = _bleState.asStateFlow()

        val broadcastedPackets = mutableListOf<MeshPacket>()
        var isScanning: Boolean = false
            private set
        var isAdvertising: Boolean = false
            private set
        var scanCallback: ((MeshPacket, Int) -> Unit)? = null
            private set

        override fun enqueueBroadcast(packet: MeshPacket) {
            isAdvertising = true
            broadcastedPackets.add(packet)
        }

        override fun stopAdvertising() {
            isAdvertising = false
        }

        override fun startScanning(onPacketReceived: (packet: MeshPacket, rssi: Int) -> Unit) {
            isScanning = true
            scanCallback = onPacketReceived
        }

        override fun stopScanning() {
            isScanning = false
            scanCallback = null
        }

        override fun updatePowerAndRolePolicy(isLowBatteryMode: Boolean, isRescuerMode: Boolean) = Unit

        override fun shutdown() {
            stopScanning()
            stopAdvertising()
        }
    }

    private fun victimPacket(
        deviceId: String,
        status: Byte = MeshPacket.STATUS_TRAPPED_NEED_HELP,
        battery: Byte = 75,
        bloodType: Byte = BloodType.A_POSITIVE.code,
        hopCount: Byte = 0,
        cityCode: Int = 34,
        medicalFlags: Int = 0,
    ): MeshPacket = MeshPacket(
        packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
        deviceId = deviceId,
        status = status,
        batteryLevel = battery,
        bloodType = bloodType,
        hopCount = hopCount,
        cityCode = cityCode,
        medicalFlags = medicalFlags,
    )

    private fun wakeUpPacket(
        deviceId: String = "RESC",
        hopCount: Byte = 0,
        cityCode: Int = 34,
    ): MeshPacket = MeshPacket(
        packetType = MeshPacket.PACKET_TYPE_WAKE_UP,
        deviceId = deviceId,
        status = MeshPacket.STATUS_SAFE_RELAY_ONLY,
        batteryLevel = 90,
        bloodType = BloodType.O_POSITIVE.code,
        hopCount = hopCount,
        cityCode = cityCode,
    )

    @Test
    fun `ignores own deviceId packet when received over BLE`() = runTest {
        val fakeBle = FakeBleTransport()
        val nowMs = 1_000L
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { nowMs },
        )

        val ownAirPacket = victimPacket(deviceId = "SELF", hopCount = 1)
        assertFalse(router.shouldRelay(ownAirPacket))

        router.onPacketReceived(ownAirPacket, rssi = -55)

        assertTrue(router.discoveredNodes.value.isEmpty())
        assertEquals(0, router.relayPoolSize.value)
        assertTrue(router.buildActiveBroadcastCycle().isEmpty())
    }

    @Test
    fun `blocks relay when hopCount is 8 or more while updating discoveredNodes`() = runTest {
        val fakeBle = FakeBleTransport()
        val nowMs = 5_000L
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { nowMs },
        )

        val hop7 = victimPacket(deviceId = "V007", hopCount = 7)
        val hop8 = victimPacket(deviceId = "V008", hopCount = 8)

        assertTrue(router.shouldRelay(hop7))
        assertFalse(router.shouldRelay(hop8))
        assertEquals(8.toByte(), router.prepareRelayPacket(hop7)?.hopCount)
        assertNull(router.prepareRelayPacket(hop8))

        router.onPacketReceived(hop7, rssi = -68)
        router.onPacketReceived(hop8, rssi = -62)

        assertEquals(2, router.discoveredNodes.value.size)
        assertEquals(1, router.relayPoolSize.value)
        val relayedIds = router.buildActiveBroadcastCycle().map { it.deviceId }
        assertEquals(listOf("V007"), relayedIds)
    }

    @Test
    fun `deduplication cache blocks duplicates within 12s, allows after TTL, and allows status escalation`() = runTest {
        val fakeBle = FakeBleTransport()
        var nowMs = 10_000L
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { nowMs },
            maxCacheSize = 2,
        )

        val safePacket = victimPacket(
            deviceId = "V001",
            status = MeshPacket.STATUS_SAFE_RELAY_ONLY,
            hopCount = 0,
        )
        router.onPacketReceived(safePacket, rssi = -70)
        assertEquals(1, router.relayPoolSize.value)

        nowMs += 5_000L
        assertFalse(router.shouldRelay(safePacket))

        val trappedEscalation = safePacket.copy(status = MeshPacket.STATUS_TRAPPED_NEED_HELP)
        assertTrue(router.shouldRelay(trappedEscalation))
        router.onPacketReceived(trappedEscalation, rssi = -68)
        assertEquals(
            MeshPacket.STATUS_TRAPPED_NEED_HELP,
            router.buildActiveBroadcastCycle().first().status,
        )

        nowMs += 11_000L
        assertFalse(router.shouldRelay(trappedEscalation))

        nowMs += 1_000L
        assertTrue(router.shouldRelay(trappedEscalation))

        router.onPacketReceived(victimPacket("V002"), rssi = -72)
        router.onPacketReceived(victimPacket("V003"), rssi = -74)
        assertTrue(router.shouldRelay(trappedEscalation))
    }

    @Test
    fun `round robin TDM rotates own packet and 5 trapped victims every 2500ms`() = runTest {
        val fakeBle = FakeBleTransport()
        var nowMs = 1_000L
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { nowMs },
        )

        fun advanceVirtual(ms: Long) {
            nowMs += ms
            advanceTimeBy(ms)
            runCurrent()
        }

        val own = victimPacket(deviceId = "SELF", status = MeshPacket.STATUS_SAFE_RELAY_ONLY, hopCount = 0)
        router.updateOwnPacket(own)

        val victimIds = listOf("V001", "V002", "V003", "V004", "V005")
        victimIds.forEachIndexed { idx, id ->
            router.onPacketReceived(
                victimPacket(deviceId = id, status = MeshPacket.STATUS_TRAPPED_NEED_HELP, hopCount = 0),
                rssi = -60 - idx,
            )
        }

        val expectedCycleIds = listOf("SELF", "V001", "V002", "V003", "V004", "V005")
        assertEquals(expectedCycleIds, router.buildActiveBroadcastCycle().map { it.deviceId })

        router.start()
        runCurrent()

        repeat(5) {
            advanceVirtual(MeshRouter.DEFAULT_RELAY_SLOT_MS)
        }

        assertEquals(expectedCycleIds, fakeBle.broadcastedPackets.map { it.deviceId })
        val relayedPackets = fakeBle.broadcastedPackets.drop(1)
        assertTrue(relayedPackets.all { it.hopCount == 1.toByte() })
    }

    @Test
    fun `prioritizes TRAPPED packets ahead of SAFE relay packets`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { 1_000L },
        )

        router.onPacketReceived(
            victimPacket("SAFE", status = MeshPacket.STATUS_SAFE_RELAY_ONLY, hopCount = 0),
            rssi = -55,
        )
        router.onPacketReceived(
            victimPacket("HELP", status = MeshPacket.STATUS_TRAPPED_NEED_HELP, hopCount = 2),
            rssi = -80,
        )

        val cycle = router.buildActiveBroadcastCycle()
        assertEquals(listOf("HELP", "SAFE"), cycle.map { it.deviceId })
    }

    @Test
    fun `selfish mode restricts broadcast cycle to own packet only`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { 1_000L },
        )

        val own = victimPacket("SELF", status = MeshPacket.STATUS_TRAPPED_NEED_HELP)
        router.updateOwnPacket(own)
        router.onPacketReceived(victimPacket("V001"), rssi = -65)
        router.onPacketReceived(victimPacket("V002"), rssi = -68)

        assertEquals(3, router.buildActiveBroadcastCycle().size)

        router.setSelfishMode(true)
        assertEquals(listOf("SELF"), router.buildActiveBroadcastCycle().map { it.deviceId })

        router.setSelfishMode(false)
        assertEquals(3, router.buildActiveBroadcastCycle().size)
    }

    @Test
    fun `WAKE_UP packet activates emergency mode, emits event, and enters broadcast cycle`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { 2_000L },
        )

        val emittedEvents = mutableListOf<MeshPacket>()
        val collectJob = backgroundScope.launch {
            router.wakeUpEvents.collect { emittedEvents.add(it) }
        }
        runCurrent()

        router.updateOwnPacket(victimPacket("SELF", status = MeshPacket.STATUS_SAFE_RELAY_ONLY))
        router.onPacketReceived(wakeUpPacket(deviceId = "AFAD", hopCount = 1, cityCode = 34), rssi = -60)
        runCurrent()

        assertTrue(router.isEmergencyMode.value)
        assertEquals(1, emittedEvents.size)
        assertEquals("AFAD", emittedEvents.first().deviceId)

        val cycle = router.buildActiveBroadcastCycle()
        assertEquals(2, cycle.size)
        assertTrue(cycle.first().isWakeUp)
        assertEquals(2.toByte(), cycle.first().hopCount)
        assertTrue(router.discoveredNodes.value.isEmpty())

        collectJob.cancel()
    }

    @Test
    fun `discoveredNodes calculates distance, sorts trapped first, and marks stale after 30s`() = runTest {
        val fakeBle = FakeBleTransport()
        var nowMs = 10_000L
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { nowMs },
        )

        router.onPacketReceived(
            victimPacket("FAR1", status = MeshPacket.STATUS_SAFE_RELAY_ONLY),
            rssi = -90,
        )
        router.onPacketReceived(
            victimPacket("NEAR", status = MeshPacket.STATUS_TRAPPED_NEED_HELP),
            rssi = -58,
        )
        router.onPacketReceived(
            victimPacket("MID1", status = MeshPacket.STATUS_TRAPPED_NEED_HELP),
            rssi = -74,
        )

        val initialNodes = router.discoveredNodes.value
        assertEquals(listOf("NEAR", "MID1", "FAR1"), initialNodes.map { it.deviceId })
        assertEquals(ProximityLabel.NEAR, initialNodes[0].proximityLabel)
        assertEquals(ProximityLabel.MEDIUM, initialNodes[1].proximityLabel)
        assertEquals(ProximityLabel.FAR, initialNodes[2].proximityLabel)
        assertTrue(initialNodes[0].estimatedDistanceMeters < initialNodes[2].estimatedDistanceMeters)
        assertFalse(initialNodes.any { it.isStale })

        nowMs += 20_000L
        router.onPacketReceived(
            victimPacket("NEAR", status = MeshPacket.STATUS_TRAPPED_NEED_HELP),
            rssi = -56,
        )

        nowMs += 10_000L
        router.refreshStaleNodes()

        val after30s = router.discoveredNodes.value
        val nearNode = after30s.firstOrNull { it.deviceId == "NEAR" }
        val midNode = after30s.firstOrNull { it.deviceId == "MID1" }
        val farNode = after30s.firstOrNull { it.deviceId == "FAR1" }

        assertNotNull(nearNode)
        assertNotNull(midNode)
        assertNotNull(farNode)
        assertFalse(nearNode!!.isStale)
        assertTrue(midNode!!.isStale)
        assertTrue(farNode!!.isStale)
        assertEquals("NEAR", after30s.first().deviceId)
    }

    @Test
    fun `victim geofence ignores foreign city WAKE_UP and VICTIM_DATA but accepts national 0`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 }, // İstanbul
            clockMs = { 5_000L },
        )

        val events = mutableListOf<MeshPacket>()
        val collectJob = backgroundScope.launch {
            router.wakeUpEvents.collect { events.add(it) }
        }
        runCurrent()

        // Komşu il (61 Trabzon) -> yoksayılmalı (ne alarm ne relay)
        router.onPacketReceived(wakeUpPacket(deviceId = "TRB1", cityCode = 61), rssi = -55)
        router.onPacketReceived(victimPacket(deviceId = "V610", cityCode = 61), rssi = -60)
        runCurrent()

        assertFalse(router.isEmergencyMode.value)
        assertTrue(events.isEmpty())
        assertEquals(0, router.relayPoolSize.value)
        assertEquals(2, router.filteredOutCityPacketCount.value)

        // Ulusal Mod (cityCode = 0) -> kabul edilmeli
        router.onPacketReceived(wakeUpPacket(deviceId = "NAT0", cityCode = CityCatalog.NATIONAL_CODE), rssi = -55)
        runCurrent()

        assertTrue(router.isEmergencyMode.value)
        assertEquals(1, events.size)
        collectJob.cancel()
    }

    @Test
    fun `rescuer geofence filters foreign cities by default and reveals guest badge when enabled`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { 5_000L },
        )
        router.setRescuerRole(true)
        router.setOperationCityCode(34) // İstanbul operasyonu

        router.onPacketReceived(victimPacket("IST1", cityCode = 34), rssi = -62)
        router.onPacketReceived(victimPacket("ANK1", cityCode = 6), rssi = -58)

        // Varsayılan: sadece 34 görünür, 06 filtrelenir
        assertEquals(listOf("IST1"), router.discoveredNodes.value.map { it.deviceId })
        assertEquals(1, router.filteredOutCityPacketCount.value)

        // Ulusal Filtre açıldığında misafir şehir de görünür
        router.setIncludeGuestCities(true)
        val allNodes = router.discoveredNodes.value
        assertEquals(2, allNodes.size)
        val guestNode = allNodes.first { it.deviceId == "ANK1" }
        assertTrue(guestNode.isGuestFor(34))
        assertFalse(allNodes.first { it.deviceId == "IST1" }.isGuestFor(34))
    }

    @Test
    fun `smart triage prioritizes critical battery and critical medical condition tags`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { 5_000L },
        )

        // Normal pil, hastalık yok, güçlü sinyal
        router.onPacketReceived(
            victimPacket("NORM", battery = 80, medicalFlags = 0),
            rssi = -52,
        )
        // Normal pil ama Astım + Kalp hastalığı var -> NORM'dan üstte olmalı
        router.onPacketReceived(
            victimPacket(
                "MEDI",
                battery = 70,
                medicalFlags = MedicalCondition.encodeFlags(
                    listOf(MedicalCondition.ASTHMA_COPD, MedicalCondition.HEART_VASCULAR),
                ),
            ),
            rssi = -75,
        )
        // Kritik pil (%15 < %25) -> en üstte olmalı
        router.onPacketReceived(
            victimPacket("CRIT", battery = 15, medicalFlags = 0),
            rssi = -85,
        )

        assertEquals(listOf("CRIT", "MEDI", "NORM"), router.discoveredNodes.value.map { it.deviceId })
    }

    @Test
    fun `topology extracts edges for hop 0, hop 1, and hop 2 packets`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { 1_000L },
        )

        // hop 0 -> (SELF, A001) @ -58
        router.onPacketReceived(victimPacket("A001", hopCount = 0), rssi = -58, nowMs = 1_000L)

        // hop 1 -> (SELF, R111) @ -62 ve (R111, B002) @ -71
        router.onPacketReceived(
            victimPacket("B002", hopCount = 1).copy(
                firstHopRelayId = "R111",
                firstHopRssi = -71,
                lastHopRelayId = "R111",
            ),
            rssi = -62,
            nowMs = 2_000L,
        )

        // hop 2 -> (SELF, R222) @ -65 ve (R111, C003) @ -79
        router.onPacketReceived(
            victimPacket("C003", hopCount = 2).copy(
                firstHopRelayId = "R111",
                firstHopRssi = -79,
                lastHopRelayId = "R222",
            ),
            rssi = -65,
            nowMs = 3_000L,
        )

        val edgesByKey = router.meshEdges.value.associateBy { it.edgeKey }
        assertEquals(5, edgesByKey.size)
        assertEquals(-58.0, edgesByKey[MeshEdge.keyOf("SELF", "A001")]!!.smoothedRssi, 0.01)
        assertEquals(-62.0, edgesByKey[MeshEdge.keyOf("SELF", "R111")]!!.smoothedRssi, 0.01)
        assertEquals(-71.0, edgesByKey[MeshEdge.keyOf("R111", "B002")]!!.smoothedRssi, 0.01)
        assertEquals(-65.0, edgesByKey[MeshEdge.keyOf("SELF", "R222")]!!.smoothedRssi, 0.01)
        assertEquals(-79.0, edgesByKey[MeshEdge.keyOf("R111", "C003")]!!.smoothedRssi, 0.01)
    }

    @Test
    fun `records triangle mesh edges even when relay is suppressed by 12s dedup cache`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { 5_000L },
        )

        // A cihazı önce B üzerinden (hop 1) gelsin -> relay havuzuna girer, dedup kaydedilir
        val viaB = victimPacket("AAAA", hopCount = 1).copy(
            firstHopRelayId = "BBBB",
            firstHopRssi = -66,
            lastHopRelayId = "BBBB",
        )
        router.onPacketReceived(viaB, rssi = -60, nowMs = 5_000L)
        assertEquals(1, router.relayPoolSize.value)

        // 2 saniye sonra aynı A paketi bu kez D üzerinden (hop 1) gelsin -> dedup relay'i engeller,
        // FAKAT üçgen bağlantıyı kanıtlayan (AAAA, DDDD) ve (SELF, DDDD) kenarları eklenmelidir!
        val viaD = victimPacket("AAAA", hopCount = 1).copy(
            firstHopRelayId = "DDDD",
            firstHopRssi = -74,
            lastHopRelayId = "DDDD",
        )
        assertFalse(router.shouldRelay(viaD))
        router.onPacketReceived(viaD, rssi = -68, nowMs = 7_000L)

        val keys = router.meshEdges.value.map { it.edgeKey }.toSet()
        assertTrue(keys.contains(MeshEdge.keyOf("AAAA", "BBBB")))
        assertTrue(keys.contains(MeshEdge.keyOf("SELF", "BBBB")))
        assertTrue(keys.contains(MeshEdge.keyOf("AAAA", "DDDD")))
        assertTrue(keys.contains(MeshEdge.keyOf("SELF", "DDDD")))
    }

    @Test
    fun `EMA smoothing updates edge RSSI with 0_7 old and 0_3 new weights`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { 1_000L },
        )

        val packet = victimPacket("V001", hopCount = 0)
        router.onPacketReceived(packet, rssi = -60, nowMs = 1_000L)
        router.onPacketReceived(packet, rssi = -80, nowMs = 2_000L)

        // -60 * 0.7 + (-80) * 0.3 = -42 - 24 = -66.0
        val edge = router.meshEdges.value.first { it.edgeKey == MeshEdge.keyOf("SELF", "V001") }
        assertEquals(-66.0, edge.smoothedRssi, 0.001)
    }

    @Test
    fun `edges become stale at 30s and are expired at 90s`() = runTest {
        val fakeBle = FakeBleTransport()
        var nowMs = 10_000L
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { nowMs },
        )

        router.onPacketReceived(victimPacket("V001", hopCount = 0), rssi = -62, nowMs = nowMs)
        assertFalse(router.meshEdges.value.first().isStale)

        // 30 saniye sonra kenar hemen silinmez, isStale = true olur
        nowMs += 30_000L
        router.refreshStaleNodes()
        assertEquals(1, router.meshEdges.value.size)
        assertTrue(router.meshEdges.value.first().isStale)

        // 90 saniye sonunda tamamen temizlenir
        nowMs += 60_000L
        router.refreshStaleNodes()
        assertTrue(router.meshEdges.value.isEmpty())
    }

    @Test
    fun `relayed packet in TDM preserves hop topology via nextHop`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "REL2" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { 1_000L },
        )

        router.onPacketReceived(victimPacket("V001", hopCount = 0), rssi = -63, nowMs = 1_000L)
        router.start()
        runCurrent()

        val broadcasted = fakeBle.broadcastedPackets.first()
        assertEquals(1.toByte(), broadcasted.hopCount)
        assertEquals("REL2", broadcasted.firstHopRelayId)
        assertEquals(-63, broadcasted.firstHopRssi)
        assertEquals("REL2", broadcasted.lastHopRelayId)
    }

    @Test
    fun `suppressActiveWakeUpWave blocks repeated events while still relaying and resets after 45s quiet`() = runTest {
        val fakeBle = FakeBleTransport()
        var nowMs = 10_000L
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { nowMs },
        )

        val emittedEvents = mutableListOf<MeshPacket>()
        val collectJob = backgroundScope.launch {
            router.wakeUpEvents.collect { emittedEvents.add(it) }
        }
        runCurrent()

        router.onPacketReceived(wakeUpPacket(deviceId = "AFAD", cityCode = 34), rssi = -55, nowMs = nowMs)
        runCurrent()
        assertEquals(1, emittedEvents.size)

        // Kullanıcı seçim yaptı -> aktif WAKE_UP dalgasını bastır
        router.suppressActiveWakeUpWave(nowMs)

        // 15 sn sonra devam eden WAKE_UP yeni event üretmemeli ama relay döngüsünde kalmalı
        nowMs += 15_000L
        router.onPacketReceived(wakeUpPacket(deviceId = "AFAD", cityCode = 34), rssi = -55, nowMs = nowMs)
        runCurrent()
        assertEquals(1, emittedEvents.size)
        assertTrue(router.buildActiveBroadcastCycle().any { it.isWakeUp })

        // 45 sn sessizlik sonrası yeni bir operasyon dalgası tekrar tetiklenmeli
        nowMs += MeshRouter.DEFAULT_WAKE_UP_WAVE_QUIET_MS
        router.onPacketReceived(wakeUpPacket(deviceId = "AFAD", cityCode = 34), rssi = -55, nowMs = nowMs)
        runCurrent()
        assertEquals(2, emittedEvents.size)

        // Demo tetikleyicisi bastırmayı hemen sıfırlamalı
        router.suppressActiveWakeUpWave(nowMs)
        router.simulateIncomingWakeUp(senderId = "AFAD", cityCode = 34)
        runCurrent()
        assertEquals(3, emittedEvents.size)

        collectJob.cancel()
    }

    @Test
    fun `rescuer ignores WAKE_UP packets from another rescuer`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "RES1" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { 1_000L },
        )
        router.setRescuerRole(true)
        router.setOperationCityCode(34)

        val emittedEvents = mutableListOf<MeshPacket>()
        val collectJob = backgroundScope.launch {
            router.wakeUpEvents.collect { emittedEvents.add(it) }
        }
        runCurrent()

        router.onPacketReceived(wakeUpPacket(deviceId = "RES2", cityCode = 34), rssi = -50)
        runCurrent()

        assertFalse(router.isEmergencyMode.value)
        assertTrue(emittedEvents.isEmpty())
        assertTrue(router.buildActiveBroadcastCycle().isEmpty())

        collectJob.cancel()
    }

    @Test
    fun `trapped to safe relay transition sends SILENCED feedback and suppresses ongoing WAKE_UP`() = runTest {
        val fakeBle = FakeBleTransport()
        var nowMs = 5_000L
        val router = MeshRouter(
            localDeviceIdProvider = { "V001" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { nowMs },
        )

        val wakeEvents = mutableListOf<MeshPacket>()
        val collectJob = backgroundScope.launch {
            router.wakeUpEvents.collect { wakeEvents.add(it) }
        }
        router.start()
        runCurrent()

        // TRAPPED_SOS -> RELAY_SAFE geçişi simülasyonu
        router.sendBeepSilenced(rescuerDeviceId = "AFAD", sessionSeq = 7, cityCode = 34, batteryLevel = 68)
        router.suppressActiveWakeUpWave(nowMs)
        router.updateOwnPacket(
            victimPacket(deviceId = "V001", status = MeshPacket.STATUS_SAFE_RELAY_ONLY, cityCode = 34),
        )
        runCurrent()

        assertTrue(
            fakeBle.broadcastedPackets.any {
                it.isBeepSilenced && it.targetDeviceId == "AFAD" && it.beepSessionSeq == 7
            },
        )

        // Devam eden WAKE_UP paketi tekrar triyaj açmamalı
        nowMs += 15_000L
        router.onPacketReceived(wakeUpPacket(deviceId = "AFAD", cityCode = 34), rssi = -55, nowMs = nowMs)
        runCurrent()
        assertTrue(wakeEvents.isEmpty())

        collectJob.cancel()
    }

    @Test
    fun `STANDBY mode scans passively without broadcasting until user selects RELAY_SAFE`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "V001" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { 1_000L },
        )

        // STANDBY: ownPacket = null -> tarama açık, yayın yok
        router.updateOwnPacket(null)
        router.start()
        runCurrent()
        assertTrue(fakeBle.isScanning)
        assertFalse(fakeBle.isAdvertising)
        assertTrue(fakeBle.broadcastedPackets.isEmpty())

        // Kullanıcı "GÜVENDEYİM" seçince RELAY_SAFE yayını başlar
        router.updateOwnPacket(
            victimPacket(deviceId = "V001", status = MeshPacket.STATUS_SAFE_RELAY_ONLY, cityCode = 34),
        )
        runCurrent()
        assertTrue(fakeBle.isAdvertising)
        assertEquals("V001", fakeBle.broadcastedPackets.last().deviceId)

        // Tekrar STANDBY (ownPacket = null) yapılınca yayın durur
        router.updateOwnPacket(null)
        runCurrent()
        assertFalse(fakeBle.isAdvertising)
    }

    @Test
    fun `new wakeUpWaveSeq wakes victim immediately without waiting 45s or 12s dedup`() = runTest {
        val fakeBle = FakeBleTransport()
        var nowMs = 10_000L
        val router = MeshRouter(
            localDeviceIdProvider = { "V001" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { nowMs },
        )

        val wakeEvents = mutableListOf<MeshPacket>()
        val collectJob = backgroundScope.launch {
            router.wakeUpEvents.collect { wakeEvents.add(it) }
        }
        runCurrent()

        // Dalga 1 gelir -> uyanır
        val wave1 = MeshPacket.wakeUp("AFAD", cityCode = 34, batteryLevel = 90, waveSeq = 1)
        router.onPacketReceived(wave1, rssi = -55, nowMs = nowMs)
        runCurrent()
        assertEquals(1, wakeEvents.size)

        // Kullanıcı yanıt verdi -> yalnızca dalga 1 bastırıldı
        router.suppressActiveWakeUpWave(nowMs)

        // 3 sn sonra aynı dalga 1 tekrar gelirse bastırılmalı
        nowMs += 3_000L
        router.onPacketReceived(wave1, rssi = -55, nowMs = nowMs)
        runCurrent()
        assertEquals(1, wakeEvents.size)

        // 2 sn sonra (toplam sadece 5 sn) görevli yeni tarama başlattı (waveSeq = 2) -> anında uyanmalı!
        nowMs += 2_000L
        val wave2 = MeshPacket.wakeUp("AFAD", cityCode = 34, batteryLevel = 90, waveSeq = 2)
        router.onPacketReceived(wave2, rssi = -55, nowMs = nowMs)
        runCurrent()
        assertEquals(2, wakeEvents.size)
        assertEquals(2, wakeEvents.last().wakeUpWaveSeq)

        collectJob.cancel()
    }
}
