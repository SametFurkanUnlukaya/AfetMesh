package com.afet.mesh.router

import com.afet.mesh.ble.BleEngineState
import com.afet.mesh.ble.BleTransport
import com.afet.mesh.model.MeshPacket
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Görevli → seçili kazazede uzaktan düdük (BEEP_REQUEST) akışının testleri.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class RemoteBeepTest {

    private class FakeBleTransport : BleTransport {
        private val _bleState = MutableStateFlow<BleEngineState>(BleEngineState.Idle)
        override val bleState: StateFlow<BleEngineState> = _bleState.asStateFlow()
        val broadcastedPackets = mutableListOf<MeshPacket>()

        override fun enqueueBroadcast(packet: MeshPacket) {
            broadcastedPackets.add(packet)
        }

        override fun stopAdvertising() = Unit
        override fun startScanning(onPacketReceived: (packet: MeshPacket, rssi: Int) -> Unit) = Unit
        override fun stopScanning() = Unit
        override fun updatePowerAndRolePolicy(isLowBatteryMode: Boolean, isRescuerMode: Boolean) = Unit
        override fun shutdown() = Unit
    }

    private fun beep(target: String, start: Boolean = true, cityCode: Int = 34) =
        MeshPacket.beepRequest(
            rescuerDeviceId = "RESC",
            targetDeviceId = target,
            start = start,
            cityCode = cityCode,
            batteryLevel = 80,
        )

    @Test
    fun `beep packet encodes target and survives multi-hop relays`() {
        val packet = beep("K912")
        val decoded = MeshPacket.fromByteArray(packet.toByteArray())
        assertEquals(packet, decoded)
        assertEquals("K912", decoded.targetDeviceId)
        assertTrue(decoded.isBeepStart)

        val hop2 = decoded.nextHop("R290", -77)!!.nextHop("R771", -68)!!
        assertEquals("K912", hop2.targetDeviceId)
        assertEquals(2, hop2.hopCount.toInt())
        assertEquals("R771", hop2.lastHopRelayId)
        assertEquals(hop2, MeshPacket.fromByteArray(hop2.toByteArray()))
    }

    @Test
    fun `rescuer broadcasts beep immediately and publishes active targets`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "RESC" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { 1_000L },
        )
        router.setRescuerRole(true)
        router.setOperationCityCode(34)
        router.start()

        router.sendBeepRequest(beep("K912", start = true))
        assertEquals(setOf("K912"), router.activeBeepTargets.value)
        assertTrue(fakeBle.broadcastedPackets.last().isBeepStart)

        router.sendBeepRequest(beep("K912", start = false))
        assertTrue(router.activeBeepTargets.value.isEmpty())
        val last = fakeBle.broadcastedPackets.last()
        assertTrue(last.isBeepRequest && !last.isBeepStart)
    }

    @Test
    fun `target victim emits beep command and does not relay or map it`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "K912" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { 1_000L },
        )
        val events = mutableListOf<RemoteBeepCommand>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            router.beepEvents.collect { events.add(it) }
        }
        router.start()
        fakeBle.broadcastedPackets.clear()

        router.onPacketReceived(beep("K912").nextHop("R290", -70)!!, rssi = -60)

        assertEquals(listOf(RemoteBeepCommand(rescuerDeviceId = "RESC", start = true)), events)
        assertFalse(fakeBle.broadcastedPackets.any { it.isBeepRequest })
        assertTrue(router.discoveredNodes.value.isEmpty())
        assertTrue(router.meshEdges.value.isEmpty())
    }

    @Test
    fun `victim in another city ignores beep request`() = runTest {
        val router = MeshRouter(
            localDeviceIdProvider = { "K912" },
            bleTransport = FakeBleTransport(),
            scope = backgroundScope,
            localCityCodeProvider = { 61 },
            clockMs = { 1_000L },
        )
        val events = mutableListOf<RemoteBeepCommand>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            router.beepEvents.collect { events.add(it) }
        }
        router.onPacketReceived(beep("K912", cityCode = 34), rssi = -60)
        assertTrue(events.isEmpty())
    }

    @Test
    fun `bridge relays beep for other targets, selfish bridge does not relay`() = runTest {
        val bridgeBle = FakeBleTransport()
        val bridge = MeshRouter(
            localDeviceIdProvider = { "R290" },
            bleTransport = bridgeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { 1_000L },
        )
        bridge.start()
        bridgeBle.broadcastedPackets.clear()
        bridge.onPacketReceived(beep("K912"), rssi = -70)
        val relayed = bridgeBle.broadcastedPackets.filter { it.isBeepRequest }
        assertEquals(1, relayed.size)
        assertEquals("K912", relayed[0].targetDeviceId)
        assertEquals("R290", relayed[0].lastHopRelayId)

        val selfishBle = FakeBleTransport()
        val selfish = MeshRouter(
            localDeviceIdProvider = { "E405" },
            bleTransport = selfishBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { 1_000L },
        )
        selfish.setSelfishMode(true)
        selfish.start()
        selfishBle.broadcastedPackets.clear()

        selfish.onPacketReceived(beep("K912"), rssi = -70)
        assertFalse(selfishBle.broadcastedPackets.any { it.isBeepRequest })
    }
}
