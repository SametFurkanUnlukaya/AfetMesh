package com.afet.mesh.model

/**
 * Kan grubu enum karşılığı (0..7 arası tek byte olarak paketlenir).
 */
enum class BloodType(val code: Byte, val label: String) {
    A_POSITIVE(0, "A+"),
    A_NEGATIVE(1, "A-"),
    B_POSITIVE(2, "B+"),
    B_NEGATIVE(3, "B-"),
    AB_POSITIVE(4, "AB+"),
    AB_NEGATIVE(5, "AB-"),
    O_POSITIVE(6, "0+"),
    O_NEGATIVE(7, "0-");

    companion object {
        private val byCode = entries.associateBy(BloodType::code)

        /** Verilen [code] değerine karşılık gelen [BloodType] değerini döner, geçersizse null döner. */
        fun fromCode(code: Byte): BloodType? = byCode[code]
    }
}

/**
 * 1 Byte (8-bit bitmask) içine sığdırılan kritik hastalık / özel durum etiketleri.
 */
enum class MedicalCondition(val bitIndex: Int, val label: String) {
    HEART_VASCULAR(0, "Kalp/Damar"),
    ASTHMA_COPD(1, "Astım/KOAH"),
    DIABETES_INSULIN(2, "Diyabet/İnsülin"),
    EPILEPSY(3, "Epilepsi"),
    PHYSICAL_DISABILITY(4, "Fiziksel Engel"),
    REGULAR_MEDS_DIALYSIS(5, "Düzenli İlaç/Diyaliz"),
    HEARING_SPEECH_IMPAIRMENT(6, "İşitme/Konuşma Engeli"),
    PREGNANT_INFANT(7, "Hamile/Bebekli");

    val bitMask: Int
        get() = 1 shl bitIndex

    companion object {
        fun encodeFlags(conditions: Collection<MedicalCondition>): Int {
            var flags = 0
            for (condition in conditions) {
                flags = flags or condition.bitMask
            }
            return flags and 0xFF
        }

        fun decodeFlags(flags: Int): Set<MedicalCondition> {
            val masked = flags and 0xFF
            return entries.filterTo(LinkedHashSet()) { (masked and it.bitMask) != 0 }
        }
    }
}

/**
 * Standart Legacy BLE Advertising sınırına (maksimum 20 byte payload; toplam 31 byte hava çerçevesi:
 * 3B Flags + 4B UUID + 4B Service Data Header + 20B MeshPacket = 31B) tam sığacak şekilde
 * ikili (binary) formata sıkıştırılan İşbirlikçi BLE Topoloji uyumlu AfetMesh iletişim paketi.
 *
 * Byte yerleşimi (toplam 20 byte):
 * - `[0]`      : [packetType] (0x01 = WAKE_UP, 0x02 = VICTIM_DATA)
 * - `[1..4]`   : [deviceId] (4 karakterlik US-ASCII kısa cihaz kimliği)
 * - `[5]`      : [status] (0 = SAFE/RELAY_ONLY, 1 = TRAPPED_NEED_HELP)
 * - `[6]`      : [batteryLevel] (0..100 pil yüzdesi)
 * - `[7]`      : [bloodType] (0..7 arası [BloodType.code])
 * - `[8]`      : [hopCount] (0..10 arası sekme sayısı)
 * - `[9]`      : [cityCode] (0 = Ulusal/Tümü, 1..81 = Türkiye İl Plaka Kodu)
 * - `[10]`     : [medicalFlags] (0..255 arası 8-bit [MedicalCondition] bitmask)
 * - `[11..14]` : [firstHopRelayId] (kaynağı ilk yakalayan ara cihazın 4 karakterli US-ASCII ID'si, hop 0 iken "NONE")
 * - `[15]`     : [firstHopRssi] (signed 1 byte: -127..-1 dBm arası RSSI; hop 0 iken 0)
 * - `[16..19]` : [lastHopRelayId] (paketi en son ileten ara cihazın 4 karakterli US-ASCII ID'si, hop 0 iken "NONE")
 *
 * `WAKE_UP (0x01)` paketlerinde `[10]` byte'ı farklı anlam taşır:
 * - `[10]`     : [wakeUpWaveSeq] (`0..255` arası tarama/dalga sıra numarası; görevli her yeni
 *   tarama başlattığında artırılır, böylece kazazede yeni dalgada 45 sn beklemeden uyanır)
 *
 * `BEEP_REQUEST (0x03)` paketlerinde bazı alanların anlamı değişir:
 * - `[1..4]`   : Gönderenin cihaz ID'si (`START`/`STOP` için görevli, `SILENCED` için kazazede)
 * - `[5]`      : Komut (0 = durdur, 1 = başlat, 2 = kazazede susturdu / SILENCED)
 * - `[11..14]` : [targetDeviceId] — hedef cihaz ID'si (`START`/`STOP` için kazazede, `SILENCED` için görevli)
 * - `[15]`     : [beepSessionSeq] — oturum sıra numarası (`0..127`)
 * Aktarım sırasında `[11..15]` asla ezilmez; yalnızca `hopCount` ve `lastHopRelayId` güncellenir.
 */
data class MeshPacket(
    val packetType: Byte,
    val deviceId: String,
    val status: Byte,
    val batteryLevel: Byte,
    val bloodType: Byte,
    val hopCount: Byte,
    val cityCode: Int = CityCatalog.NATIONAL_CODE,
    val medicalFlags: Int = 0,
    val firstHopRelayId: String = NO_RELAY_ID,
    val firstHopRssi: Int = 0,
    val lastHopRelayId: String = NO_RELAY_ID,
) {
    init {
        require(
            packetType == PACKET_TYPE_WAKE_UP ||
                packetType == PACKET_TYPE_VICTIM_DATA ||
                packetType == PACKET_TYPE_BEEP_REQUEST,
        ) {
            "Geçersiz packetType: $packetType. Beklenen: $PACKET_TYPE_WAKE_UP, $PACKET_TYPE_VICTIM_DATA veya $PACKET_TYPE_BEEP_REQUEST"
        }
        require(isValidAsciiId(deviceId)) {
            "deviceId tam olarak $DEVICE_ID_LENGTH adet yazdırılabilir ASCII karakter olmalıdır: '$deviceId'"
        }
        if (packetType == PACKET_TYPE_BEEP_REQUEST) {
            require(
                status == BEEP_COMMAND_STOP ||
                    status == BEEP_COMMAND_START ||
                    status == BEEP_COMMAND_SILENCED,
            ) {
                "Geçersiz BEEP status: $status. Beklenen: $BEEP_COMMAND_STOP, $BEEP_COMMAND_START veya $BEEP_COMMAND_SILENCED"
            }
        } else {
            require(status == STATUS_SAFE_RELAY_ONLY || status == STATUS_TRAPPED_NEED_HELP) {
                "Geçersiz status: $status. Beklenen: $STATUS_SAFE_RELAY_ONLY veya $STATUS_TRAPPED_NEED_HELP"
            }
        }
        require(batteryLevel in 0..100) {
            "batteryLevel 0..100 aralığında olmalıdır: $batteryLevel"
        }
        require(bloodType in 0..7) {
            "bloodType 0..7 aralığında olmalıdır: $bloodType"
        }
        require(hopCount in 0..MAX_HOP_COUNT) {
            "hopCount 0..$MAX_HOP_COUNT aralığında olmalıdır: $hopCount"
        }
        require(cityCode in CityCatalog.NATIONAL_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            "cityCode 0..81 aralığında olmalıdır: $cityCode"
        }
        require(medicalFlags in 0..0xFF) {
            "medicalFlags 0..255 aralığında olmalıdır: $medicalFlags"
        }
        require(isValidAsciiId(firstHopRelayId)) {
            "firstHopRelayId tam olarak $DEVICE_ID_LENGTH adet yazdırılabilir ASCII karakter olmalıdır: '$firstHopRelayId'"
        }
        if (packetType == PACKET_TYPE_BEEP_REQUEST) {
            require(firstHopRssi in 0..MAX_BEEP_SESSION_SEQ) {
                "beepSessionSeq 0..$MAX_BEEP_SESSION_SEQ aralığında olmalıdır: $firstHopRssi"
            }
        } else {
            require(firstHopRssi in MIN_SIGNED_RSSI..0) {
                "firstHopRssi $MIN_SIGNED_RSSI..0 aralığında olmalıdır: $firstHopRssi"
            }
        }
        require(isValidAsciiId(lastHopRelayId)) {
            "lastHopRelayId tam olarak $DEVICE_ID_LENGTH adet yazdırılabilir ASCII karakter olmalıdır: '$lastHopRelayId'"
        }
    }

    val bloodTypeEnum: BloodType
        get() = requireNotNull(BloodType.fromCode(bloodType))

    val isWakeUp: Boolean
        get() = packetType == PACKET_TYPE_WAKE_UP

    val isVictimData: Boolean
        get() = packetType == PACKET_TYPE_VICTIM_DATA

    val isTrapped: Boolean
        get() = status == STATUS_TRAPPED_NEED_HELP

    val isBeepRequest: Boolean
        get() = packetType == PACKET_TYPE_BEEP_REQUEST

    /** WAKE_UP paketinin `[10]` byte'ında taşınan dalga sıra numarası (`0..255`). */
    val wakeUpWaveSeq: Int
        get() = if (isWakeUp) (medicalFlags and 0xFF) else 0

    /** BEEP_REQUEST paketinde düdük çalması istenen hedef cihaz ID'si; diğer paketlerde `null`. */
    val targetDeviceId: String?
        get() = if (isBeepRequest) firstHopRelayId else null

    /** BEEP_REQUEST paketinde `true` = düdüğü başlat, `false` = durdur/susturuldu. */
    val isBeepStart: Boolean
        get() = isBeepRequest && status == BEEP_COMMAND_START

    /** BEEP_REQUEST paketinde görevlinin gönderdiği durdurma komutu (`0x00`). */
    val isBeepStop: Boolean
        get() = isBeepRequest && status == BEEP_COMMAND_STOP

    /** BEEP_REQUEST paketinde kazazedenin gönderdiği susturma geri bildirimi (`0x02`). */
    val isBeepSilenced: Boolean
        get() = isBeepRequest && status == BEEP_COMMAND_SILENCED

    /** BEEP_REQUEST paketinin `[15]` byte'ında taşınan oturum sıra numarası (`0..127`). */
    val beepSessionSeq: Int
        get() = if (isBeepRequest) firstHopRssi else 0

    val medicalConditions: Set<MedicalCondition>
        get() = MedicalCondition.decodeFlags(medicalFlags)

    val medicalConditionCount: Int
        get() = Integer.bitCount(medicalFlags and 0xFF)

    val hasCriticalMedicalCondition: Boolean
        get() = (medicalFlags and 0xFF) != 0

    /**
     * Paketi bir sonraki cihaza aktarmak (relay) için [hopCount] değerini 1 artırır ve
     * İşbirlikçi Topoloji Haritalama için ilk/son aktarım düğümü bilgilerini günceller.
     *
     * - `hopCount == 0` olan bir paket ilk kez aktarılıyorsa (`hopCount` 1 oluyorsa):
     *   [firstHopRelayId], [firstHopRssi] (`-127..-1` dBm) ve [lastHopRelayId] set edilir.
     * - `hopCount >= 1` olan bir paket tekrar aktarılıyorsa:
     *   [firstHopRelayId] ve [firstHopRssi] korunur (ezilmez), yalnızca [lastHopRelayId] ve `hopCount` güncellenir.
     * - Maksimum sekme sınırına ([MAX_HOP_COUNT]) ulaşıldıysa `null` döner.
     */
    fun nextHop(relayDeviceId: String, measuredRssi: Int): MeshPacket? {
        if (hopCount >= MAX_HOP_COUNT) return null
        val nextHopCount = (hopCount + 1).toByte()
        if (isBeepRequest) {
            // Hedef ID [11..14] alanında taşındığı için ilk-sekme alanları ezilmez
            return copy(
                hopCount = nextHopCount,
                lastHopRelayId = relayDeviceId,
            )
        }
        return if (hopCount == 0.toByte()) {
            copy(
                hopCount = nextHopCount,
                firstHopRelayId = relayDeviceId,
                firstHopRssi = measuredRssi.coerceIn(MIN_SIGNED_RSSI, MAX_SIGNED_RSSI),
                lastHopRelayId = relayDeviceId,
            )
        } else {
            copy(
                hopCount = nextHopCount,
                lastHopRelayId = relayDeviceId,
            )
        }
    }

    /**
     * Paketi BLE Advertising payload sınırına (20 byte) tam sığan [ByteArray]'e dönüştürür.
     */
    fun toByteArray(): ByteArray {
        val deviceIdBytes = deviceId.toByteArray(Charsets.US_ASCII)
        val firstHopRelayBytes = firstHopRelayId.toByteArray(Charsets.US_ASCII)
        val lastHopRelayBytes = lastHopRelayId.toByteArray(Charsets.US_ASCII)

        check(
            deviceIdBytes.size == DEVICE_ID_LENGTH &&
                firstHopRelayBytes.size == DEVICE_ID_LENGTH &&
                lastHopRelayBytes.size == DEVICE_ID_LENGTH,
        ) {
            "Tüm ID alanlarının ASCII uzunluğu $DEVICE_ID_LENGTH byte olmalıdır."
        }

        val buffer = ByteArray(PACKET_SIZE_BYTES)
        buffer[0] = packetType
        deviceIdBytes.copyInto(buffer, destinationOffset = 1)
        buffer[5] = status
        buffer[6] = batteryLevel
        buffer[7] = bloodType
        buffer[8] = hopCount
        buffer[9] = (cityCode and 0xFF).toByte()
        buffer[10] = (medicalFlags and 0xFF).toByte()
        firstHopRelayBytes.copyInto(buffer, destinationOffset = 11)
        buffer[15] = firstHopRssi.toByte()
        lastHopRelayBytes.copyInto(buffer, destinationOffset = 16)

        check(buffer.size <= MAX_PAYLOAD_BYTES)
        return buffer
    }

    companion object {
        const val MAX_PAYLOAD_BYTES: Int = 20
        const val PACKET_SIZE_BYTES: Int = 20
        const val DEVICE_ID_LENGTH: Int = 4
        const val MAX_HOP_COUNT: Byte = 10

        const val NO_RELAY_ID: String = "NONE"
        const val MIN_SIGNED_RSSI: Int = -127
        const val MAX_SIGNED_RSSI: Int = -1

        const val PACKET_TYPE_WAKE_UP: Byte = 0x01
        const val PACKET_TYPE_VICTIM_DATA: Byte = 0x02
        const val PACKET_TYPE_BEEP_REQUEST: Byte = 0x03

        const val BEEP_COMMAND_STOP: Byte = 0x00
        const val BEEP_COMMAND_START: Byte = 0x01
        const val BEEP_COMMAND_SILENCED: Byte = 0x02
        const val MAX_BEEP_SESSION_SEQ: Int = 127
        const val MAX_WAKE_UP_WAVE_SEQ: Int = 255

        const val STATUS_SAFE_RELAY_ONLY: Byte = 0x00
        const val STATUS_TRAPPED_NEED_HELP: Byte = 0x01

        private fun isValidAsciiId(value: String): Boolean =
            value.length == DEVICE_ID_LENGTH && value.all { it.code in 0x20..0x7E }

        /**
         * Görevlinin başlattığı yeni tarama dalgasını temsil eden `WAKE_UP (0x01)` paketi oluşturur.
         * `[10]` byte'ında [waveSeq] (`0..255`) taşınır.
         */
        fun wakeUp(
            rescuerDeviceId: String,
            cityCode: Int,
            batteryLevel: Int,
            bloodType: Byte = 0,
            waveSeq: Int = 0,
        ): MeshPacket = MeshPacket(
            packetType = PACKET_TYPE_WAKE_UP,
            deviceId = rescuerDeviceId,
            status = STATUS_SAFE_RELAY_ONLY,
            batteryLevel = batteryLevel.coerceIn(0, 100).toByte(),
            bloodType = bloodType,
            hopCount = 0,
            cityCode = cityCode,
            medicalFlags = waveSeq and 0xFF,
        )

        /**
         * Görevlinin seçtiği [targetDeviceId] cihazında uzaktan düdük başlatan/durduran
         * `BEEP_REQUEST` paketi oluşturur.
         */
        fun beepRequest(
            rescuerDeviceId: String,
            targetDeviceId: String,
            start: Boolean,
            cityCode: Int,
            batteryLevel: Int,
            sessionSeq: Int = 0,
        ): MeshPacket = MeshPacket(
            packetType = PACKET_TYPE_BEEP_REQUEST,
            deviceId = rescuerDeviceId,
            status = if (start) BEEP_COMMAND_START else BEEP_COMMAND_STOP,
            batteryLevel = batteryLevel.coerceIn(0, 100).toByte(),
            bloodType = 0,
            hopCount = 0,
            cityCode = cityCode,
            medicalFlags = 0,
            firstHopRelayId = targetDeviceId,
            firstHopRssi = sessionSeq.coerceIn(0, MAX_BEEP_SESSION_SEQ),
            lastHopRelayId = NO_RELAY_ID,
        )

        /**
         * Kazazede uzaktan düdüğü susturduğunda görevliye iletilecek `BEEP_COMMAND_SILENCED`
         * geri bildirim paketini oluşturur.
         */
        fun beepSilenced(
            victimDeviceId: String,
            rescuerDeviceId: String,
            sessionSeq: Int,
            cityCode: Int,
            batteryLevel: Int,
        ): MeshPacket = MeshPacket(
            packetType = PACKET_TYPE_BEEP_REQUEST,
            deviceId = victimDeviceId,
            status = BEEP_COMMAND_SILENCED,
            batteryLevel = batteryLevel.coerceIn(0, 100).toByte(),
            bloodType = 0,
            hopCount = 0,
            cityCode = cityCode,
            medicalFlags = 0,
            firstHopRelayId = rescuerDeviceId,
            firstHopRssi = sessionSeq.coerceIn(0, MAX_BEEP_SESSION_SEQ),
            lastHopRelayId = NO_RELAY_ID,
        )

        /**
         * BLE üzerinden alınan [bytes] dizisini doğrular ve [MeshPacket] nesnesine çözer.
         * Geçersiz uzunluk veya alan değeri durumunda [IllegalArgumentException] fırlatır.
         */
        fun fromByteArray(bytes: ByteArray): MeshPacket {
            require(bytes.size == PACKET_SIZE_BYTES && bytes.size <= MAX_PAYLOAD_BYTES) {
                "Geçersiz paket uzunluğu: ${bytes.size} byte. Beklenen: $PACKET_SIZE_BYTES byte (maksimum $MAX_PAYLOAD_BYTES byte)."
            }

            val packetType = bytes[0]
            val deviceId = String(bytes, 1, DEVICE_ID_LENGTH, Charsets.US_ASCII)
            val status = bytes[5]
            val batteryLevel = bytes[6]
            val bloodType = bytes[7]
            val hopCount = bytes[8]
            val cityCode = bytes[9].toInt() and 0xFF
            val medicalFlags = bytes[10].toInt() and 0xFF
            val firstHopRelayId = String(bytes, 11, DEVICE_ID_LENGTH, Charsets.US_ASCII)
            val firstHopRssi = bytes[15].toInt()
            val lastHopRelayId = String(bytes, 16, DEVICE_ID_LENGTH, Charsets.US_ASCII)

            return MeshPacket(
                packetType = packetType,
                deviceId = deviceId,
                status = status,
                batteryLevel = batteryLevel,
                bloodType = bloodType,
                hopCount = hopCount,
                cityCode = cityCode,
                medicalFlags = medicalFlags,
                firstHopRelayId = firstHopRelayId,
                firstHopRssi = firstHopRssi,
                lastHopRelayId = lastHopRelayId,
            )
        }

        /**
         * [fromByteArray] ile aynı çözümlemeyi yapar, ancak bozuk veya yabancı BLE paketlerinde
         * istisna fırlatmak yerine `null` döner.
         */
        fun fromByteArrayOrNull(bytes: ByteArray): MeshPacket? =
            runCatching { fromByteArray(bytes) }.getOrNull()
    }
}
