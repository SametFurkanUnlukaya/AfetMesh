package com.afet.mesh.power

import android.content.Context
import android.content.SharedPreferences
import com.afet.mesh.model.BloodType
import com.afet.mesh.model.CityCatalog
import com.afet.mesh.model.MedicalCondition
import com.afet.mesh.model.MeshPacket
import java.security.SecureRandom
import java.util.Random
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Kullanıcının cihazda kalıcı olarak saklanan kimlik, şehir, sağlık ve afet durum profili.
 */
data class UserProfile(
    val deviceId: String,
    val fullName: String,
    val bloodType: BloodType,
    val cityCode: Int,
    val medicalFlags: Int,
    val status: Byte,
    val hasUserSelectedStatus: Boolean,
    val hasSavedProfile: Boolean = false,
) {
    val cityName: String
        get() = CityCatalog.getName(cityCode)

    val cityDisplayLabel: String
        get() = CityCatalog.formatLabel(cityCode)

    val medicalConditions: Set<MedicalCondition>
        get() = MedicalCondition.decodeFlags(medicalFlags)
}

/**
 * Kullanıcının kalıcı 4 karakterlik `deviceId` bilgisini, Ad-Soyad, Kan Grubu (0..7),
 * Kayıtlı İl Kodu (1..81), 8-bit Hastalık Bitmask'ı, 24 saatlik şehir kontrol zamanını,
 * son seçilen çalışma modunu ve Görevli oturum tercihlerini yönetir.
 */
class UserPrefs(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val lock = Any()
    private val _profileFlow = MutableStateFlow(loadProfile())

    /** Profil değişikliklerini UI ve servis katmanına reaktif olarak yayınlar. */
    val profileFlow: StateFlow<UserProfile> = _profileFlow.asStateFlow()

    fun getOrCreateDeviceId(): String = synchronized(lock) {
        val existing = prefs.getString(KEY_DEVICE_ID, null)
        if (isValidDeviceId(existing)) {
            return existing!!
        }
        val generated = generateRandomDeviceId()
        prefs.edit().putString(KEY_DEVICE_ID, generated).apply()
        refreshFlowLocked()
        generated
    }

    fun getFullName(): String = synchronized(lock) {
        prefs.getString(KEY_FULL_NAME, "").orEmpty()
    }

    fun setFullName(name: String) = synchronized(lock) {
        prefs.edit().putString(KEY_FULL_NAME, name.trim()).apply()
        refreshFlowLocked()
    }

    fun getBloodType(): BloodType = synchronized(lock) {
        val rawCode = prefs.getInt(KEY_BLOOD_TYPE, DEFAULT_BLOOD_TYPE.code.toInt()).toByte()
        BloodType.fromCode(rawCode) ?: DEFAULT_BLOOD_TYPE
    }

    fun setBloodType(bloodType: BloodType) = synchronized(lock) {
        prefs.edit().putInt(KEY_BLOOD_TYPE, bloodType.code.toInt()).apply()
        refreshFlowLocked()
    }

    fun getCityCode(): Int = synchronized(lock) {
        val raw = prefs.getInt(KEY_CITY_CODE, CityCatalog.DEFAULT_CITY_CODE)
        if (raw in CityCatalog.MIN_PROVINCE_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            raw
        } else {
            CityCatalog.DEFAULT_CITY_CODE
        }
    }

    fun setCityCode(cityCode: Int) = synchronized(lock) {
        require(cityCode in CityCatalog.MIN_PROVINCE_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            "Kazazede kayıtlı şehri 1..81 aralığında olmalıdır: $cityCode"
        }
        prefs.edit().putInt(KEY_CITY_CODE, cityCode).apply()
        refreshFlowLocked()
    }

    fun getMedicalFlags(): Int = synchronized(lock) {
        prefs.getInt(KEY_MEDICAL_FLAGS, 0) and 0xFF
    }

    fun setMedicalFlags(flags: Int) = synchronized(lock) {
        prefs.edit().putInt(KEY_MEDICAL_FLAGS, flags and 0xFF).apply()
        refreshFlowLocked()
    }

    /** Tüm profil alanlarını tek seferde kaydeder ve profilin oluşturulduğunu işaretler. */
    fun saveProfile(
        fullName: String,
        bloodType: BloodType,
        cityCode: Int,
        medicalFlags: Int,
    ) = synchronized(lock) {
        require(cityCode in CityCatalog.MIN_PROVINCE_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            "Kazazede kayıtlı şehri 1..81 aralığında olmalıdır: $cityCode"
        }
        prefs.edit()
            .putString(KEY_FULL_NAME, fullName.trim())
            .putInt(KEY_BLOOD_TYPE, bloodType.code.toInt())
            .putInt(KEY_CITY_CODE, cityCode)
            .putInt(KEY_MEDICAL_FLAGS, medicalFlags and 0xFF)
            .putBoolean(KEY_HAS_SAVED_PROFILE, true)
            .apply()
        refreshFlowLocked()
    }

    fun hasSavedProfile(): Boolean = synchronized(lock) {
        prefs.getBoolean(KEY_HAS_SAVED_PROFILE, false) || getFullName().isNotBlank()
    }

    fun getUserStatus(): Byte = synchronized(lock) {
        val raw = prefs.getInt(KEY_USER_STATUS, MeshPacket.STATUS_SAFE_RELAY_ONLY.toInt()).toByte()
        if (raw == MeshPacket.STATUS_TRAPPED_NEED_HELP) {
            MeshPacket.STATUS_TRAPPED_NEED_HELP
        } else {
            MeshPacket.STATUS_SAFE_RELAY_ONLY
        }
    }

    fun setUserStatus(status: Byte) = synchronized(lock) {
        require(
            status == MeshPacket.STATUS_SAFE_RELAY_ONLY ||
                    status == MeshPacket.STATUS_TRAPPED_NEED_HELP,
        ) {
            "Geçersiz kullanıcı durumu: $status"
        }
        prefs.edit()
            .putInt(KEY_USER_STATUS, status.toInt())
            .putBoolean(KEY_HAS_SELECTED_STATUS, true)
            .apply()
        refreshFlowLocked()
    }

    fun hasUserSelectedStatus(): Boolean = synchronized(lock) {
        prefs.getBoolean(KEY_HAS_SELECTED_STATUS, false)
    }

    fun resetStatusSelection() = synchronized(lock) {
        prefs.edit()
            .putInt(KEY_USER_STATUS, MeshPacket.STATUS_SAFE_RELAY_ONLY.toInt())
            .putBoolean(KEY_HAS_SELECTED_STATUS, false)
            .apply()
        refreshFlowLocked()
    }

    fun getLastCityCheckTimestampMs(): Long = synchronized(lock) {
        prefs.getLong(KEY_LAST_CITY_CHECK_MS, 0L)
    }

    fun setLastCityCheckTimestampMs(timestampMs: Long) = synchronized(lock) {
        prefs.edit().putLong(KEY_LAST_CITY_CHECK_MS, timestampMs).apply()
    }

    fun getRescuerOperationCityCode(): Int = synchronized(lock) {
        val raw = prefs.getInt(KEY_RESCUER_CITY_CODE, CityCatalog.DEFAULT_CITY_CODE)
        if (raw in CityCatalog.NATIONAL_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            raw
        } else {
            CityCatalog.DEFAULT_CITY_CODE
        }
    }

    fun setRescuerOperationCityCode(cityCode: Int) = synchronized(lock) {
        require(cityCode in CityCatalog.NATIONAL_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            "Operasyon şehri 0..81 aralığında olmalıdır: $cityCode"
        }
        prefs.edit().putInt(KEY_RESCUER_CITY_CODE, cityCode).apply()
    }

    fun isRescuerLoggedIn(): Boolean = synchronized(lock) {
        prefs.getBoolean(KEY_RESCUER_LOGGED_IN, false)
    }

    fun setRescuerLoggedIn(loggedIn: Boolean) = synchronized(lock) {
        prefs.edit().putBoolean(KEY_RESCUER_LOGGED_IN, loggedIn).apply()
    }

    fun getLastSelectedRole(): String? = synchronized(lock) {
        prefs.getString(KEY_LAST_SELECTED_ROLE, null)
    }

    fun setLastSelectedRole(role: String?) = synchronized(lock) {
        if (role == null) {
            prefs.edit().remove(KEY_LAST_SELECTED_ROLE).apply()
        } else {
            prefs.edit().putString(KEY_LAST_SELECTED_ROLE, role).apply()
        }
    }

    private fun loadProfile(): UserProfile = synchronized(lock) {
        val existingId = prefs.getString(KEY_DEVICE_ID, null)
        val deviceId = if (isValidDeviceId(existingId)) {
            existingId!!
        } else {
            generateRandomDeviceId().also { created ->
                prefs.edit().putString(KEY_DEVICE_ID, created).apply()
            }
        }
        val rawBlood = prefs.getInt(KEY_BLOOD_TYPE, DEFAULT_BLOOD_TYPE.code.toInt()).toByte()
        val rawStatus = prefs.getInt(KEY_USER_STATUS, MeshPacket.STATUS_SAFE_RELAY_ONLY.toInt()).toByte()
        val rawCity = prefs.getInt(KEY_CITY_CODE, CityCatalog.DEFAULT_CITY_CODE)
        val validCity = if (rawCity in CityCatalog.MIN_PROVINCE_CODE..CityCatalog.MAX_PROVINCE_CODE) {
            rawCity
        } else {
            CityCatalog.DEFAULT_CITY_CODE
        }
        val savedName = prefs.getString(KEY_FULL_NAME, "").orEmpty()

        UserProfile(
            deviceId = deviceId,
            fullName = savedName,
            bloodType = BloodType.fromCode(rawBlood) ?: DEFAULT_BLOOD_TYPE,
            cityCode = validCity,
            medicalFlags = prefs.getInt(KEY_MEDICAL_FLAGS, 0) and 0xFF,
            status = if (rawStatus == MeshPacket.STATUS_TRAPPED_NEED_HELP) {
                MeshPacket.STATUS_TRAPPED_NEED_HELP
            } else {
                MeshPacket.STATUS_SAFE_RELAY_ONLY
            },
            hasUserSelectedStatus = prefs.getBoolean(KEY_HAS_SELECTED_STATUS, false),
            hasSavedProfile = prefs.getBoolean(KEY_HAS_SAVED_PROFILE, false) || savedName.isNotBlank(),
        )
    }

    private fun refreshFlowLocked() {
        _profileFlow.value = loadProfile()
    }

    companion object {
        private const val PREFS_NAME = "afet_mesh_prefs"
        private const val KEY_DEVICE_ID = "device_id"
        private const val KEY_FULL_NAME = "full_name"
        private const val KEY_BLOOD_TYPE = "blood_type"
        private const val KEY_CITY_CODE = "city_code"
        private const val KEY_MEDICAL_FLAGS = "medical_flags"
        private const val KEY_HAS_SAVED_PROFILE = "has_saved_profile"
        private const val KEY_USER_STATUS = "user_status"
        private const val KEY_HAS_SELECTED_STATUS = "has_selected_status"
        private const val KEY_LAST_CITY_CHECK_MS = "last_city_check_ms"
        private const val KEY_RESCUER_CITY_CODE = "rescuer_city_code"
        private const val KEY_RESCUER_LOGGED_IN = "rescuer_logged_in"
        private const val KEY_LAST_SELECTED_ROLE = "last_selected_role"

        private val DEFAULT_BLOOD_TYPE = BloodType.A_POSITIVE
        private const val ALPHANUMERIC_CHARS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ"

        fun generateRandomDeviceId(random: Random = SecureRandom()): String = buildString(
            MeshPacket.DEVICE_ID_LENGTH,
        ) {
            repeat(MeshPacket.DEVICE_ID_LENGTH) {
                append(ALPHANUMERIC_CHARS[random.nextInt(ALPHANUMERIC_CHARS.length)])
            }
        }

        private fun isValidDeviceId(value: String?): Boolean {
            if (value == null || value.length != MeshPacket.DEVICE_ID_LENGTH) return false
            return value.all { it in ALPHANUMERIC_CHARS }
        }
    }
}