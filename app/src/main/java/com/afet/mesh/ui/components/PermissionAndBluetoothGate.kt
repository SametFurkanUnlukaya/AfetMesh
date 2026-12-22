package com.afet.mesh.ui.components

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.NotificationManager
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.BluetoothDisabled
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.afet.mesh.ui.theme.AfetColors

/**
 * Android sürümüne göre BLE + Bildirim çalışma zamanı izinlerini, Bluetooth adaptör durumunu,
 * Android 14+ kilit ekranı uyandırma iznini ve opsiyonel yaklaşık konum iznini yöneten kapı bileşeni.
 */
@Composable
fun PermissionAndBluetoothGate(
    onGateReadyChanged: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onOptionalLocationGranted: () -> Unit = {},
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var refreshTick by rememberSaveable { mutableIntStateOf(0) }
    var hasRequestedOnce by rememberSaveable { mutableStateOf(false) }
    var fullScreenPromptDismissed by rememberSaveable { mutableStateOf(false) }
    var locationPromptDismissed by rememberSaveable { mutableStateOf(false) }

    // Bluetooth aç/kapa değişikliklerini ve ON_RESUME dönüşlerini canlı izle
    DisposableEffect(context, lifecycleOwner) {
        val btReceiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action == BluetoothAdapter.ACTION_STATE_CHANGED) {
                    refreshTick++
                }
            }
        }
        ContextCompat.registerReceiver(
            context.applicationContext,
            btReceiver,
            IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )

        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                refreshTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)

        onDispose {
            try {
                context.applicationContext.unregisterReceiver(btReceiver)
            } catch (_: IllegalArgumentException) {
                // Yoksay
            }
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }

    val requiredPermissions = requiredPermissionsForSdk()
    @Suppress("UNUSED_EXPRESSION")
    refreshTick

    val missingPermissions = requiredPermissions.filter {
        ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
    }

    val activity = context.findActivity()
    val permanentlyDenied = hasRequestedOnce && missingPermissions.isNotEmpty() && (
            activity == null || missingPermissions.any { perm ->
                !ActivityCompat.shouldShowRequestPermissionRationale(activity, perm)
            }
            )

    val bluetoothManager = context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
    val bluetoothAdapter = bluetoothManager?.adapter
    val isBluetoothEnabled = isBluetoothEnabledSafe(bluetoothAdapter)
    val isReady = missingPermissions.isEmpty() && isBluetoothEnabled

    val notificationManager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
    val canUseFullScreenIntent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        notificationManager?.canUseFullScreenIntent() != false
    } else {
        true
    }

    val hasAnyLocationPermission =
        ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED ||
                ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED

    LaunchedEffect(isReady) {
        onGateReadyChanged(isReady)
    }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        hasRequestedOnce = true
        refreshTick++
    }

    val optionalLocationLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission(),
    ) { granted ->
        refreshTick++
        if (granted) {
            onOptionalLocationGranted()
        } else {
            locationPromptDismissed = true
        }
    }

    val enableBluetoothLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult(),
    ) {
        refreshTick++
    }

    if (missingPermissions.isNotEmpty()) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.WarningAmber),
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.Security,
                        contentDescription = null,
                        tint = AfetColors.WarningAmber,
                        modifier = Modifier.size(24.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = "BLE Ağ ve Acil Bildirim İzinleri",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(modifier = Modifier.height(8.dp))
                Text(
                    text = if (permanentlyDenied) {
                        "İzinler kalıcı olarak reddedildi. Enkaz altı BLE tarama ve acil durum uyarıları için Uygulama Ayarlarından izin vermelisiniz."
                    } else {
                        "İnternetsiz acil durum ağı kurabilmek için Bluetooth tarama/yayın ve acil bildirim izinleri gereklidir."
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (!permanentlyDenied) {
                        Button(
                            onClick = {
                                hasRequestedOnce = true
                                permissionLauncher.launch(missingPermissions.toTypedArray())
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AfetColors.WarningAmber,
                                contentColor = AfetColors.OledBlack,
                            ),
                        ) {
                            Text("İzinleri Ver", fontWeight = FontWeight.Bold)
                        }
                    } else {
                        Button(
                            onClick = { openAppSettings(context) },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AfetColors.WarningAmber,
                                contentColor = AfetColors.OledBlack,
                            ),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Settings,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp),
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Uygulama Ayarları", fontWeight = FontWeight.Bold)
                        }
                    }

                    if (!permanentlyDenied && hasRequestedOnce) {
                        OutlinedButton(onClick = { openAppSettings(context) }) {
                            Text("Ayarlar")
                        }
                    }
                }
            }
        }
    } else if (bluetoothAdapter == null) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.Warning,
                    contentDescription = null,
                    tint = AfetColors.WarningAmber,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = "Bluetooth donanımı algılanmadı (Simülasyon / Test paneli kullanılabilir).",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    } else if (!isBluetoothEnabled) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.RescuerCyan),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.BluetoothDisabled,
                        contentDescription = null,
                        tint = AfetColors.RescuerCyan,
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Column {
                        Text(
                            text = "Bluetooth Kapalı",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "Mesh ağının çalışması için Bluetooth'u açın.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Button(
                    onClick = {
                        try {
                            val enableIntent = Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE)
                            enableBluetoothLauncher.launch(enableIntent)
                        } catch (_: SecurityException) {
                            openAppSettings(context)
                        } catch (_: Exception) {
                            openBluetoothSettings(context)
                        }
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AfetColors.RescuerCyan,
                        contentColor = AfetColors.OledBlack,
                    ),
                ) {
                    Text("Bluetooth'u Aç", fontWeight = FontWeight.Bold)
                }
            }
        }
    } else if (!canUseFullScreenIntent && !fullScreenPromptDismissed) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.WarningAmber),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.NotificationsActive,
                        contentDescription = null,
                        tint = AfetColors.WarningAmber,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Kilit Ekranı Acil Uyandırma",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Ekran kilitliyken kurtarma ekibi WAKE_UP sinyali geldiğinde triyaj ekranının otomatik açılması için tam ekran bildirim izni önerilir.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = { fullScreenPromptDismissed = true }) {
                        Text("Sonra")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = { openFullScreenIntentSettings(context) },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AfetColors.WarningAmber,
                            contentColor = AfetColors.OledBlack,
                        ),
                    ) {
                        Text("Ayarı Aç", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    } else if (!hasAnyLocationPermission && !locationPromptDismissed) {
        Card(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
        ) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = Icons.Default.LocationOn,
                        contentDescription = null,
                        tint = AfetColors.RescuerCyan,
                        modifier = Modifier.size(22.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "Otomatik Şehir Algılama (İsteğe Bağlı)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text(
                    text = "Başka bir ile seyahat ettiğinizde AfetMesh şehir ağını otomatik önerebilmesi için yaklaşık konum izni verebilirsiniz. BLE ağı bu izin olmadan da çalışır.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                ) {
                    TextButton(onClick = { locationPromptDismissed = true }) {
                        Text("Şimdi Değil")
                    }
                    Spacer(modifier = Modifier.width(8.dp))
                    Button(
                        onClick = {
                            optionalLocationLauncher.launch(Manifest.permission.ACCESS_COARSE_LOCATION)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AfetColors.RescuerCyan,
                            contentColor = AfetColors.OledBlack,
                        ),
                    ) {
                        Text("Konum İzni Ver", fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
    }
}

private fun requiredPermissionsForSdk(): List<String> = buildList {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        add(Manifest.permission.BLUETOOTH_SCAN)
        add(Manifest.permission.BLUETOOTH_ADVERTISE)
        add(Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        add(Manifest.permission.ACCESS_FINE_LOCATION)
    }
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        add(Manifest.permission.POST_NOTIFICATIONS)
    }
}

@SuppressLint("MissingPermission")
private fun isBluetoothEnabledSafe(adapter: BluetoothAdapter?): Boolean {
    if (adapter == null) return false
    return try {
        adapter.isEnabled
    } catch (_: SecurityException) {
        false
    } catch (_: Exception) {
        false
    }
}

private fun openFullScreenIntentSettings(context: Context) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
        try {
            val intent = Intent(
                Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT,
                Uri.fromParts("package", context.packageName, null),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
            return
        } catch (_: Exception) {
            // OEM cihaz desteklemiyorsa standart uygulama ayarlarına düş
        }
    }
    openAppSettings(context)
}

private fun openAppSettings(context: Context) {
    val intent = Intent(
        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
        Uri.fromParts("package", context.packageName, null),
    ).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

private fun openBluetoothSettings(context: Context) {
    val intent = Intent(Settings.ACTION_BLUETOOTH_SETTINGS).apply {
        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
    context.startActivity(intent)
}

private tailrec fun Context.findActivity(): Activity? = when (this) {
    is Activity -> this
    is ContextWrapper -> baseContext.findActivity()
    else -> null
}