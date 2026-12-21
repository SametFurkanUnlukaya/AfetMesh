package com.afet.mesh

import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.Logout
import androidx.compose.material.icons.filled.LocationCity
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sos
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.afet.mesh.service.MeshForegroundService
import com.afet.mesh.ui.components.PermissionAndBluetoothGate
import com.afet.mesh.ui.components.SimulationControlDialog
import com.afet.mesh.ui.rescuer.RescuerDashboardScreen
import com.afet.mesh.ui.rescuer.RescuerLoginScreen
import com.afet.mesh.ui.theme.AfetColors
import com.afet.mesh.ui.theme.AfetMeshTheme
import com.afet.mesh.ui.victim.VictimHomeScreen

private enum class AppMode {
    MODE_SELECTION,
    VICTIM,
    RESCUER,
}

class MainActivity : ComponentActivity() {

    private var wakeUpLaunchSignal by mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AfetMeshContainer.initialize(applicationContext)
        handleWakeUpIntent(intent)
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(android.graphics.Color.TRANSPARENT),
        )

        setContent {
            AfetMeshTheme {
                AfetMeshRoot(
                    wakeUpLaunchSignal = wakeUpLaunchSignal,
                    onConsumeWakeUpLaunchSignal = { wakeUpLaunchSignal = false },
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleWakeUpIntent(intent)
    }

    private fun handleWakeUpIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(MeshForegroundService.EXTRA_WAKE_UP_ALERT, false) == true) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                setShowWhenLocked(true)
                setTurnScreenOn(true)
            }
            wakeUpLaunchSignal = true
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AfetMeshRoot(
    wakeUpLaunchSignal: Boolean,
    onConsumeWakeUpLaunchSignal: () -> Unit,
    viewModel: AfetMeshViewModel = viewModel(),
) {
    val context = LocalContext.current

    val userProfile by viewModel.userProfile.collectAsStateWithLifecycle()
    val batteryState by viewModel.batteryState.collectAsStateWithLifecycle()
    val bleState by viewModel.bleState.collectAsStateWithLifecycle()
    val discoveredNodes by viewModel.discoveredNodes.collectAsStateWithLifecycle()
    val meshEdges by viewModel.meshEdges.collectAsStateWithLifecycle()
    val isTopologyGraphMode by viewModel.isTopologyGraphMode.collectAsStateWithLifecycle()
    val victimPhase by viewModel.victimPhase.collectAsStateWithLifecycle()
    val countdownSeconds by viewModel.triageCountdownSeconds.collectAsStateWithLifecycle()
    val isAlarmMuted by viewModel.isTriageAlarmMuted.collectAsStateWithLifecycle()
    val isWhistleActive by viewModel.isWhistleActive.collectAsStateWithLifecycle()
    val whistleMode by viewModel.whistleMode.collectAsStateWithLifecycle()
    val remoteWhistleRescuerId by viewModel.remoteWhistleRescuerId.collectAsStateWithLifecycle()
    val activeBeepTargets by viewModel.activeBeepTargets.collectAsStateWithLifecycle()
    val isRescuerScanning by viewModel.isRescuerScanning.collectAsStateWithLifecycle()
    val isRescuerAuthenticated by viewModel.isRescuerAuthenticated.collectAsStateWithLifecycle()
    val rescuerAuthError by viewModel.rescuerAuthError.collectAsStateWithLifecycle()
    val operationCityCode by viewModel.operationCityCode.collectAsStateWithLifecycle()
    val includeGuestCities by viewModel.includeGuestCities.collectAsStateWithLifecycle()
    val filteredOutCityPacketCount by viewModel.filteredOutCityPacketCount.collectAsStateWithLifecycle()
    val relayedPacketCount by viewModel.relayedPacketCount.collectAsStateWithLifecycle()
    val relayPoolSize by viewModel.relayPoolSize.collectAsStateWithLifecycle()
    val profileSavedBanner by viewModel.profileSavedBanner.collectAsStateWithLifecycle()
    val pendingCityChangeProposal by viewModel.pendingCityChangeProposal.collectAsStateWithLifecycle()

    val simulatedNodes by viewModel.simulatedNodes.collectAsStateWithLifecycle()
    val simulatorConfig by viewModel.simulatorConfig.collectAsStateWithLifecycle()
    val simulatorTickCount by viewModel.simulatorTickCount.collectAsStateWithLifecycle()

    var currentMode by rememberSaveable { mutableStateOf(AppMode.MODE_SELECTION) }
    var isGateReady by rememberSaveable { mutableStateOf(false) }
    var showSimulationDialog by rememberSaveable { mutableStateOf(false) }

    // 24 saatte bir akıllı şehir değişikliği kontrolü
    LaunchedEffect(Unit) {
        viewModel.checkCityChangeIfDue()
    }

    LaunchedEffect(wakeUpLaunchSignal) {
        if (wakeUpLaunchSignal) {
            currentMode = AppMode.VICTIM
            viewModel.enterVictimMode(context, isGateReady)
            viewModel.enterEmergencyTriage()
            onConsumeWakeUpLaunchSignal()
        }
    }

    LaunchedEffect(victimPhase) {
        if (victimPhase == VictimUiPhase.EMERGENCY_TRIAGE && currentMode == AppMode.MODE_SELECTION) {
            currentMode = AppMode.VICTIM
        }
    }

    val isPureAmoledScreen = currentMode == AppMode.VICTIM && victimPhase == VictimUiPhase.TRAPPED_SOS

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        containerColor = if (isPureAmoledScreen) AfetColors.OledBlack else AfetColors.BackgroundDark,
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "AfetMesh",
                            fontWeight = FontWeight.Black,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Surface(
                            color = AfetColors.SurfaceElevated,
                            shape = MaterialTheme.shapes.small,
                        ) {
                            Text(
                                text = userProfile.deviceId,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = AfetColors.RescuerCyan,
                            )
                        }
                    }
                },
                navigationIcon = {
                    if (currentMode != AppMode.MODE_SELECTION) {
                        IconButton(
                            onClick = {
                                currentMode = AppMode.MODE_SELECTION
                                viewModel.returnToModeSelection()
                            },
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = "Geri",
                            )
                        }
                    }
                },
                actions = {
                    if (currentMode == AppMode.RESCUER && isRescuerAuthenticated) {
                        IconButton(onClick = { viewModel.logoutRescuer(context) }) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Filled.Logout,
                                contentDescription = "Çıkış Yap",
                                tint = AfetColors.EmergencyRed,
                            )
                        }
                    }
                    // Simülasyon açma ikonu SADECE üst barda yer alır
                    IconButton(onClick = { showSimulationDialog = true }) {
                        Icon(
                            imageVector = Icons.Default.Science,
                            contentDescription = "Simülasyon / Test",
                            tint = AfetColors.RescuerCyan,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = if (isPureAmoledScreen) {
                        AfetColors.OledBlack
                    } else {
                        AfetColors.BackgroundDark
                    },
                    titleContentColor = AfetColors.TextPrimary,
                ),
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (!isPureAmoledScreen && victimPhase != VictimUiPhase.EMERGENCY_TRIAGE) {
                PermissionAndBluetoothGate(
                    onGateReadyChanged = { ready ->
                        isGateReady = ready
                        if (ready) {
                            viewModel.onPermissionsAndBluetoothReady(context)
                        }
                    },
                )
            }

            when (currentMode) {
                AppMode.MODE_SELECTION -> ModeSelectionScreen(
                    deviceId = userProfile.deviceId,
                    registeredCityLabel = userProfile.cityDisplayLabel,
                    batteryPercent = batteryState.effectiveLevel,
                    isLowBatteryMode = batteryState.isLowBatteryMode,
                    isGateReady = isGateReady,
                    onSelectVictimMode = {
                        currentMode = AppMode.VICTIM
                        viewModel.enterVictimMode(context, isGateReady)
                    },
                    onSelectRescuerMode = {
                        currentMode = AppMode.RESCUER
                        viewModel.enterRescuerMode(context, isGateReady)
                    },
                )

                AppMode.VICTIM -> VictimHomeScreen(
                    victimPhase = victimPhase,
                    userProfile = userProfile,
                    batteryState = batteryState,
                    bleState = bleState,
                    countdownSeconds = countdownSeconds,
                    isAlarmMuted = isAlarmMuted,
                    isWhistleActive = isWhistleActive,
                    whistleMode = whistleMode,
                    remoteWhistleRescuerId = remoteWhistleRescuerId,
                    relayedPacketCount = relayedPacketCount,
                    relayPoolSize = relayPoolSize,
                    filteredOutCityPacketCount = filteredOutCityPacketCount,
                    profileSavedBanner = profileSavedBanner,
                    onSaveProfile = viewModel::saveProfile,
                    onConfirmSafeRelay = viewModel::confirmSafeRelay,
                    onConfirmTrappedSos = viewModel::confirmTrappedSos,
                    onReturnToStandby = viewModel::returnToStandby,
                    onToggleMuteAlarm = viewModel::toggleMuteTriageAlarm,
                    onToggleWhistle = viewModel::toggleWhistleBeacon,
                    onBackToModeSelection = {
                        currentMode = AppMode.MODE_SELECTION
                        viewModel.returnToModeSelection()
                    },
                )

                AppMode.RESCUER -> if (!isRescuerAuthenticated) {
                    RescuerLoginScreen(
                        initialOperationCityCode = operationCityCode,
                        authError = rescuerAuthError,
                        onClearError = viewModel::clearRescuerAuthError,
                        onLogin = viewModel::loginRescuer,
                        onBackToModeSelection = {
                            currentMode = AppMode.MODE_SELECTION
                            viewModel.returnToModeSelection()
                        },
                    )
                } else {
                    RescuerDashboardScreen(
                        localDeviceId = userProfile.deviceId,
                        discoveredNodes = discoveredNodes,
                        meshEdges = meshEdges,
                        isTopologyGraphMode = isTopologyGraphMode,
                        isScanning = isRescuerScanning,
                        bleState = bleState,
                        operationCityCode = operationCityCode,
                        includeGuestCities = includeGuestCities,
                        filteredOutCityPacketCount = filteredOutCityPacketCount,
                        activeBeepTargets = activeBeepTargets,
                        onToggleRemoteBeep = viewModel::toggleRemoteBeep,
                        onSetTopologyGraphMode = viewModel::setTopologyGraphMode,
                        onChangeOperationCity = viewModel::setRescuerOperationCity,
                        onToggleIncludeGuestCities = viewModel::setIncludeGuestCities,
                        onToggleScanning = { viewModel.toggleRescuerScanning(context, isGateReady) },
                        onRefreshStaleNodes = viewModel::refreshStaleNodes,
                        onBackToModeSelection = {
                            currentMode = AppMode.MODE_SELECTION
                            viewModel.returnToModeSelection()
                        },
                    )
                }
            }
        }
    }

    // 24 Saatlik Akıllı Şehir Değişikliği Onay Pop-up'ı
    pendingCityChangeProposal?.let { proposal ->
        AlertDialog(
            onDismissRequest = viewModel::declineCityChange,
            containerColor = AfetColors.SurfaceCard,
            icon = {
                Icon(
                    imageVector = Icons.Default.LocationCity,
                    contentDescription = null,
                    tint = AfetColors.RescuerCyan,
                )
            },
            title = {
                Text(
                    text = "Konum Değişikliği Algılandı",
                    fontWeight = FontWeight.Bold,
                )
            },
            text = {
                Text(
                    text = "Kayıtlı şehriniz ${proposal.currentCityName}, ancak şu an ${proposal.detectedCityName} sınırlarında görünüyorsunuz. Afet Mesh ağınızı ${proposal.detectedCityName} olarak güncellemek ister misiniz?",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            confirmButton = {
                Button(
                    onClick = viewModel::acceptCityChange,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AfetColors.RescuerCyan,
                        contentColor = AfetColors.OledBlack,
                    ),
                ) {
                    Text("${proposal.detectedCityName} Yap", fontWeight = FontWeight.Bold)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::declineCityChange) {
                    Text("Hayır (24 Saat Sorma)")
                }
            },
        )
    }

    if (showSimulationDialog) {
        SimulationControlDialog(
            registeredCityCode = userProfile.cityCode,
            operationCityCode = operationCityCode,
            batteryState = batteryState,
            discoveredCount = discoveredNodes.size,
            filteredOutCityPacketCount = filteredOutCityPacketCount,
            simulatedNodes = simulatedNodes,
            simulatorConfig = simulatorConfig,
            simulatorTickCount = simulatorTickCount,
            onLoadMajorEarthquake = viewModel::loadMajorEarthquakeScenario,
            onClearField = viewModel::clearSimulatorField,
            onToggleAutoTick = viewModel::setSimulatorAutoTick,
            onChangeSpeed = viewModel::setSimulatorSpeed,
            onRescuerWalkChange = viewModel::setRescuerWalkDeltaDb,
            onRubbleAttenuationChange = viewModel::setRubbleAttenuationDb,
            onAddCustomNode = viewModel::addCustomSimulatedNode,
            onDropNodeBattery = viewModel::dropSimulatedNodeBattery,
            onChangeNodeState = viewModel::updateSimulatedNodeState,
            onChangeNodeRssiOffset = viewModel::updateSimulatedNodeRssiOffset,
            onRemoveNode = viewModel::removeSimulatedNode,
            onSimulateWakeUpForCity = { targetCity ->
                viewModel.simulateWakeUpForCity(context, isGateReady, targetCity)
            },
            onSimulatedBatteryChange = viewModel::setSimulatedBattery,
            onSimulateIncomingBeep = viewModel::simulateIncomingBeepRequest,
            onTriggerCityChangePopup = viewModel::triggerSimulatedCityChange,
            onOpenRescuerRadar = {
                currentMode = AppMode.RESCUER
                viewModel.enterRescuerMode(context, isGateReady)
            },
            onDismiss = { showSimulationDialog = false },
        )
    }
}

@Composable
private fun ModeSelectionScreen(
    deviceId: String,
    registeredCityLabel: String,
    batteryPercent: Int,
    isLowBatteryMode: Boolean,
    isGateReady: Boolean,
    onSelectVictimMode: () -> Unit,
    onSelectRescuerMode: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Default.Shield,
                    contentDescription = null,
                    tint = AfetColors.EmergencyRed,
                    modifier = Modifier.size(44.dp),
                )
                Text(
                    text = "Enkaz Altı BLE Mesh Ağı",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Black,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "İnternetsiz şehir izolasyonlu acil durum sinyalleşme ve arama kurtarma radarı",
                    style = MaterialTheme.typography.bodyMedium,
                    textAlign = TextAlign.Center,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "ID: $deviceId • $registeredCityLabel • Pil: %$batteryPercent" +
                        (if (isLowBatteryMode) " (Bencil Mod)" else "") +
                        " • " + (if (isGateReady) "BLE Hazır" else "İzin/BT Bekleniyor"),
                    style = MaterialTheme.typography.labelMedium,
                    color = if (isGateReady) AfetColors.SafeEmerald else AfetColors.WarningAmber,
                    textAlign = TextAlign.Center,
                )
            }
        }

        Spacer(modifier = Modifier.height(24.dp))

        Button(
            onClick = onSelectVictimMode,
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = AfetColors.EmergencyRed,
                contentColor = Color.White,
            ),
        ) {
            Icon(Icons.Default.Sos, contentDescription = null)
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Kullanıcı (Kazazede) Modu",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
            )
        }

        Spacer(modifier = Modifier.height(14.dp))

        Button(
            onClick = onSelectRescuerMode,
            modifier = Modifier
                .fillMaxWidth()
                .height(68.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = AfetColors.RescuerCyan,
                contentColor = AfetColors.OledBlack,
            ),
        ) {
            Icon(Icons.Default.Radar, contentDescription = null)
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Arama Kurtarma Görevlisi Modu",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.ExtraBold,
            )
        }
    }
}
