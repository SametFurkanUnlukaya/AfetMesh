package com.afet.mesh.power

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import com.afet.mesh.model.CityCatalog
import java.util.Locale
import kotlin.coroutines.resume
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext

/**
 * Kullanıcının kayıtlı şehrinden farklı bir ilde algılanması durumunda UI'da gösterilecek onay önerisi.
 */
data class CityChangeProposal(
    val currentCityCode: Int,
    val detectedCityCode: Int,
) {
    val currentCityName: String
        get() = CityCatalog.getName(currentCityCode)

    val detectedCityName: String
        get() = CityCatalog.getName(detectedCityCode)
}

/**
 * En fazla 24 saatte bir kez (opsiyonel yaklaşık konumla) kullanıcının bulunduğu şehri kontrol eden
 * ve şehir değiştiyse kullanıcı onayı için [CityChangeProposal] üreten akıllı algılayıcı.
 *
 * Konum izni verilmemiş olsa dahi çökmez ve BLE ağını asla etkilemez.
 */
class CityChangeDetector(
    private val registeredCityProvider: () -> Int,
    private val updateRegisteredCity: (Int) -> Unit,
    private val lastCheckTimestampProvider: () -> Long,
    private val saveLastCheckTimestamp: (Long) -> Unit,
    private val locationCityResolver: suspend () -> Int?,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val checkIntervalMs: Long = DEFAULT_CHECK_INTERVAL_MS,
) {

    /**
     * Son kontrolden itibaren 24 saat geçtiyse (veya `force = true` ise) mevcut ili sorgular.
     * - Aynı ildeyseniz veya konum alınamazsa `null` döner.
     * - Farklı bir il algılanırsa [CityChangeProposal] döner.
     */
    suspend fun checkIfDue(force: Boolean = false): CityChangeProposal? {
        val now = clockMs()
        val lastCheck = lastCheckTimestampProvider()
        if (!force && lastCheck > 0L && (now - lastCheck) < checkIntervalMs) {
            return null
        }

        val detectedCity = runCatching { locationCityResolver() }.getOrNull() ?: return null
        if (detectedCity !in CityCatalog.MIN_PROVINCE_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            return null
        }

        val currentCity = registeredCityProvider()
        if (detectedCity == currentCity) {
            saveLastCheckTimestamp(now)
            return null
        }

        return CityChangeProposal(
            currentCityCode = currentCity,
            detectedCityCode = detectedCity,
        )
    }

    /**
     * Simülasyon panelinden 24 saatlik şehir değişim pop-up'ını anında test etmek için öneri üretir.
     */
    fun createSimulatedProposal(targetCityCode: Int = DEFAULT_SIMULATED_CITY_CODE): CityChangeProposal {
        val currentCity = registeredCityProvider()
        val safeTarget = if (targetCityCode == currentCity) {
            if (currentCity == 6) 34 else 6
        } else {
            targetCityCode
        }
        return CityChangeProposal(
            currentCityCode = currentCity,
            detectedCityCode = safeTarget,
        )
    }

    fun onUserAccepted(proposal: CityChangeProposal) {
        updateRegisteredCity(proposal.detectedCityCode)
        saveLastCheckTimestamp(clockMs())
    }

    /**
     * Kullanıcı şehir değişikliğini reddederse 24 saat boyunca tekrar sormamak için
     * son kontrol zaman damgasını günceller.
     */
    fun onUserDeclined() {
        saveLastCheckTimestamp(clockMs())
    }

    companion object {
        const val DEFAULT_CHECK_INTERVAL_MS: Long = 24L * 60L * 60L * 1000L
        private const val DEFAULT_SIMULATED_CITY_CODE: Int = 6 // Ankara
    }
}

/**
 * `LocationManager` son bilinen yaklaşık konumu + `Geocoder` (çevrimdışıysa `CityCatalog.findNearestCity`)
 * kullanarak Android cihazlarda şehir plaka kodunu çözen varsayılan çözümleyici.
 */
class AndroidCityLocationResolver(context: Context) {

    private val appContext: Context = context.applicationContext

    @SuppressLint("MissingPermission")
    suspend fun resolveCurrentCityCode(): Int? = withContext(Dispatchers.IO) {
        val hasCoarse = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED
        val hasFine = ContextCompat.checkSelfPermission(
            appContext,
            Manifest.permission.ACCESS_FINE_LOCATION,
        ) == PackageManager.PERMISSION_GRANTED

        if (!hasCoarse && !hasFine) return@withContext null

        val locationManager = appContext.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            ?: return@withContext null

        val providers = try {
            locationManager.getProviders(true)
        } catch (_: Exception) {
            emptyList()
        }

        var bestLocation: Location? = null
        for (provider in providers) {
            val candidate = try {
                locationManager.getLastKnownLocation(provider)
            } catch (_: SecurityException) {
                null
            } catch (_: Exception) {
                null
            } ?: continue
            if (bestLocation == null || candidate.time > bestLocation.time) {
                bestLocation = candidate
            }
        }

        val loc = bestLocation ?: return@withContext null

        val geocoderCity = tryResolveViaGeocoder(loc.latitude, loc.longitude)
        if (geocoderCity != null) return@withContext geocoderCity

        // İnternet yoksa koordinata en yakın Türkiye ilini çevrimdışı Haversine ile eşleştir
        CityCatalog.findNearestCity(loc.latitude, loc.longitude).plateCode
    }

    private suspend fun tryResolveViaGeocoder(latitude: Double, longitude: Double): Int? {
        if (!Geocoder.isPresent()) return null
        val geocoder = Geocoder(appContext, Locale.forLanguageTag("tr-TR"))

        val addresses = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                suspendCancellableCoroutine { continuation ->
                    geocoder.getFromLocation(latitude, longitude, 1) { list ->
                        if (continuation.isActive) {
                            continuation.resume(list)
                        }
                    }
                }
            } else {
                @Suppress("DEPRECATION")
                geocoder.getFromLocation(latitude, longitude, 1).orEmpty()
            }
        } catch (_: Exception) {
            emptyList()
        }

        val first = addresses.firstOrNull() ?: return null
        val candidateNames = listOfNotNull(first.adminArea, first.subAdminArea, first.locality)
        for (name in candidateNames) {
            val matched = CityCatalog.findByName(name)
            if (matched != null) return matched.plateCode
        }
        return null
    }
}
