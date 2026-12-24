package com.afet.mesh.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MeshPacketTest {

    @Test
    fun `toByteArray and fromByteArray round trip with 20 byte topology layout`() {
        val allConditions = MedicalCondition.entries.toSet()
        val encodedFlags = MedicalCondition.encodeFlags(allConditions)
        assertEquals(0xFF, encodedFlags)

        val original = MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "A7F2",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 84,
            bloodType = BloodType.AB_NEGATIVE.code,
            hopCount = 3,
            cityCode = 34,
            medicalFlags = encodedFlags,
            firstHopRelayId = "R101",
            firstHopRssi = -73,
            lastHopRelayId = "R209",
        )

        val encoded = original.toByteArray()
        assertEquals(MeshPacket.PACKET_SIZE_BYTES, encoded.size)
        assertEquals(20, encoded.size)
        assertTrue(encoded.size <= MeshPacket.MAX_PAYLOAD_BYTES)

        val decoded = MeshPacket.fromByteArray(encoded)
        assertEquals(original, decoded)
        assertEquals(34, decoded.cityCode)
        assertEquals(0xFF, decoded.medicalFlags)
        assertEquals(allConditions, decoded.medicalConditions)
        assertTrue(decoded.hasCriticalMedicalCondition)
        assertEquals("R101", decoded.firstHopRelayId)
        assertEquals(-73, decoded.firstHopRssi)
        assertEquals("R209", decoded.lastHopRelayId)
    }

    @Test
    fun `toByteArray and fromByteArray preserve negative signed firstHopRssi boundaries`() {
        for (rssi in listOf(-127, -95, -67, -1, 0)) {
            val packet = MeshPacket(
                packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
                deviceId = "K912",
                status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
                batteryLevel = 22,
                bloodType = BloodType.O_NEGATIVE.code,
                hopCount = if (rssi == 0) 0 else 1,
                cityCode = 25,
                medicalFlags = 0,
                firstHopRelayId = if (rssi == 0) MeshPacket.NO_RELAY_ID else "BRG1",
                firstHopRssi = rssi,
                lastHopRelayId = if (rssi == 0) MeshPacket.NO_RELAY_ID else "BRG1",
            )

            val decoded = MeshPacket.fromByteArray(packet.toByteArray())
            assertEquals("Signed RSSI korunmalı: $rssi", rssi, decoded.firstHopRssi)
        }
    }

    @Test
    fun `toByteArray and fromByteArray preserve bit 7 MSB medical flag without sign extension`() {
        val flags = MedicalCondition.encodeFlags(
            listOf(MedicalCondition.PREGNANT_INFANT, MedicalCondition.ASTHMA_COPD),
        )
        val original = MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "B910",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 15,
            bloodType = BloodType.O_NEGATIVE.code,
            hopCount = 0,
            cityCode = 81,
            medicalFlags = flags,
        )

        val decoded = MeshPacket.fromByteArray(original.toByteArray())
        assertEquals(81, decoded.cityCode)
        assertEquals(flags, decoded.medicalFlags)
        assertEquals(MeshPacket.NO_RELAY_ID, decoded.firstHopRelayId)
        assertEquals(0, decoded.firstHopRssi)
        assertEquals(MeshPacket.NO_RELAY_ID, decoded.lastHopRelayId)
        assertEquals(
            setOf(MedicalCondition.PREGNANT_INFANT, MedicalCondition.ASTHMA_COPD),
            decoded.medicalConditions,
        )
    }

    @Test
    fun `toByteArray and fromByteArray round trip for WAKE_UP boundary values`() {
        val original = MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_WAKE_UP,
            deviceId = "0001",
            status = MeshPacket.STATUS_SAFE_RELAY_ONLY,
            batteryLevel = 100,
            bloodType = BloodType.O_NEGATIVE.code,
            hopCount = MeshPacket.MAX_HOP_COUNT,
            cityCode = CityCatalog.NATIONAL_CODE,
            medicalFlags = 0,
            firstHopRelayId = "R001",
            firstHopRssi = -127,
            lastHopRelayId = "R010",
        )

        val encoded = original.toByteArray()
        assertEquals(20, encoded.size)

        val decoded = MeshPacket.fromByteArray(encoded)
        assertEquals(original, decoded)
        assertTrue(decoded.isWakeUp)
        assertFalse(decoded.hasCriticalMedicalCondition)
        assertEquals(-127, decoded.firstHopRssi)
    }

    @Test
    fun `multi-hop chain hop 0 to hop 1 to hop 2 sets and preserves firstHopRelayId and firstHopRssi`() {
        // Kaynak cihaz A (hop 0)
        val hop0 = MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "AAA1",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 40,
            bloodType = BloodType.A_POSITIVE.code,
            hopCount = 0,
            cityCode = 34,
            medicalFlags = MedicalCondition.HEART_VASCULAR.bitMask,
        )
        assertEquals(MeshPacket.NO_RELAY_ID, hop0.firstHopRelayId)
        assertEquals(0, hop0.firstHopRssi)
        assertEquals(MeshPacket.NO_RELAY_ID, hop0.lastHopRelayId)

        // İlk yakalayan ara cihaz B (BBB2) -64 dBm ile duydu -> hop 1
        val hop1 = hop0.nextHop(relayDeviceId = "BBB2", measuredRssi = -64)
        assertNotNull(hop1)
        assertEquals(1.toByte(), hop1!!.hopCount)
        assertEquals("BBB2", hop1.firstHopRelayId)
        assertEquals(-64, hop1.firstHopRssi)
        assertEquals("BBB2", hop1.lastHopRelayId)

        // İkinci ara cihaz C (CCC3) B'den gelen paketi -82 dBm ile duydu -> hop 2
        // A-B bağlantısı (BBB2, -64) KORUNMALI, sadece lastHopRelayId CCC3 olmalı
        val hop1OverAir = MeshPacket.fromByteArray(hop1.toByteArray())
        val hop2 = hop1OverAir.nextHop(relayDeviceId = "CCC3", measuredRssi = -82)
        assertNotNull(hop2)
        assertEquals(2.toByte(), hop2!!.hopCount)
        assertEquals("BBB2", hop2.firstHopRelayId)
        assertEquals(-64, hop2.firstHopRssi)
        assertEquals("CCC3", hop2.lastHopRelayId)

        val hop2Decoded = MeshPacket.fromByteArray(hop2.toByteArray())
        assertEquals(hop2, hop2Decoded)
    }

    @Test
    fun `nextHop clamps extreme measuredRssi and returns null at max hop count`() {
        val hop0 = MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "X9Y8",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = BloodType.A_POSITIVE.code,
            hopCount = 0,
        )

        val clampedLow = hop0.nextHop(relayDeviceId = "REL1", measuredRssi = -150)
        assertEquals(-127, clampedLow?.firstHopRssi)

        val clampedHigh = hop0.nextHop(relayDeviceId = "REL1", measuredRssi = 5)
        assertEquals(-1, clampedHigh?.firstHopRssi)

        val hop9 = hop0.copy(
            hopCount = 9,
            firstHopRelayId = "REL1",
            firstHopRssi = -70,
            lastHopRelayId = "REL8",
        )
        val hop10 = hop9.nextHop(relayDeviceId = "REL9", measuredRssi = -66)
        assertEquals(10.toByte(), hop10?.hopCount)
        assertEquals("REL1", hop10?.firstHopRelayId)
        assertEquals(-70, hop10?.firstHopRssi)
        assertEquals("REL9", hop10?.lastHopRelayId)
        assertNull(hop10?.nextHop(relayDeviceId = "RE10", measuredRssi = -60))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects firstHopRssi above 0`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "ABCD",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = 0,
            hopCount = 1,
            firstHopRelayId = "REL1",
            firstHopRssi = 1,
            lastHopRelayId = "REL1",
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects firstHopRssi below -127`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "ABCD",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = 0,
            hopCount = 1,
            firstHopRelayId = "REL1",
            firstHopRssi = -128,
            lastHopRelayId = "REL1",
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects non-4-char firstHopRelayId`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "ABCD",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = 0,
            hopCount = 1,
            firstHopRelayId = "R1",
            firstHopRssi = -65,
            lastHopRelayId = "REL1",
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects cityCode above 81`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "ABCD",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = 0,
            hopCount = 0,
            cityCode = 82,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects medicalFlags above 255`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "ABCD",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = 0,
            hopCount = 0,
            cityCode = 34,
            medicalFlags = 256,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `fromByteArray rejects wrong payload size`() {
        MeshPacket.fromByteArray(ByteArray(11))
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects invalid packetType`() {
        MeshPacket(
            packetType = 0x05,
            deviceId = "ABCD",
            status = MeshPacket.STATUS_SAFE_RELAY_ONLY,
            batteryLevel = 50,
            bloodType = 0,
            hopCount = 0,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects non-4-char deviceId`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "AB",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = 0,
            hopCount = 0,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects non-ASCII deviceId`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "ABCĞ",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = 0,
            hopCount = 0,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects out-of-range batteryLevel`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "ABCD",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 101,
            bloodType = 0,
            hopCount = 0,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects out-of-range bloodType`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "ABCD",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = 8,
            hopCount = 0,
        )
    }

    @Test(expected = IllegalArgumentException::class)
    fun `constructor rejects hopCount above 10`() {
        MeshPacket(
            packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
            deviceId = "ABCD",
            status = MeshPacket.STATUS_TRAPPED_NEED_HELP,
            batteryLevel = 50,
            bloodType = 2,
            hopCount = 11,
        )
    }

    @Test
    fun `fromByteArrayOrNull returns null on malformed bytes`() {
        val malformed = ByteArray(20) { 0x41 }
        malformed[0] = 0x7F
        assertNull(MeshPacket.fromByteArrayOrNull(malformed))
        assertNull(MeshPacket.fromByteArrayOrNull(ByteArray(21)))
        assertNull(MeshPacket.fromByteArrayOrNull(ByteArray(11)))
    }

    @Test
    fun `MeshEdge orders nodeA and nodeB alphabetically and estimates distance`() {
        val edge = MeshEdge.create(
            id1 = "ZZZ9",
            id2 = "AAA1",
            smoothedRssi = -59.0,
            lastSeenTimestamp = 12_345L,
            isStale = false,
        )

        assertEquals("AAA1", edge.nodeA)
        assertEquals("ZZZ9", edge.nodeB)
        assertEquals("AAA1-ZZZ9", edge.edgeKey)
        assertEquals(MeshEdge.keyOf("ZZZ9", "AAA1"), edge.edgeKey)
        assertEquals(1.0, edge.estimatedDistanceMeters, 0.01)
        assertEquals(12_345L, edge.lastSeenTimestamp)
        assertFalse(edge.isStale)
    }

    @Test
    fun `city catalog covers all 81 Turkish provinces and resolves nearest city offline`() {
        assertEquals(81, CityCatalog.cities.size)
        assertEquals((1..81).toList(), CityCatalog.cities.map { it.plateCode })
        assertEquals(34, CityCatalog.findByName("Istanbul Province")?.plateCode)
        assertEquals(6, CityCatalog.findNearestCity(39.93, 32.85).plateCode)
        assertEquals(25, CityCatalog.findNearestCity(39.90, 41.27).plateCode)
    }

    @Test
    fun `WAKE_UP factory encodes high wakeUpWaveSeq without sign extension and preserves across hops`() {
        val wakeUp = MeshPacket.wakeUp(
            rescuerDeviceId = "AFAD",
            cityCode = 34,
            batteryLevel = 88,
            bloodType = BloodType.O_POSITIVE.code,
            waveSeq = 200,
        )
        val encoded = wakeUp.toByteArray()
        assertEquals(20, encoded.size)

        val decoded = MeshPacket.fromByteArray(encoded)
        assertEquals(wakeUp, decoded)
        assertTrue(decoded.isWakeUp)
        assertEquals(200, decoded.wakeUpWaveSeq)

        val hop1 = decoded.nextHop("R101", -67)!!
        assertEquals(200, hop1.wakeUpWaveSeq)
        assertEquals(200, MeshPacket.fromByteArray(hop1.toByteArray()).wakeUpWaveSeq)
    }
}
