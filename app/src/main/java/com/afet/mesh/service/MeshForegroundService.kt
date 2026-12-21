package com.afet.mesh.service

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.afet.mesh.AfetMeshContainer
import com.afet.mesh.MainActivity
import com.afet.mesh.OperatingMode
import com.afet.mesh.R
import com.afet.mesh.ble.BleEngineState
import com.afet.mesh.model.MeshPacket
import com.afet.mesh.power.WhistleMode
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/**
 * Uygulama arka plandayken veya ekran kapalıyken BLE tarama ve TDM yayın döngüsünü
 * `connectedDevice` ön plan servisi olarak sürdüren Android Foreground Service.
 */
class MeshForegroundService : Service() {

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var coordinatorJob: Job? = null
    private var wakeUpCollectorJob: Job? = null
    private var remoteWhistleCollectorJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        AfetMeshContainer.initialize(applicationContext)
        createNotificationChannels()
        acquireWakeLock()
        startForegroundSafely(buildStatusNotification(statusLine = "AfetMesh servisi hazırlanıyor..."))
        AfetMeshContainer.batteryController.startMonitoring()
        startCoordination()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP_SERVICE -> {
                AfetMeshContainer.meshRouter.stop()
                AfetMeshContainer.setOperatingMode(OperatingMode.IDLE)
                stopForegroundSafely()
                stopSelf()
                return START_NOT_STICKY
            }

            ACTION_START_RESCUER_MODE -> {
                AfetMeshContainer.setOperatingMode(OperatingMode.RESCUER)
                AfetMeshContainer.meshRouter.start()
            }

            ACTION_TRIGGER_WAKE_UP -> {
                AfetMeshContainer.setOperatingMode(OperatingMode.RESCUER)
                AfetMeshContainer.meshRouter.start()
                val profile = AfetMeshContainer.userPrefs.profileFlow.value
                val opCity = AfetMeshContainer.userPrefs.getRescuerOperationCityCode()
                val wakeUpPacket = MeshPacket(
                    packetType = MeshPacket.PACKET_TYPE_WAKE_UP,
                    deviceId = profile.deviceId,
                    status = MeshPacket.STATUS_SAFE_RELAY_ONLY,
                    batteryLevel = AfetMeshContainer.batteryController.getBatteryPercentage(),
                    bloodType = profile.bloodType.code,
                    hopCount = 0,
                    cityCode = opCity,
                    medicalFlags = 0,
                )
                AfetMeshContainer.meshRouter.updateOwnPacket(wakeUpPacket)
            }

            ACTION_START_VICTIM_MODE, null -> {
                if (AfetMeshContainer.operatingMode.value == OperatingMode.IDLE) {
                    AfetMeshContainer.setOperatingMode(OperatingMode.VICTIM)
                }
                AfetMeshContainer.meshRouter.start()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        coordinatorJob?.cancel()
        wakeUpCollectorJob?.cancel()
        remoteWhistleCollectorJob?.cancel()
        AfetMeshContainer.meshRouter.stop()
        AfetMeshContainer.batteryController.stopMonitoring()
        releaseWakeLock()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun startCoordination() {
        val userPrefs = AfetMeshContainer.userPrefs
        val batteryController = AfetMeshContainer.batteryController
        val bleEngine = AfetMeshContainer.bleEngine
        val meshRouter = AfetMeshContainer.meshRouter

        coordinatorJob?.cancel()
        coordinatorJob = serviceScope.launch {
            combine(
                userPrefs.profileFlow,
                batteryController.batteryState,
                AfetMeshContainer.operatingMode,
                bleEngine.bleState,
                meshRouter.discoveredNodes,
            ) { profile, battery, mode, bleState, discoveredNodes ->
                val isRescuer = mode == OperatingMode.RESCUER
                val isSelfish = battery.isLowBatteryMode && !isRescuer

                bleEngine.updatePowerAndRolePolicy(
                    isLowBatteryMode = battery.isLowBatteryMode,
                    isRescuerMode = isRescuer,
                )
                meshRouter.setSelfishMode(isSelfish)

                val packet = if (isRescuer) {
                    MeshPacket(
                        packetType = MeshPacket.PACKET_TYPE_WAKE_UP,
                        deviceId = profile.deviceId,
                        status = MeshPacket.STATUS_SAFE_RELAY_ONLY,
                        batteryLevel = battery.effectiveLevelByte,
                        bloodType = profile.bloodType.code,
                        hopCount = 0,
                        cityCode = userPrefs.getRescuerOperationCityCode(),
                        medicalFlags = 0,
                    )
                } else {
                    MeshPacket(
                        packetType = MeshPacket.PACKET_TYPE_VICTIM_DATA,
                        deviceId = profile.deviceId,
                        status = profile.status,
                        batteryLevel = battery.effectiveLevelByte,
                        bloodType = profile.bloodType.code,
                        hopCount = 0,
                        cityCode = profile.cityCode,
                        medicalFlags = profile.medicalFlags,
                    )
                }
                meshRouter.updateOwnPacket(packet)

                buildStatusSummary(
                    mode = mode,
                    batteryPercent = battery.effectiveLevel,
                    isSelfish = isSelfish,
                    bleState = bleState,
                    discoveredCount = discoveredNodes.size,
                )
            }.collect { summary ->
                updateStatusNotification(summary)
            }
        }

        wakeUpCollectorJob?.cancel()
        wakeUpCollectorJob = serviceScope.launch {
            meshRouter.wakeUpEvents.collect { wakeUpPacket ->
                val isRescuer = AfetMeshContainer.operatingMode.value == OperatingMode.RESCUER
                if (!isRescuer && !userPrefs.hasUserSelectedStatus()) {
                    triggerWakeUpAlert(wakeUpPacket)
                }
            }
        }

        startRemoteWhistleNotifications()
    }

    private fun startRemoteWhistleNotifications() {
        val alarmController = AfetMeshContainer.alarmController
        remoteWhistleCollectorJob?.cancel()
        remoteWhistleCollectorJob = serviceScope.launch {
            combine(
                alarmController.whistleMode,
                alarmController.remoteWhistleRescuerId,
            ) { mode, rescuerId -> mode to rescuerId }
                .collect { (mode, rescuerId) ->
                    if (mode == WhistleMode.REMOTE) {
                        showRemoteWhistleNotification(rescuerId ?: "AFAD")
                    } else {
                        cancelNotificationSafely(NOTIFICATION_ID_REMOTE_WHISTLE)
                    }
                }
        }
    }

    private fun showRemoteWhistleNotification(rescuerId: String) {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_CODE_REMOTE_WHISTLE,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(this, CHANNEL_ID_WAKE_UP_ALERT)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("Kurtarma ekibi yakınınızda!")
            .setContentText("Görevli $rescuerId telefonunuzu çaldırıyor. Sesin yerini bulmalarına yardımcı olun.")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOnlyAlertOnce(true)
            .setSilent(true) // Ses zaten düdük olarak çalıyor
            .setContentIntent(pendingIntent)
            .build()
        postNotificationIfPermitted(NOTIFICATION_ID_REMOTE_WHISTLE, notification)
    }

    private fun cancelNotificationSafely(notificationId: Int) {
        try {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
            manager.cancel(notificationId)
        } catch (_: Exception) {
            // Yoksay
        }
    }

    private fun buildStatusSummary(
        mode: OperatingMode,
        batteryPercent: Int,
        isSelfish: Boolean,
        bleState: BleEngineState,
        discoveredCount: Int,
    ): String {
        val modeLabel = when (mode) {
            OperatingMode.RESCUER -> "Görevli Modu"
            OperatingMode.VICTIM -> "Kazazede Modu"
            OperatingMode.IDLE -> "Bekleme"
        }
        val stateLabel = when (bleState) {
            is BleEngineState.Active -> when {
                isSelfish -> "Bencil Mod (Tarama Kapalı)"
                bleState.isScanning && bleState.isAdvertising -> "Mesh Aktif"
                bleState.isAdvertising -> "Yayın Aktif"
                else -> "Dinleniyor"
            }
            BleEngineState.BluetoothDisabled -> "Bluetooth Kapalı"
            is BleEngineState.PermissionMissing -> "BLE İzni Bekleniyor"
            is BleEngineState.HardwareUnsupported -> "BLE Desteklenmiyor"
            is BleEngineState.Error -> "BLE Hatası"
            BleEngineState.Idle -> "Hazır"
        }
        return "$modeLabel • $stateLabel • Pil %$batteryPercent • Düğüm: $discoveredCount"
    }

    private fun triggerWakeUpAlert(wakeUpPacket: MeshPacket) {
        triggerEmergencyVibration()

        val alertIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                Intent.FLAG_ACTIVITY_SINGLE_TOP or
                Intent.FLAG_ACTIVITY_CLEAR_TOP
            putExtra(EXTRA_WAKE_UP_ALERT, true)
            putExtra(EXTRA_WAKE_UP_SENDER_ID, wakeUpPacket.deviceId)
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_CODE_WAKE_UP_ALERT,
            alertIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val notification = NotificationCompat.Builder(this, CHANNEL_ID_WAKE_UP_ALERT)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("ACİL DURUM: Arama Kurtarma Sinyali!")
            .setContentText(
                "Yakındaki kurtarma ekibi (${wakeUpPacket.deviceId}) WAKE_UP sinyali gönderdi. Durumunuzu seçin!",
            )
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setAutoCancel(true)
            .setFullScreenIntent(pendingIntent, true)
            .setContentIntent(pendingIntent)
            .build()

        postNotificationIfPermitted(NOTIFICATION_ID_WAKE_UP_ALERT, notification)
    }

    @SuppressLint("MissingPermission")
    private fun triggerEmergencyVibration() {
        try {
            val pattern = longArrayOf(0L, 450L, 200L, 450L, 200L, 700L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val vibratorManager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
                vibratorManager?.defaultVibrator?.vibrate(
                    VibrationEffect.createWaveform(pattern, -1),
                )
            } else {
                @Suppress("DEPRECATION")
                val vibrator = getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
                vibrator?.vibrate(VibrationEffect.createWaveform(pattern, -1))
            }
        } catch (_: SecurityException) {
            // Titreşim izni yoksa sessizce yoksay
        } catch (_: Exception) {
            // Donanım hatasında uygulamayı çökertme
        }
    }

    private fun buildStatusNotification(statusLine: String): Notification {
        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            REQUEST_CODE_OPEN_APP,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return NotificationCompat.Builder(this, CHANNEL_ID_MESH_STATUS)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle("AfetMesh BLE Ağı Aktif")
            .setContentText(statusLine)
            .setStyle(NotificationCompat.BigTextStyle().bigText(statusLine))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .setContentIntent(pendingIntent)
            .build()
    }

    private fun updateStatusNotification(statusLine: String) {
        postNotificationIfPermitted(NOTIFICATION_ID_MESH, buildStatusNotification(statusLine))
    }

    @SuppressLint("MissingPermission")
    private fun postNotificationIfPermitted(notificationId: Int, notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        try {
            manager.notify(notificationId, notification)
        } catch (_: SecurityException) {
            // Bildirim izni geri alınmışsa çökme
        }
    }

    private fun startForegroundSafely(notification: Notification) {
        val foregroundType = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
        } else {
            0
        }
        try {
            ServiceCompat.startForeground(this, NOTIFICATION_ID_MESH, notification, foregroundType)
        } catch (_: SecurityException) {
            stopSelf()
        } catch (_: Exception) {
            stopSelf()
        }
    }

    private fun stopForegroundSafely() {
        try {
            ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        } catch (_: Exception) {
            // Yoksay
        }
    }

    private fun createNotificationChannels() {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return

        val statusChannel = NotificationChannel(
            CHANNEL_ID_MESH_STATUS,
            "AfetMesh Arka Plan Ağı",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Enkaz altı BLE Mesh tarama ve yayın durumunu gösterir."
            setShowBadge(false)
        }

        val alarmSound = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
            ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
        val audioAttributes = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

        val wakeUpChannel = NotificationChannel(
            CHANNEL_ID_WAKE_UP_ALERT,
            "Acil Durum WAKE_UP Uyarısı",
            NotificationManager.IMPORTANCE_HIGH,
        ).apply {
            description = "Kurtarma ekibi WAKE_UP sinyali algılandığında yüksek öncelikli uyarı verir."
            enableVibration(true)
            vibrationPattern = longArrayOf(0L, 450L, 200L, 450L, 200L, 700L)
            lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            setSound(alarmSound, audioAttributes)
        }

        manager.createNotificationChannel(statusChannel)
        manager.createNotificationChannel(wakeUpChannel)
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWakeLock() {
        try {
            val powerManager = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            val lock = powerManager.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK,
                "AfetMesh::MeshWakeLock",
            ).apply {
                setReferenceCounted(false)
            }
            if (!lock.isHeld) {
                lock.acquire()
            }
            wakeLock = lock
        } catch (_: SecurityException) {
            // WAKE_LOCK izni eksikse çökme
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
            // Yoksay
        } finally {
            wakeLock = null
        }
    }

    companion object {
        const val ACTION_START_VICTIM_MODE = "com.afet.mesh.action.START_VICTIM_MODE"
        const val ACTION_START_RESCUER_MODE = "com.afet.mesh.action.START_RESCUER_MODE"
        const val ACTION_TRIGGER_WAKE_UP = "com.afet.mesh.action.TRIGGER_WAKE_UP"
        const val ACTION_STOP_SERVICE = "com.afet.mesh.action.STOP_SERVICE"

        const val EXTRA_WAKE_UP_ALERT = "extra_wake_up_alert"
        const val EXTRA_WAKE_UP_SENDER_ID = "extra_wake_up_sender_id"

        private const val CHANNEL_ID_MESH_STATUS = "afet_mesh_status_channel"
        private const val CHANNEL_ID_WAKE_UP_ALERT = "afet_mesh_wake_up_channel"

        private const val NOTIFICATION_ID_MESH = 1001
        private const val NOTIFICATION_ID_WAKE_UP_ALERT = 1002
        private const val NOTIFICATION_ID_REMOTE_WHISTLE = 1003

        private const val REQUEST_CODE_OPEN_APP = 10
        private const val REQUEST_CODE_WAKE_UP_ALERT = 11
        private const val REQUEST_CODE_REMOTE_WHISTLE = 12

        fun startVictimMode(context: Context) {
            val intent = Intent(context, MeshForegroundService::class.java).apply {
                action = ACTION_START_VICTIM_MODE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun startRescuerMode(context: Context) {
            val intent = Intent(context, MeshForegroundService::class.java).apply {
                action = ACTION_START_RESCUER_MODE
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun triggerWakeUp(context: Context) {
            val intent = Intent(context, MeshForegroundService::class.java).apply {
                action = ACTION_TRIGGER_WAKE_UP
            }
            ContextCompat.startForegroundService(context, intent)
        }

        fun stop(context: Context) {
            val intent = Intent(context, MeshForegroundService::class.java).apply {
                action = ACTION_STOP_SERVICE
            }
            context.startService(intent)
        }
    }
}
