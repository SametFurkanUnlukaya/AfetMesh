package com.afet.mesh.simulator

import com.afet.mesh.ble.BleEngineState
import com.afet.mesh.ble.BleTransport
import com.afet.mesh.model.BloodType
import com.afet.mesh.model.MedicalCondition
import com.afet.mesh.model.MeshEdge
import com.afet.mesh.model.MeshPacket
import com.afet.mesh.router.MeshRouter
import kotlin.random.Random
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DisasterSimulatorEngineTest {

    private class NoOpBleTransport : BleTransport {
        private val _bleState = MutableStateFlow<BleEngineState>(BleEngineState.Idle)
        override val bleState: StateFlow<BleEngineState> = _bleState.asStateFlow()
        override fun enqueueBroadcast(packet: MeshPacket) = Unit
        override fun stopAdvertising() = Unit
        override fun startScanning(onPacketReceived: (MeshPacket, Int) -> Unit) = Unit
        override fun stopScanning() = Unit
        override fun updatePowerAndRolePolicy(isLowBatteryMode: Boolean, isRescuerMode: Boolean) = Unit
        override fun shutdown() = Unit
    }

    @Test
    fun `major earthquake scenario populates 14 nodes and supports custom additions`() = runTest {
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = NoOpBleTransport(),
            scope = backgroundScope,
            clockMs = { 10_000L },
        )
        router.setRescuerRole(true)
        router.setOperationCityCode(34)

        val simulator = DisasterSimulatorEngine(
            meshRouter = router,
            scope = backgroundScope,
            random = Random(42),
        )

        simulator.loadMajorEarthquakeScenario(operationCityCode = 34)
        assertEquals(14, simulator.nodes.value.size)

        // 14 cihazın 11'i 34 İstanbul, 3'ü komşu il misafiri
        assertEquals(11, router.discoveredNodes.value.size)
        assertEquals(3, router.filteredOutCityPacketCount.value)

        // Ulusal filtre açılınca 14 cihazın tamamı görünmeli
        router.setIncludeGuestCities(true)
        assertEquals(14, router.discoveredNodes.value.size)

        // Dinamik olarak özel cihaz eklenebilmeli
        simulator.addCustomNode(
            deviceId = "X777",
            label = "Test Özel Düğüm",
            cityCode = 34,
            bloodType = BloodType.AB_POSITIVE,
            medicalFlags = MedicalCondition.EPILEPSY.bitMask,
            batteryLevel = 9,
            state = SimulatedNodeState.TRAPPED,
            baseRssi = -55,
            baseHopCount = 0,
        )
        assertEquals(15, simulator.nodes.value.size)
        assertEquals(15, router.discoveredNodes.value.size)
    }

    @Test
    fun `heavy concrete attenuation falls back to active bridge and drops when bridge enters selfish mode`() = runTest {
        val router = MeshRouter(
            localDeviceIdProvider = { "SELF" },
            bleTransport = NoOpBleTransport(),
            scope = backgroundScope,
            clockMs = { 10_000L },
        )
        router.setRescuerRole(true)
        router.setOperationCityCode(25) // Erzurum

        val simulator = DisasterSimulatorEngine(
            meshRouter = router,
            scope = backgroundScope,
            random = Random(7),
        )

        // Doğrudan -84 dBm olan kazazede (beton 20 dB artınca -104 dBm < -95 dBm doğrudan menzil dışı)
        simulator.addCustomNode(
            deviceId = "T251",
            label = "Derin Enkaz",
            cityCode = 25,
            bloodType = BloodType.A_POSITIVE,
            medicalFlags = MedicalCondition.ASTHMA_COPD.bitMask,
            batteryLevel = 60,
            state = SimulatedNodeState.TRAPPED,
            baseRssi = -84,
            baseHopCount = 0,
        )
        // Yakında aktif köprü (-60 dBm, beton 20 dB artınca -80 dBm >= -95 dBm hâlâ menzilde, pil %28)
        simulator.addCustomNode(
            deviceId = "B250",
            label = "Köprü Yaya",
            cityCode = 25,
            bloodType = BloodType.O_POSITIVE,
            medicalFlags = 0,
            batteryLevel = 28,
            state = SimulatedNodeState.RELAY_SAFE,
            baseRssi = -60,
            baseHopCount = 0,
        )

        // Enkaz/Beton kalınlığını 20 dB'ye çıkar: T251 doğrudan menzilden çıkar ama B250 üzerinden hopCount=1 olarak görünür!
        simulator.setRubbleAttenuationDb(20)
        val viaBridge = router.discoveredNodes.value.first { it.deviceId == "T251" }
        assertFalse(viaBridge.isStale)
        assertEquals(1, viaBridge.hopCount)

        // Köprünün pilini %15 düşür -> %13 (<%25 Bencil Mod!). Artık köprü aktarım yapamaz ve T251 menzilden düşer (stale)
        simulator.dropNodeBattery("B250", deltaPercent = 15)
        val afterSelfishBridge = router.discoveredNodes.value.first { it.deviceId == "T251" }
        assertTrue(afterSelfishBridge.isStale)
        val staleEdge = router.meshEdges.value.first { it.edgeKey == MeshEdge.keyOf("B250", "T251") }
        assertTrue(staleEdge.isStale)
    }

    @Test
    fun `major earthquake scenario generates multi-hop topology edges`() = runTest {
        val router = MeshRouter(
            localDeviceIdProvider = { "RESC" },
            bleTransport = NoOpBleTransport(),
            scope = backgroundScope,
            clockMs = { 10_000L },
        )
        router.setRescuerRole(true)
        router.setOperationCityCode(34)

        val simulator = DisasterSimulatorEngine(
            meshRouter = router,
            scope = backgroundScope,
            random = Random(42),
        )

        simulator.loadMajorEarthquakeScenario(operationCityCode = 34)
        val edges = router.meshEdges.value
        assertTrue(edges.isNotEmpty())
        assertTrue(edges.any { it.edgeKey == MeshEdge.keyOf("B308", "R290") && !it.isStale })
        assertTrue(edges.any { it.edgeKey == MeshEdge.keyOf("E405", "R771") && !it.isStale })
    }

    @Test
    fun `bridge entering selfish mode marks old edge stale and fails over to alternative bridge`() = runTest {
        val router = MeshRouter(
            localDeviceIdProvider = { "RESC" },
            bleTransport = NoOpBleTransport(),
            scope = backgroundScope,
            clockMs = { 10_000L },
        )
        router.setRescuerRole(true)
        router.setOperationCityCode(34)

        val simulator = DisasterSimulatorEngine(
            meshRouter = router,
            scope = backgroundScope,
            random = Random(11),
        )

        simulator.addCustomNode(
            deviceId = "B250",
            label = "Birincil Köprü",
            cityCode = 34,
            bloodType = BloodType.O_POSITIVE,
            medicalFlags = 0,
            batteryLevel = 28,
            state = SimulatedNodeState.RELAY_SAFE,
            baseRssi = -62,
            baseHopCount = 0,
        )
        simulator.addCustomNode(
            deviceId = "B251",
            label = "Alternatif Köprü",
            cityCode = 34,
            bloodType = BloodType.A_POSITIVE,
            medicalFlags = 0,
            batteryLevel = 80,
            state = SimulatedNodeState.RELAY_SAFE,
            baseRssi = -68,
            baseHopCount = 0,
        )
        simulator.addCustomNode(
            deviceId = "T251",
            label = "Enkaz Altı Kazazede",
            cityCode = 34,
            bloodType = BloodType.AB_NEGATIVE,
            medicalFlags = MedicalCondition.HEART_VASCULAR.bitMask,
            batteryLevel = 55,
            state = SimulatedNodeState.TRAPPED,
            baseRssi = -88,
            baseHopCount = 1,
            preferredPrimaryBridgeId = "B250",
            firstHopRssiToBridge = -71,
        )

        // İlk durumda T251 -> B250 üzerinden aktif kenar oluşmalı
        val initialEdge = router.meshEdges.value.first { it.edgeKey == MeshEdge.keyOf("B250", "T251") }
        assertFalse(initialEdge.isStale)

        // B250 pilini %15 düşür -> %13 (<%25 Bencil Mod): B250-T251 kenarı bayatlar, B251-T251 devralır!
        simulator.dropNodeBattery("B250", deltaPercent = 15)

        val edgesByKey = router.meshEdges.value.associateBy { it.edgeKey }
        assertTrue(edgesByKey[MeshEdge.keyOf("B250", "T251")]!!.isStale)
        val failoverEdge = edgesByKey[MeshEdge.keyOf("B251", "T251")]
        assertTrue(failoverEdge != null && !failoverEdge.isStale)
    }
}
