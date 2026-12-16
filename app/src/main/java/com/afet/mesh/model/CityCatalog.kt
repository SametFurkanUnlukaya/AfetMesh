package com.afet.mesh.model

import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Türkiye'deki 81 il ve Ulusal (0) kodunu temsil eden il katalog kaydı.
 */
data class CityInfo(
    val plateCode: Int,
    val name: String,
    val latitude: Double,
    val longitude: Double,
) {
    val displayLabel: String
        get() = if (plateCode == 0) name else "${plateCode.toString().padStart(2, '0')} $name"
}

/**
 * Türkiye'nin 81 ilini plaka kodu (1..81) ve koordinatlarıyla sunan çevrimdışı şehir kataloğu.
 * `plateCode = 0` Ulusal (Tüm Şehirler) modu içindir.
 */
object CityCatalog {

    const val NATIONAL_CODE: Int = 0
    const val MIN_PROVINCE_CODE: Int = 1
    const val MAX_PROVINCE_CODE: Int = 81
    const val DEFAULT_CITY_CODE: Int = 34 // İstanbul

    val NATIONAL: CityInfo = CityInfo(
        plateCode = NATIONAL_CODE,
        name = "Ulusal (Tüm Şehirler)",
        latitude = 39.9208,
        longitude = 32.8541,
    )

    val cities: List<CityInfo> = listOf(
        CityInfo(1, "Adana", 37.0000, 35.3213),
        CityInfo(2, "Adıyaman", 37.7648, 38.2786),
        CityInfo(3, "Afyonkarahisar", 38.7507, 30.5567),
        CityInfo(4, "Ağrı", 39.7191, 43.0503),
        CityInfo(5, "Amasya", 40.6499, 35.8353),
        CityInfo(6, "Ankara", 39.9334, 32.8597),
        CityInfo(7, "Antalya", 36.8969, 30.7133),
        CityInfo(8, "Artvin", 41.1828, 41.8183),
        CityInfo(9, "Aydın", 37.8560, 27.8416),
        CityInfo(10, "Balıkesir", 39.6484, 27.8826),
        CityInfo(11, "Bilecik", 40.1501, 29.9833),
        CityInfo(12, "Bingöl", 38.8855, 40.4966),
        CityInfo(13, "Bitlis", 38.4006, 42.1095),
        CityInfo(14, "Bolu", 40.7392, 31.6089),
        CityInfo(15, "Burdur", 37.7269, 30.2889),
        CityInfo(16, "Bursa", 40.1885, 29.0610),
        CityInfo(17, "Çanakkale", 40.1553, 26.4142),
        CityInfo(18, "Çankırı", 40.6013, 33.6134),
        CityInfo(19, "Çorum", 40.5506, 34.9556),
        CityInfo(20, "Denizli", 37.7765, 29.0864),
        CityInfo(21, "Diyarbakır", 37.9144, 40.2306),
        CityInfo(22, "Edirne", 41.6771, 26.5557),
        CityInfo(23, "Elazığ", 38.6810, 39.2264),
        CityInfo(24, "Erzincan", 39.7500, 39.5000),
        CityInfo(25, "Erzurum", 39.9043, 41.2679),
        CityInfo(26, "Eskişehir", 39.7767, 30.5206),
        CityInfo(27, "Gaziantep", 37.0662, 37.3833),
        CityInfo(28, "Giresun", 40.9128, 38.3895),
        CityInfo(29, "Gümüşhane", 40.4603, 39.4814),
        CityInfo(30, "Hakkari", 37.5833, 43.7333),
        CityInfo(31, "Hatay", 36.2021, 36.1604),
        CityInfo(32, "Isparta", 37.7648, 30.5566),
        CityInfo(33, "Mersin", 36.8121, 34.6415),
        CityInfo(34, "İstanbul", 41.0082, 28.9784),
        CityInfo(35, "İzmir", 38.4237, 27.1428),
        CityInfo(36, "Kars", 40.6013, 43.0975),
        CityInfo(37, "Kastamonu", 41.3887, 33.7827),
        CityInfo(38, "Kayseri", 38.7312, 35.4787),
        CityInfo(39, "Kırklareli", 41.7333, 27.2167),
        CityInfo(40, "Kırşehir", 39.1425, 34.1709),
        CityInfo(41, "Kocaeli", 40.8533, 29.8815),
        CityInfo(42, "Konya", 37.8714, 32.4846),
        CityInfo(43, "Kütahya", 39.4167, 29.9833),
        CityInfo(44, "Malatya", 38.3552, 38.3095),
        CityInfo(45, "Manisa", 38.6191, 27.4289),
        CityInfo(46, "Kahramanmaraş", 37.5858, 36.9371),
        CityInfo(47, "Mardin", 37.3212, 40.7245),
        CityInfo(48, "Muğla", 37.2153, 28.3636),
        CityInfo(49, "Muş", 38.9462, 41.7539),
        CityInfo(50, "Nevşehir", 38.6244, 34.7239),
        CityInfo(51, "Niğde", 37.9667, 34.6833),
        CityInfo(52, "Ordu", 40.9839, 37.8764),
        CityInfo(53, "Rize", 41.0201, 40.5234),
        CityInfo(54, "Sakarya", 40.7569, 30.3783),
        CityInfo(55, "Samsun", 41.2867, 36.3300),
        CityInfo(56, "Siirt", 37.9333, 41.9500),
        CityInfo(57, "Sinop", 42.0231, 35.1531),
        CityInfo(58, "Sivas", 39.7477, 37.0179),
        CityInfo(59, "Tekirdağ", 40.9833, 27.5167),
        CityInfo(60, "Tokat", 40.3167, 36.5500),
        CityInfo(61, "Trabzon", 41.0015, 39.7178),
        CityInfo(62, "Tunceli", 39.1079, 39.5401),
        CityInfo(63, "Şanlıurfa", 37.1591, 38.7969),
        CityInfo(64, "Uşak", 38.6823, 29.4082),
        CityInfo(65, "Van", 38.4891, 43.4089),
        CityInfo(66, "Yozgat", 39.8181, 34.8147),
        CityInfo(67, "Zonguldak", 41.4564, 31.7987),
        CityInfo(68, "Aksaray", 38.3687, 34.0370),
        CityInfo(69, "Bayburt", 40.2552, 40.2249),
        CityInfo(70, "Karaman", 37.1759, 33.2287),
        CityInfo(71, "Kırıkkale", 39.8468, 33.5153),
        CityInfo(72, "Batman", 37.8812, 41.1351),
        CityInfo(73, "Şırnak", 37.5164, 42.4611),
        CityInfo(74, "Bartın", 41.6344, 32.3375),
        CityInfo(75, "Ardahan", 41.1105, 42.7022),
        CityInfo(76, "Iğdır", 39.9167, 44.0333),
        CityInfo(77, "Yalova", 40.6500, 29.2667),
        CityInfo(78, "Karabük", 41.2061, 32.6204),
        CityInfo(79, "Kilis", 36.7184, 37.1212),
        CityInfo(80, "Osmaniye", 37.0742, 36.2478),
        CityInfo(81, "Düzce", 40.8438, 31.1565),
    )

    private val byPlateCode: Map<Int, CityInfo> =
        (listOf(NATIONAL) + cities).associateBy(CityInfo::plateCode)

    private val byNormalizedName: Map<String, CityInfo> =
        cities.associateBy { normalize(it.name) }

    fun findByCode(plateCode: Int): CityInfo? = byPlateCode[plateCode]

    fun getName(plateCode: Int): String = findByCode(plateCode)?.name ?: "Bilinmeyen ($plateCode)"

    fun formatLabel(plateCode: Int): String =
        findByCode(plateCode)?.displayLabel ?: "Şehir #$plateCode"

    /**
     * Geocoder'dan gelen il adını (örn. "Istanbul", "Ankara Province", "İçel") normalize ederek
     * eşleşen il kaydını döner.
     */
    fun findByName(rawName: String?): CityInfo? {
        if (rawName.isNullOrBlank()) return null
        val normalized = normalize(rawName)
        byNormalizedName[normalized]?.let { return it }

        if (normalized == "icel") return findByCode(33)
        if (normalized == "afyon") return findByCode(3)
        if (normalized == "maras") return findByCode(46)
        if (normalized == "urfa") return findByCode(63)
        if (normalized == "antep") return findByCode(27)
        if (normalized == "izmit") return findByCode(41)
        if (normalized == "adapazari") return findByCode(54)

        return cities.firstOrNull { city ->
            val key = normalize(city.name)
            normalized.contains(key) || key.contains(normalized)
        }
    }

    /**
     * İnternet ve Geocoder olmadığında verilen enlem/boylama en yakın Türkiye ilini
     * Haversine mesafesiyle çevrimdışı olarak bulur.
     */
    fun findNearestCity(latitude: Double, longitude: Double): CityInfo =
        cities.minBy { city ->
            haversineKm(latitude, longitude, city.latitude, city.longitude)
        }

    fun search(query: String, includeNational: Boolean = false): List<CityInfo> {
        val base = if (includeNational) listOf(NATIONAL) + cities else cities
        if (query.isBlank()) return base
        val trimmed = query.trim()
        val normQuery = normalize(trimmed)
        return base.filter { city ->
            city.plateCode.toString().padStart(2, '0').contains(trimmed) ||
                city.plateCode.toString() == trimmed ||
                normalize(city.name).contains(normQuery)
        }
    }

    private fun normalize(text: String): String {
        val lower = text.lowercase(Locale.forLanguageTag("tr-TR"))
            .replace("province", "")
            .replace("ili", "")
            .trim()
        return buildString(lower.length) {
            for (ch in lower) {
                when (ch) {
                    'ç' -> append('c')
                    'ğ' -> append('g')
                    'ı', 'İ', 'i' -> append('i')
                    'ö' -> append('o')
                    'ş' -> append('s')
                    'ü' -> append('u')
                    in 'a'..'z', in '0'..'9' -> append(ch)
                }
            }
        }
    }

    private fun haversineKm(lat1: Double, lon1: Double, lat2: Double, lon2: Double): Double {
        val earthRadiusKm = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) * sin(dLon / 2).pow(2)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return earthRadiusKm * c
    }
}
