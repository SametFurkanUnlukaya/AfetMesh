package com.afet.mesh.power

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class CityChangeDetectorTest {

    @Test
    fun `respects 24 hour interval and prompts only once per window when declined`() = runTest {
        var registeredCity = 34
        var lastCheckMs = 0L
        var nowMs = 100_000_000L
        var detectedCity: Int? = 6

        val detector = CityChangeDetector(
            registeredCityProvider = { registeredCity },
            updateRegisteredCity = { registeredCity = it },
            lastCheckTimestampProvider = { lastCheckMs },
            saveLastCheckTimestamp = { lastCheckMs = it },
            locationCityResolver = { detectedCity },
            clockMs = { nowMs },
        )

        // İlk kontrol zamanı geldi -> 34 -> 06 önerisi dönmeli
        val firstProposal = detector.checkIfDue()
        assertNotNull(firstProposal)
        assertEquals(34, firstProposal!!.currentCityCode)
        assertEquals(6, firstProposal.detectedCityCode)

        // Kullanıcı reddetti -> 24 saat boyunca tekrar sormamalı
        detector.onUserDeclined()
        nowMs += 12L * 60L * 60L * 1000L // 12 saat sonra
        assertNull(detector.checkIfDue())

        // 12 saat daha geçince (toplam 24 saat) tekrar sorabilmeli
        nowMs += 12L * 60L * 60L * 1000L
        val secondProposal = detector.checkIfDue()
        assertNotNull(secondProposal)

        // Kullanıcı onaylarsa kayıtlı şehir güncellenmeli
        detector.onUserAccepted(secondProposal!!)
        assertEquals(6, registeredCity)
        assertEquals(nowMs, lastCheckMs)

        // Force ile tekrar kontrol edilirse şehir artık aynı (6 == 6) olduğu için null dönmeli
        assertNull(detector.checkIfDue(force = true))
    }

    @Test
    fun `returns null safely when location permission is unavailable`() = runTest {
        val detector = CityChangeDetector(
            registeredCityProvider = { 34 },
            updateRegisteredCity = {},
            lastCheckTimestampProvider = { 0L },
            saveLastCheckTimestamp = {},
            locationCityResolver = { null },
            clockMs = { 10_000L },
        )

        assertNull(detector.checkIfDue())
    }

    @Test
    fun `createSimulatedProposal picks distinct target city`() {
        val detector = CityChangeDetector(
            registeredCityProvider = { 34 },
            updateRegisteredCity = {},
            lastCheckTimestampProvider = { 0L },
            saveLastCheckTimestamp = {},
            locationCityResolver = { null },
        )

        val proposal = detector.createSimulatedProposal(targetCityCode = 6)
        assertEquals(34, proposal.currentCityCode)
        assertEquals(6, proposal.detectedCityCode)
    }
}
