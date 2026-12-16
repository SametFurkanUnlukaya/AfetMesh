package com.afet.mesh.model

import kotlin.math.pow
import kotlin.math.roundToInt

/**
 * RSSI sinyal gücüne göre tahmin edilen yakınlık kategorisi.
 */
enum class ProximityLabel(val displayName: String) {
    NEAR("Yakın"),
    MEDIUM("Orta"),
    FAR("Uzak"),
}

/**
 * Arama kurtarma görevlisi ekranında (Rescuer Dashboard) listelenen,
 * BLE Mesh üzerinden yakalanmış benzersiz düğüm/kazazede kaydı.
 */
data class DiscoveredNode(
    val deviceId: String,
    val packet: MeshPacket,
    val rssi: Int,
    val estimatedDistanceMeters: Double,
    val proximityLabel: ProximityLabel,
    val lastSeenTimestampMs: Long,
    val firstSeenTimestampMs: Long,
    val isStale: Boolean = false,
) {
    val batteryLevel: Int
        get() = packet.batteryLevel.toInt() and 0xFF

    val bloodType: BloodType
        get() = packet.bloodTypeEnum

    val hopCount: Int
        get() = packet.hopCount.toInt() and 0xFF

    val cityCode: Int
        get() = packet.cityCode

    val medicalFlags: Int
        get() = packet.medicalFlags

    val medicalConditions: Set<MedicalCondition>
        get() = packet.medicalConditions

    val hasCriticalMedicalCondition: Boolean
        get() = packet.hasCriticalMedicalCondition

    val isTrapped: Boolean
        get() = packet.isTrapped

    val isWakeUp: Boolean
        get() = packet.isWakeUp

    val isCriticalBattery: Boolean
        get() = batteryLevel < CRITICAL_BATTERY_THRESHOLD

    /**
     * Akıllı Triyaj öncelik puanı:
     * Kritik pil (<%25) ve kritik hastalık etiketleri öncelik sırasını yukarı taşır.
     */
    val triageUrgencyScore: Int
        get() {
            var score = 0
            if (isCriticalBattery) score += 100
            val medCount = packet.medicalConditionCount
            if (medCount > 0) {
                score += 40 + (medCount - 1) * 15
            }
            return score
        }

    fun isGuestFor(operationCityCode: Int): Boolean =
        operationCityCode != CityCatalog.NATIONAL_CODE &&
            cityCode != CityCatalog.NATIONAL_CODE &&
            cityCode != operationCityCode

    val distanceLabel: String
        get() = when (proximityLabel) {
            ProximityLabel.NEAR -> "~${estimatedDistanceMeters}m Çok Yakın"
            ProximityLabel.MEDIUM -> "~${estimatedDistanceMeters}m Orta"
            ProximityLabel.FAR -> ">${estimatedDistanceMeters}m Uzak"
        }

    val hopLabel: String
        get() = if (hopCount == 0) "Doğrudan" else "$hopCount Köprü Üzerinden"

    companion object {
        const val CRITICAL_BATTERY_THRESHOLD: Int = 25
    }
}

/**
 * İşbirlikçi BLE Topoloji Haritalaması'nda (Cooperative Mesh Graph) iki düğüm arasındaki
 * yönsüz bağlantıyı temsil eden kenar (edge) modeli.
 *
 * [nodeA] ve [nodeB] daima alfabetik sıradadır (`nodeA <= nodeB`).
 */
data class MeshEdge(
    val nodeA: String,
    val nodeB: String,
    val smoothedRssi: Double,
    val estimatedDistanceMeters: Double,
    val lastSeenTimestamp: Long,
    val isStale: Boolean = false,
) {
    init {
        require(nodeA <= nodeB) {
            "MeshEdge düğümleri alfabetik sıralı olmalıdır: '$nodeA' > '$nodeB'"
        }
    }

    val edgeKey: String
        get() = "$nodeA-$nodeB"

    companion object {
        fun keyOf(id1: String, id2: String): String = "${minOf(id1, id2)}-${maxOf(id1, id2)}"

        fun create(
            id1: String,
            id2: String,
            smoothedRssi: Double,
            lastSeenTimestamp: Long,
            isStale: Boolean = false,
        ): MeshEdge {
            val orderedA = minOf(id1, id2)
            val orderedB = maxOf(id1, id2)
            val distance = RssiDistanceEstimator.estimateDistanceMeters(smoothedRssi.roundToInt())
            return MeshEdge(
                nodeA = orderedA,
                nodeB = orderedB,
                smoothedRssi = smoothedRssi,
                estimatedDistanceMeters = distance,
                lastSeenTimestamp = lastSeenTimestamp,
                isStale = isStale,
            )
        }
    }
}

/**
 * Log-distance path loss modeli kullanarak RSSI değerinden yaklaşık metre mesafesi
 * ve yakınlık etiketi hesaplar.
 */
object RssiDistanceEstimator {

    private const val DEFAULT_TX_POWER_AT_1M = -59.0
    private const val DEFAULT_PATH_LOSS_EXPONENT = 2.5
    private const val MIN_DISTANCE_METERS = 0.1
    private const val MAX_DISTANCE_METERS = 100.0
    private const val NEAR_RSSI_THRESHOLD = -65
    private const val MEDIUM_RSSI_THRESHOLD = -82

    fun estimateDistanceMeters(
        rssi: Int,
        txPowerAt1m: Double = DEFAULT_TX_POWER_AT_1M,
        pathLossExponent: Double = DEFAULT_PATH_LOSS_EXPONENT,
    ): Double {
        val exponent = (txPowerAt1m - rssi) / (10.0 * pathLossExponent)
        val rawMeters = 10.0.pow(exponent).coerceIn(MIN_DISTANCE_METERS, MAX_DISTANCE_METERS)
        return (rawMeters * 10.0).roundToInt() / 10.0
    }

    fun classifyProximity(rssi: Int): ProximityLabel = when {
        rssi >= NEAR_RSSI_THRESHOLD -> ProximityLabel.NEAR
        rssi >= MEDIUM_RSSI_THRESHOLD -> ProximityLabel.MEDIUM
        else -> ProximityLabel.FAR
    }
}
