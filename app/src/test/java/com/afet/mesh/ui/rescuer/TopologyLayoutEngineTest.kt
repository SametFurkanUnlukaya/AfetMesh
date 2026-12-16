package com.afet.mesh.ui.rescuer

import com.afet.mesh.model.BloodType
import com.afet.mesh.model.DiscoveredNode
import com.afet.mesh.model.MeshEdge
import com.afet.mesh.model.MeshPacket
import com.afet.mesh.model.ProximityLabel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.hypot

class TopologyLayoutEngineTest {

    private fun discovered(
        id: String,
        rssi: Int = -65,
        hopCount: Int = 0,
        firstRelay: String = MeshPacket.NO_RELAY_ID,
        lastRelay: String = MeshPacket.NO_RELAY_ID,
    ): DiscoveredNode = DiscoveredNode(
        deviceId = id,
        packet = MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = id,
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = BloodType.A_POSITIVE.code,
            hopCount = hopCount.toByte(),
            cityCode = 34,
            firstHopRelayId = firstRelay,
            firstHopRssi = if (hopCount == 0) 0 else -70,
            lastHopRelayId = lastRelay,
        ),
        rssi = rssi,
        estimatedDistanceMeters = 3.0,
        proximityLabel = ProximityLabel.NEAR,
        lastSeenTimestampMs = 10_000L,
        firstSeenTimestampMs = 10_000L,
    )

    @Test
    fun `rescuer stays pinned at origin and all nodes stay clamped inside radar circle`() {
        val engine = TopologyLayoutEngine()
        val nodes = listOf(
            discovered("D512", rssi = -90, hopCount = 2, firstRelay = "R554", lastRelay = "R771"),
            discovered("R554", rssi = -70, hopCount = 1, firstRelay = "R771", lastRelay = "R771"),
            discovered("R771", rssi = -61, hopCount = 0),
        )
        val edges = listOf(
            MeshEdge.create("RESC", "R771", -61.0, 10_000L),
            MeshEdge.create("R771", "R554", -65.0, 10_000L),
            MeshEdge.create("D512", "R554", -81.0, 10_000L),
        )

        engine.syncNodes("RESC", nodes, edges)
        repeat(60) {
            engine.step(edges)
        }

        val positions = engine.snapshotPositions()
        val rescuer = positions["RESC"]!!
        assertEquals(0f, rescuer.x, 0.0001f)
        assertEquals(0f, rescuer.y, 0.0001f)

        for ((id, pos) in positions) {
            if (id == "RESC") continue
            val radius = hypot(pos.x, pos.y)
            assertTrue("Düğüm $id çember içinde kalmalı: $radius", radius <= TopologyLayoutEngine.MAX_RADIUS + 0.001f)
            assertTrue("Düğüm $id merkezle çakışmamalı: $radius", radius >= TopologyLayoutEngine.MIN_NON_PINNED_RADIUS - 0.001f)
        }
    }

    @Test
    fun `findPathToRescuer prefers active edges over stale bridge edges`() {
        val engine = TopologyLayoutEngine()
        val edges = listOf(
            // Eski kopan yol: D512 -> R290 -> RESC
            MeshEdge.create("D512", "R290", -74.0, 1_000L, isStale = true),
            MeshEdge.create("R290", "RESC", -66.0, 1_000L, isStale = true),
            // Aktif yeni yol: D512 -> R554 -> R771 -> RESC
            MeshEdge.create("D512", "R554", -81.0, 10_000L, isStale = false),
            MeshEdge.create("R554", "R771", -65.0, 10_000L, isStale = false),
            MeshEdge.create("R771", "RESC", -61.0, 10_000L, isStale = false),
        )

        val path = engine.findPathToRescuer(
            targetNodeId = "D512",
            rescuerNodeId = "RESC",
            edges = edges,
        )

        assertEquals(listOf("D512", "R554", "R771", "RESC"), path)
        assertEquals(
            setOf(
                MeshEdge.keyOf("D512", "R554"),
                MeshEdge.keyOf("R554", "R771"),
                MeshEdge.keyOf("R771", "RESC"),
            ),
            TopologyLayoutEngine.pathEdgeKeys(path),
        )
    }
}
