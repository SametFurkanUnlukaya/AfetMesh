package com.afet.mesh.router

import com.afet.mesh.ble.BleEngineState
import com.afet.mesh.ble.BleTransport
import com.afet.mesh.model.MeshPacket
import com.afet.mesh.power.RemoteWhistleSessionGuard
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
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

    private fun beep(
        target: String,
        start: Boolean = true,
        cityCode: Int = 34,
        sessionSeq: Int = 0,
    ) = MeshPacket.beepRequest(
        rescuerDeviceId = "RESC",
        targetDeviceId = target,
        start = start,
        cityCode = cityCode,
        batteryLevel = 80,
        sessionSeq = sessionSeq,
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

    @Test
    fun `beep silenced packet encodes sessionSeq and survives multi-hop relays`() {
        val silenced = MeshPacket.beepSilenced(
            victimDeviceId = "K912",
            rescuerDeviceId = "RESC",
            sessionSeq = 42,
            cityCode = 34,
            batteryLevel = 65,
        )
        val decoded = MeshPacket.fromByteArray(silenced.toByteArray())
        assertEquals(silenced, decoded)
        assertTrue(decoded.isBeepSilenced)
        assertFalse(decoded.isBeepStart)
        assertEquals("RESC", decoded.targetDeviceId)
        assertEquals(42, decoded.beepSessionSeq)

        val hop2 = decoded.nextHop("R290", -74)!!.nextHop("R771", -66)!!
        assertTrue(hop2.isBeepSilenced)
        assertEquals("RESC", hop2.targetDeviceId)
        assertEquals(42, hop2.beepSessionSeq)
        assertEquals(2, hop2.hopCount.toInt())
        assertEquals("R771", hop2.lastHopRelayId)
    }

    @Test
    fun `rescuer clears active beep target only when SILENCED sessionSeq matches`() = runTest {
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

        val seq1 = router.nextBeepSessionSeq("K912")
        router.sendBeepRequest(beep("K912", start = true, sessionSeq = seq1))
        assertEquals(setOf("K912"), router.activeBeepTargets.value)

        // Gecikmiş eski/farklı oturum SILENCED paketi aktif yeni oturumu kapatmamalı
        val seq2 = router.nextBeepSessionSeq("K912")
        router.sendBeepRequest(beep("K912", start = true, sessionSeq = seq2))
        router.onPacketReceived(
            MeshPacket.beepSilenced(
                victimDeviceId = "K912",
                rescuerDeviceId = "RESC",
                sessionSeq = seq1,
                cityCode = 34,
                batteryLevel = 70,
            ),
            rssi = -62,
        )
        assertEquals(setOf("K912"), router.activeBeepTargets.value)

        // Eşleşen seq2 ile gelen SILENCED paketi aktif hedefi temizlemeli (misafir şehir dahil)
        router.onPacketReceived(
            MeshPacket.beepSilenced(
                victimDeviceId = "K912",
                rescuerDeviceId = "RESC",
                sessionSeq = seq2,
                cityCode = 61,
                batteryLevel = 70,
            ),
            rssi = -62,
        )
        assertTrue(router.activeBeepTargets.value.isEmpty())
    }

    @Test
    fun `bridge relays quick START STOP START with new sessionSeq and clears old START on SILENCED`() = runTest {
        val bridgeBle = FakeBleTransport()
        var nowMs = 1_000L
        val bridge = MeshRouter(
            localDeviceIdProvider = { "R290" },
            bleTransport = bridgeBle,
            scope = backgroundScope,
            localCityCodeProvider = { 34 },
            clockMs = { nowMs },
        )
        bridge.start()
        bridgeBle.broadcastedPackets.clear()

        // Hızlı START(1) -> STOP(1) -> START(2) 4sn dedup penceresinde bile aktarılmalı
        bridge.onPacketReceived(beep("K912", start = true, sessionSeq = 1), rssi = -70)
        nowMs += 500L
        bridge.onPacketReceived(beep("K912", start = false, sessionSeq = 1), rssi = -70)
        nowMs += 500L
        bridge.onPacketReceived(beep("K912", start = true, sessionSeq = 2), rssi = -70)

        // Bir sonraki TDM slotunu ilerleterek kuyruktaki START(2)'nin yayınlandığını doğrula
        nowMs += MeshRouter.DEFAULT_RELAY_SLOT_MS
        advanceTimeBy(MeshRouter.DEFAULT_RELAY_SLOT_MS)
        runCurrent()

        val relayedStarts = bridgeBle.broadcastedPackets.filter { it.isBeepStart }
        assertTrue(relayedStarts.any { it.beepSessionSeq == 2 })

        // SILENCED(2) gelince köprü onu aktarmalı ve eski START(2) relay'ini temizlemeli
        nowMs += 500L
        bridgeBle.broadcastedPackets.clear()
        bridge.onPacketReceived(
            MeshPacket.beepSilenced(
                victimDeviceId = "K912",
                rescuerDeviceId = "RESC",
                sessionSeq = 2,
                cityCode = 34,
                batteryLevel = 60,
            ),
            rssi = -68,
        )
        nowMs += MeshRouter.DEFAULT_RELAY_SLOT_MS
        advanceTimeBy(MeshRouter.DEFAULT_RELAY_SLOT_MS)
        runCurrent()

        assertTrue(bridgeBle.broadcastedPackets.any { it.isBeepSilenced && it.beepSessionSeq == 2 })
        assertFalse(bridgeBle.broadcastedPackets.any { it.isBeepStart })
        assertTrue(bridge.buildActiveBroadcastCycle().isEmpty())
    }

    @Test
    fun `session guard blocks same silenced session but allows new sessionSeq or post-stop start`() {
        val guard = RemoteWhistleSessionGuard(silenceDurationMs = 30_000L)

        // Oturum 1 susturuldu: aynı (RESC, 1) engellenmeli
        guard.recordSilence(rescuerId = "RESC", sessionSeq = 1, nowMs = 1_000L)
        assertFalse(guard.shouldAllowStart(rescuerId = "RESC", sessionSeq = 1, nowMs = 5_000L))

        // Farklı görevli engellenmemeli
        assertTrue(guard.shouldAllowStart(rescuerId = "AFD2", sessionSeq = 1, nowMs = 5_000L))

        // Aynı görevli yeni sessionSeq=2 gönderdiğinde beklemeden çalmalı
        assertTrue(guard.shouldAllowStart(rescuerId = "RESC", sessionSeq = 2, nowMs = 5_000L))

        // Görevli STOP gönderdiğinde kilit hemen temizlenmeli
        guard.recordSilence(rescuerId = "RESC", sessionSeq = 3, nowMs = 10_000L)
        assertFalse(guard.shouldAllowStart(rescuerId = "RESC", sessionSeq = 3, nowMs = 12_000L))
        guard.clearOnRescuerStop()
        assertTrue(guard.shouldAllowStart(rescuerId = "RESC", sessionSeq = 3, nowMs = 12_000L))
    }

    @Test
    fun `rescuer ignores another rescuer beep request and clears active targets on logout stop`() = runTest {
        val fakeBle = FakeBleTransport()
        val router = MeshRouter(
            localDeviceIdProvider = { "RESC" },
            bleTransport = fakeBle,
            scope = backgroundScope,
            clockMs = { 1_000L },
        )
        router.setRescuerRole(true)
        router.setOperationCityCode(34)
        val received = mutableListOf<RemoteBeepCommand>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            router.beepEvents.collect { received.add(it) }
        }
        router.start()

        // Başka görevlinin düdük komutu bu görevlide çalmamalı
        router.onPacketReceived(
            MeshPacket.beepRequest(
                rescuerDeviceId = "OTHR",
                targetDeviceId = "RESC",
                start = true,
                cityCode = 34,
                batteryLevel = 80,
                sessionSeq = 5,
            ),
            rssi = -55,
        )
        assertTrue(received.isEmpty())

        // Aktif düdük isteği logout / stop sonrası temizlenmeli
        val seq = router.nextBeepSessionSeq("K912")
        router.sendBeepRequest(beep("K912", start = true, sessionSeq = seq))
        assertEquals(setOf("K912"), router.activeBeepTargets.value)
        router.clearBeepRequests()
        router.stop()
        assertTrue(router.activeBeepTargets.value.isEmpty())
    }
}
