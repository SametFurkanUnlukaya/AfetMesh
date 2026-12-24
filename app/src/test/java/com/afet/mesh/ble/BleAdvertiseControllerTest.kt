package com.afet.mesh.ble

import android.bluetooth.le.AdvertiseCallback
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class BleAdvertiseControllerTest {

    private class FakeAdvertiseDriver(
        var autoSucceed: Boolean = true,
    ) : BleAdvertiseDriver {
        data class StartCall(
            val handle: Any,
            val request: AdvertiseRequest,
            val splitScanResponse: Boolean,
            val onStarted: (Any) -> Unit,
            val onFailure: (Any, Int) -> Unit,
        )

        val starts = mutableListOf<StartCall>()
        val stops = mutableListOf<Any>()
        val errors = mutableListOf<Pair<Int, Boolean>>()
        var activeEvents: Int = 0
        var stoppedEvents: Int = 0
        private var nextHandleId: Int = 1

        override fun start(
            request: AdvertiseRequest,
            splitScanResponse: Boolean,
            onStarted: (handle: Any) -> Unit,
            onFailure: (handle: Any, errorCode: Int) -> Unit,
        ): Any {
            val handle = "H${nextHandleId++}"
            starts.add(StartCall(handle, request, splitScanResponse, onStarted, onFailure))
            if (autoSucceed) {
                onStarted(handle)
            }
            return handle
        }

        override fun stop(handle: Any) {
            stops.add(handle)
        }

        override fun onAdvertisingActive(request: AdvertiseRequest) {
            activeEvents++
        }

        override fun onAdvertisingStopped() {
            stoppedEvents++
        }

        override fun onHardwareUnsupported(reason: String) = Unit

        override fun onAdvertiseError(errorCode: Int, willRetry: Boolean) {
            errors.add(errorCode to willRetry)
        }
    }

    private fun req(byte0: Byte, deviceId: String = "AFAD", isWakeUp: Boolean = true, selfish: Boolean = false) =
        AdvertiseRequest(
            payload = ByteArray(20) { if (it == 0) byte0 else 0x01 },
            deviceId = deviceId,
            isWakeUp = isWakeUp,
            isSelfishMode = selfish,
        )

    @Test
    fun `skips stop and start when same payload and mode are already active or in-flight`() = runTest {
        val driver = FakeAdvertiseDriver(autoSucceed = false)
        var nowMs = 1_000L
        val controller = BleAdvertiseController(
            scope = backgroundScope,
            driver = driver,
            clockElapsedMs = { nowMs },
        )

        val packet = req(byte0 = 0x01)
        controller.enqueue(packet)
        runCurrent()
        assertEquals(1, driver.starts.size)

        // Henüz in-flight iken aynı payload tekrar gelirse dokunmamalı
        controller.enqueue(req(byte0 = 0x01))
        runCurrent()
        assertEquals(1, driver.starts.size)
        assertTrue(driver.stops.isEmpty())

        // Aktif olduktan sonra da aynı payload için stop/start yapmamalı
        driver.starts.first().onStarted(driver.starts.first().handle)
        assertTrue(controller.isAdvertisingActive())
        controller.enqueue(req(byte0 = 0x01))
        runCurrent()
        assertEquals(1, driver.starts.size)
        assertTrue(driver.stops.isEmpty())
    }

    @Test
    fun `stops previous handle and waits 180ms slot release before starting new payload`() = runTest {
        val driver = FakeAdvertiseDriver(autoSucceed = true)
        var nowMs = 1_000L
        val controller = BleAdvertiseController(
            scope = backgroundScope,
            driver = driver,
            clockElapsedMs = { nowMs },
            slotReleaseDelayMs = 180L,
        )

        controller.enqueue(req(byte0 = 0x01, deviceId = "RES1"))
        runCurrent()
        assertEquals(1, driver.starts.size)
        val firstHandle = driver.starts.first().handle

        // Farklı payload geldiğinde önce eski slotu durdurmalı ve 180 ms beklemeli
        controller.enqueue(req(byte0 = 0x02, deviceId = "VIC1", isWakeUp = false))
        runCurrent()
        assertEquals(listOf(firstHandle), driver.stops)
        assertEquals(1, driver.starts.size)

        // 179 ms sonra henüz yeni start yapılmamış olmalı
        nowMs += 179L
        advanceTimeBy(179L)
        runCurrent()
        assertEquals(1, driver.starts.size)

        // 180 ms tamamlanınca yeni yayın başlamalı
        nowMs += 1L
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, driver.starts.size)
        assertEquals("VIC1", driver.starts[1].request.deviceId)
    }

    @Test
    fun `code 2 too many advertisers force-stops handle and applies exponential backoff without spam`() = runTest {
        val driver = FakeAdvertiseDriver(autoSucceed = false)
        var nowMs = 1_000L
        val controller = BleAdvertiseController(
            scope = backgroundScope,
            driver = driver,
            clockElapsedMs = { nowMs },
            slotReleaseDelayMs = 180L,
            initialBackoffMs = 1_000L,
            maxBackoffMs = 8_000L,
            maxRetries = 4,
        )

        val packet = req(byte0 = 0x01)
        controller.enqueue(packet)
        runCurrent()
        assertEquals(1, driver.starts.size)

        // 1. kod=2 hatası -> başarısız handle zorla durdurulmalı ve 1000 ms backoff kurulmalı
        val h1 = driver.starts[0].handle
        driver.starts[0].onFailure(h1, AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS)
        assertTrue(driver.stops.contains(h1))
        assertEquals(AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS to true, driver.errors.last())

        // Backoff sürerken aynı payload tekrar gelse bile donanım spamlenmemeli
        controller.enqueue(req(byte0 = 0x01))
        runCurrent()
        assertEquals(1, driver.starts.size)

        // 999 ms -> henüz retry yok
        nowMs += 999L
        advanceTimeBy(999L)
        runCurrent()
        assertEquals(1, driver.starts.size)

        // 1000 ms -> 2. deneme başlamalı
        nowMs += 1L
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(2, driver.starts.size)

        // 2. kod=2 hatası -> 2000 ms backoff
        val h2 = driver.starts[1].handle
        driver.starts[1].onFailure(h2, AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS)
        assertTrue(driver.stops.contains(h2))
        nowMs += 1_999L
        advanceTimeBy(1_999L)
        runCurrent()
        assertEquals(2, driver.starts.size)

        nowMs += 1L
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(3, driver.starts.size)

        // 3. kod=2 hatası -> 4000 ms backoff
        val h3 = driver.starts[2].handle
        driver.starts[2].onFailure(h3, AdvertiseCallback.ADVERTISE_FAILED_TOO_MANY_ADVERTISERS)
        assertTrue(driver.stops.contains(h3))
        nowMs += 3_999L
        advanceTimeBy(3_999L)
        runCurrent()
        assertEquals(3, driver.starts.size)

        nowMs += 1L
        advanceTimeBy(1L)
        runCurrent()
        assertEquals(4, driver.starts.size)
        assertFalse(controller.isAdvertisingActive())
    }
}
