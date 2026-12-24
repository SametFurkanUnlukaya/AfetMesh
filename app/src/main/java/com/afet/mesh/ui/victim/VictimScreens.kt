package com.afet.mesh.ui.victim

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Bluetooth
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.LocationCity
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material.icons.filled.Sos
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.afet.mesh.VictimUiPhase
import com.afet.mesh.ble.BleEngineState
import com.afet.mesh.model.BloodType
import com.afet.mesh.model.CityCatalog
import com.afet.mesh.model.MedicalCondition
import com.afet.mesh.power.BatteryState
import com.afet.mesh.power.UserProfile
import com.afet.mesh.power.WhistleMode
import com.afet.mesh.ui.components.CityPickerDialog
import com.afet.mesh.ui.theme.AfetColors

@Composable
fun VictimHomeScreen(
    victimPhase: VictimUiPhase,
    userProfile: UserProfile,
    batteryState: BatteryState,
    bleState: BleEngineState,
    countdownSeconds: Int,
    isAlarmMuted: Boolean,
    isWhistleActive: Boolean,
    whistleMode: WhistleMode,
    remoteWhistleRescuerId: String?,
    relayedPacketCount: Int,
    relayPoolSize: Int,
    filteredOutCityPacketCount: Int,
    profileSavedBanner: Boolean,
    onSaveProfile: (fullName: String, bloodType: BloodType, cityCode: Int, medicalFlags: Int) -> Unit,
    onConfirmSafeRelay: () -> Unit,
    onConfirmTrappedSos: () -> Unit,
    onReturnToStandby: () -> Unit,
    onToggleMuteAlarm: () -> Unit,
    onToggleWhistle: () -> Unit,
    onBackToModeSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier.fillMaxSize()) {
        VictimPhaseContent(
            victimPhase = victimPhase,
            userProfile = userProfile,
            batteryState = batteryState,
            bleState = bleState,
            countdownSeconds = countdownSeconds,
            isAlarmMuted = isAlarmMuted,
            isWhistleActive = isWhistleActive,
            relayedPacketCount = relayedPacketCount,
            relayPoolSize = relayPoolSize,
            filteredOutCityPacketCount = filteredOutCityPacketCount,
            profileSavedBanner = profileSavedBanner,
            onSaveProfile = onSaveProfile,
            onConfirmSafeRelay = onConfirmSafeRelay,
            onConfirmTrappedSos = onConfirmTrappedSos,
            onReturnToStandby = onReturnToStandby,
            onToggleMuteAlarm = onToggleMuteAlarm,
            onToggleWhistle = onToggleWhistle,
            onBackToModeSelection = onBackToModeSelection,
        )

        // Görevli uzaktan düdük çaldırdığında her ekranın üstünde görünen uyarı şeridi
        AnimatedVisibility(
            visible = whistleMode == WhistleMode.REMOTE,
            modifier = Modifier.align(Alignment.TopCenter),
        ) {
            RemoteWhistleBanner(
                rescuerId = remoteWhistleRescuerId,
                onStop = onToggleWhistle,
            )
        }
    }
}

@Composable
private fun VictimPhaseContent(
    victimPhase: VictimUiPhase,
    userProfile: UserProfile,
    batteryState: BatteryState,
    bleState: BleEngineState,
    countdownSeconds: Int,
    isAlarmMuted: Boolean,
    isWhistleActive: Boolean,
    relayedPacketCount: Int,
    relayPoolSize: Int,
    filteredOutCityPacketCount: Int,
    profileSavedBanner: Boolean,
    onSaveProfile: (fullName: String, bloodType: BloodType, cityCode: Int, medicalFlags: Int) -> Unit,
    onConfirmSafeRelay: () -> Unit,
    onConfirmTrappedSos: () -> Unit,
    onReturnToStandby: () -> Unit,
    onToggleMuteAlarm: () -> Unit,
    onToggleWhistle: () -> Unit,
    onBackToModeSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    when (victimPhase) {
        VictimUiPhase.STANDBY -> VictimStandbyScreen(
            userProfile = userProfile,
            batteryState = batteryState,
            bleState = bleState,
            filteredOutCityPacketCount = filteredOutCityPacketCount,
            profileSavedBanner = profileSavedBanner,
            onSaveProfile = onSaveProfile,
            onBackToModeSelection = onBackToModeSelection,
            modifier = modifier,
        )

        VictimUiPhase.EMERGENCY_TRIAGE -> EmergencyTriageScreen(
            cityName = userProfile.cityName,
            countdownSeconds = countdownSeconds,
            isAlarmMuted = isAlarmMuted,
            onToggleMuteAlarm = onToggleMuteAlarm,
            onConfirmSafeRelay = onConfirmSafeRelay,
            onConfirmTrappedSos = onConfirmTrappedSos,
            modifier = modifier,
        )

        VictimUiPhase.RELAY_SAFE -> LiveRelayScreen(
            userProfile = userProfile,
            batteryState = batteryState,
            bleState = bleState,
            relayedPacketCount = relayedPacketCount,
            relayPoolSize = relayPoolSize,
            onEscalateTrapped = onConfirmTrappedSos,
            onReturnToStandby = onReturnToStandby,
            modifier = modifier,
        )

        VictimUiPhase.TRAPPED_SOS -> TrappedAmoledSosScreen(
            userProfile = userProfile,
            batteryState = batteryState,
            bleState = bleState,
            isWhistleActive = isWhistleActive,
            onToggleWhistle = onToggleWhistle,
            onConfirmSafeRelay = onConfirmSafeRelay,
            modifier = modifier,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VictimStandbyScreen(
    userProfile: UserProfile,
    batteryState: BatteryState,
    bleState: BleEngineState,
    filteredOutCityPacketCount: Int,
    profileSavedBanner: Boolean,
    onSaveProfile: (String, BloodType, Int, Int) -> Unit,
    onBackToModeSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var fullName by remember(userProfile.deviceId) { mutableStateOf(userProfile.fullName) }
    var selectedBlood by remember(userProfile.deviceId) { mutableStateOf(userProfile.bloodType) }
    var selectedCityCode by remember(userProfile.deviceId) { mutableIntStateOf(userProfile.cityCode) }
    var selectedMedicalFlags by remember(userProfile.deviceId) { mutableIntStateOf(userProfile.medicalFlags) }
    var showCityPicker by rememberSaveable { mutableStateOf(false) }
    var isEditingProfile by rememberSaveable(userProfile.deviceId) {
        mutableStateOf(!userProfile.hasSavedProfile)
    }

    LaunchedEffect(userProfile) {
        fullName = userProfile.fullName
        selectedBlood = userProfile.bloodType
        selectedCityCode = userProfile.cityCode
        selectedMedicalFlags = userProfile.medicalFlags
    }

    if (showCityPicker) {
        CityPickerDialog(
            title = "Kayıtlı Afet Ağı Şehrini Seç",
            selectedCityCode = selectedCityCode,
            includeNationalOption = false,
            onCitySelected = { newCity ->
                selectedCityCode = newCity
            },
            onDismiss = { showCityPicker = false },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // Sakin Bekleme Durumu Kartı (Manuel SOS / Köprü butonları kaldırıldı)
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SafeEmeraldDark),
            border = BorderStroke(1.dp, AfetColors.SafeEmerald),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(
                        modifier = Modifier.weight(1f),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Shield,
                            contentDescription = null,
                            tint = AfetColors.SafeEmerald,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Afet Ağı Dinlemede (${userProfile.cityName} Ağı)",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                    Surface(
                        color = Color(0xFF022C22),
                        shape = MaterialTheme.shapes.small,
                        border = BorderStroke(1.dp, AfetColors.SafeEmerald),
                    ) {
                        Text(
                            text = "ID: ${userProfile.deviceId}",
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = AfetColors.SafeEmerald,
                        )
                    }
                }
                Text(
                    text = "Düşük Güç Modu aktif. Kurtarma ekibinden ${userProfile.cityName} veya Ulusal WAKE_UP sinyali geldiğinde acil durum triyajı otomatik açılır.",
                    style = MaterialTheme.typography.bodySmall,
                    color = Color(0xFFD1FAE5),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    StatusPill(
                        icon = if (batteryState.isLowBatteryMode) {
                            Icons.Default.BatteryAlert
                        } else {
                            Icons.Default.BatteryFull
                        },
                        text = "Pil %${batteryState.effectiveLevel}",
                        tint = if (batteryState.isLowBatteryMode) {
                            AfetColors.WarningAmber
                        } else {
                            Color(0xFFD1FAE5)
                        },
                    )
                    StatusPill(
                        icon = Icons.Default.Bluetooth,
                        text = bleStatusLabel(bleState),
                        tint = Color(0xFFD1FAE5),
                    )
                }
                if (filteredOutCityPacketCount > 0) {
                    Text(
                        text = "Şehir İzolasyonu: Farklı şehre ait $filteredOutCityPacketCount yabancı paket yoksayıldı.",
                        style = MaterialTheme.typography.labelSmall,
                        color = Color(0xFFA7F3D0),
                    )
                }
            }
        }

        if (batteryState.isLowBatteryMode) {
            SelfishModeWarningCard()
        }

        // Profil Özeti veya Düzenleme Formu
        if (!isEditingProfile && userProfile.hasSavedProfile) {
            Card(
                colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
                border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.Person,
                                contentDescription = null,
                                tint = AfetColors.SafeEmerald,
                            )
                            Text(
                                text = "Kayıtlı Kimlik ve Sağlık Özeti",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                            )
                        }
                        Surface(
                            color = AfetColors.EmergencyRed.copy(alpha = 0.2f),
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, AfetColors.EmergencyRed),
                        ) {
                            Text(
                                text = userProfile.bloodType.toDisplayLabel(),
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Black,
                                color = Color.White,
                            )
                        }
                    }

                    AnimatedVisibility(visible = profileSavedBanner) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Icon(
                                imageVector = Icons.Default.CheckCircle,
                                contentDescription = null,
                                tint = AfetColors.SafeEmerald,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = "Profil kaydedildi ve BLE paketine işlendi.",
                                style = MaterialTheme.typography.bodySmall,
                                color = AfetColors.SafeEmerald,
                            )
                        }
                    }

                    Text(
                        text = userProfile.fullName.ifBlank { "İsim belirtilmedi" },
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationCity,
                            contentDescription = null,
                            tint = AfetColors.RescuerCyan,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Kayıtlı Şehir: ${userProfile.cityDisplayLabel}",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    val conditions = userProfile.medicalConditions
                    if (conditions.isNotEmpty()) {
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            conditions.forEach { condition ->
                                Surface(
                                    color = AfetColors.WarningAmber.copy(alpha = 0.16f),
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, AfetColors.WarningAmber),
                                ) {
                                    Text(
                                        text = condition.label,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.SemiBold,
                                        color = AfetColors.WarningAmber,
                                    )
                                }
                            }
                        }
                    } else {
                        Text(
                            text = "Ek kritik durum / hastalık etiketi seçilmedi.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }

                    OutlinedButton(
                        onClick = { isEditingProfile = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Profili Düzenle", fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else {
            Card(
                colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
                border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Person,
                            contentDescription = null,
                            tint = AfetColors.RescuerCyan,
                        )
                        Text(
                            text = "Acil Durum Kimlik ve Sağlık Profili",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }

                    // Kayıtlı Şehir Seçici
                    OutlinedButton(
                        onClick = { showCityPicker = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Icon(
                            imageVector = Icons.Default.LocationCity,
                            contentDescription = null,
                            tint = AfetColors.RescuerCyan,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "Kayıtlı Şehir: ${CityCatalog.formatLabel(selectedCityCode)}",
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    OutlinedTextField(
                        value = fullName,
                        onValueChange = { fullName = it },
                        label = { Text("Ad - Soyad") },
                        placeholder = { Text("Örn: Ahmet Yılmaz") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )

                    Text(
                        text = "Kan Grubu",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        BloodType.entries.forEach { blood ->
                            val isSelected = selectedBlood == blood
                            FilterChip(
                                selected = isSelected,
                                onClick = { selectedBlood = blood },
                                label = {
                                    Text(
                                        text = blood.toDisplayLabel(),
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AfetColors.EmergencyRed,
                                    selectedLabelColor = Color.White,
                                ),
                            )
                        }
                    }

                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.MedicalServices,
                            contentDescription = null,
                            tint = AfetColors.WarningAmber,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = "Kritik Durum / Hastalık Etiketleri (BLE 1 Byte)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }

                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        MedicalCondition.entries.forEach { condition ->
                            val isSelected = (selectedMedicalFlags and condition.bitMask) != 0
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    selectedMedicalFlags = selectedMedicalFlags xor condition.bitMask
                                },
                                label = {
                                    Text(
                                        text = condition.label,
                                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Normal,
                                    )
                                },
                                colors = FilterChipDefaults.filterChipColors(
                                    selectedContainerColor = AfetColors.WarningAmber,
                                    selectedLabelColor = AfetColors.OledBlack,
                                ),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        if (userProfile.hasSavedProfile) {
                            OutlinedButton(
                                onClick = {
                                    fullName = userProfile.fullName
                                    selectedBlood = userProfile.bloodType
                                    selectedCityCode = userProfile.cityCode
                                    selectedMedicalFlags = userProfile.medicalFlags
                                    isEditingProfile = false
                                },
                                modifier = Modifier.weight(1f),
                            ) {
                                Text("Vazgeç")
                            }
                        }
                        Button(
                            onClick = {
                                onSaveProfile(fullName, selectedBlood, selectedCityCode, selectedMedicalFlags)
                                isEditingProfile = false
                            },
                            modifier = Modifier.weight(1f),
                            colors = ButtonDefaults.buttonColors(
                                containerColor = AfetColors.RescuerCyan,
                                contentColor = AfetColors.OledBlack,
                            ),
                        ) {
                            Text("Profili Kaydet", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        OutlinedButton(
            onClick = onBackToModeSelection,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Mod Seçimine Dön")
        }
    }
}

@Composable
private fun EmergencyTriageScreen(
    cityName: String,
    countdownSeconds: Int,
    isAlarmMuted: Boolean,
    onToggleMuteAlarm: () -> Unit,
    onConfirmSafeRelay: () -> Unit,
    onConfirmTrappedSos: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pulseTransition = rememberInfiniteTransition(label = "triagePulse")
    val pulseAlpha by pulseTransition.animateFloat(
        initialValue = 0.72f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 650),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "triageAlpha",
    )

    Box(
        modifier = modifier
            .fillMaxSize()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        Color(0xFF7F1D1D),
                        Color(0xFF991B1B),
                        Color(0xFF9A3412),
                    ),
                ),
            )
            .padding(20.dp),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.SpaceBetween,
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Surface(
                    color = Color(0x44000000),
                    shape = MaterialTheme.shapes.large,
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.Warning,
                            contentDescription = null,
                            tint = Color(0xFFFDE047),
                            modifier = Modifier.alpha(pulseAlpha),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = "WAKE_UP ACİL DURUM TRİYAJI ($cityName)",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.ExtraBold,
                            color = Color.White,
                        )
                    }
                }
                Text(
                    text = "Kurtarma Ekibi Sinyali Algılandı!",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.ExtraBold,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Yanıt vermezseniz sayaç bitiminde otomatik olarak 'Enkaz Altındayım (SOS)' yayını başlayacaktır.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFFEE2E2),
                    textAlign = TextAlign.Center,
                )
            }

            Box(
                contentAlignment = Alignment.Center,
                modifier = Modifier.size(190.dp),
            ) {
                CircularProgressIndicator(
                    progress = { (countdownSeconds / 30f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxSize(),
                    color = Color.White,
                    trackColor = Color(0x44FFFFFF),
                    strokeWidth = 10.dp,
                )
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Text(
                        text = "$countdownSeconds",
                        fontSize = 58.sp,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                    )
                    Text(
                        text = "SANİYE",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color(0xFFFEE2E2),
                    )
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                OutlinedButton(
                    onClick = onToggleMuteAlarm,
                    modifier = Modifier.align(Alignment.CenterHorizontally),
                    border = BorderStroke(1.dp, Color.White),
                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                ) {
                    Icon(
                        imageVector = if (isAlarmMuted) {
                            Icons.AutoMirrored.Filled.VolumeUp
                        } else {
                            Icons.AutoMirrored.Filled.VolumeOff
                        },
                        contentDescription = null,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = if (isAlarmMuted) "Alarm Sesini Aç" else "Alarmı Sustur",
                        fontWeight = FontWeight.Bold,
                    )
                }

                Button(
                    onClick = onConfirmSafeRelay,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(70.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AfetColors.SafeEmerald,
                        contentColor = Color(0xFF022C22),
                    ),
                ) {
                    Text(
                        text = "GÜVENDEYİM\n(Sinyal Güçlendirici Ol)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        textAlign = TextAlign.Center,
                    )
                }

                Button(
                    onClick = onConfirmTrappedSos,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(74.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color.White,
                        contentColor = AfetColors.EmergencyRedDark,
                    ),
                ) {
                    Text(
                        text = "YARDIM EDİN\n(Enkaz Altındayım)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Black,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

@Composable
private fun LiveRelayScreen(
    userProfile: UserProfile,
    batteryState: BatteryState,
    bleState: BleEngineState,
    relayedPacketCount: Int,
    relayPoolSize: Int,
    onEscalateTrapped: () -> Unit,
    onReturnToStandby: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SafeEmeraldDark),
            border = BorderStroke(1.5.dp, AfetColors.SafeEmerald),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Surface(
                    shape = CircleShape,
                    color = AfetColors.SafeEmerald,
                    modifier = Modifier.size(64.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Default.WifiTethering,
                            contentDescription = null,
                            tint = Color(0xFF022C22),
                            modifier = Modifier.size(34.dp),
                        )
                    }
                }
                Text(
                    text = "Canlı Köprü (Relay) Modundasınız",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                    textAlign = TextAlign.Center,
                )
                Text(
                    text = "Canlı Köprü (Relay) Modundasınız: Enkaz altındaki sinyaller görevlilere aktarılıyor",
                    style = MaterialTheme.typography.bodyMedium,
                    color = Color(0xFFD1FAE5),
                    textAlign = TextAlign.Center,
                )
            }
        }

        if (batteryState.isLowBatteryMode) {
            SelfishModeWarningCard()
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            MetricCard(
                title = "Aktarılan Paket",
                value = "$relayedPacketCount",
                subtitle = "Toplam relay yayını",
                accent = AfetColors.SafeEmerald,
                modifier = Modifier.weight(1f),
            )
            MetricCard(
                title = "Aktif Kuyruk",
                value = "$relayPoolSize",
                subtitle = "Döngüdeki düğüm",
                accent = AfetColors.RescuerCyan,
                modifier = Modifier.weight(1f),
            )
        }

        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = "Cihaz ID: ${userProfile.deviceId} • ${userProfile.cityDisplayLabel} • ${userProfile.bloodType.toDisplayLabel()}",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "Pil: %${batteryState.effectiveLevel} • BLE Durumu: ${bleStatusLabel(bleState)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        Button(
            onClick = onEscalateTrapped,
            modifier = Modifier
                .fillMaxWidth()
                .height(58.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = AfetColors.EmergencyRed,
                contentColor = Color.White,
            ),
        ) {
            Icon(Icons.Default.Sos, contentDescription = null)
            Spacer(modifier = Modifier.width(8.dp))
            Text("YARDIM LAZIM (Enkaz Altındayım)", fontWeight = FontWeight.Bold)
        }

        OutlinedButton(
            onClick = onReturnToStandby,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Bekleme Moduna Dön")
        }
    }
}

@Composable
private fun TrappedAmoledSosScreen(
    userProfile: UserProfile,
    batteryState: BatteryState,
    bleState: BleEngineState,
    isWhistleActive: Boolean,
    onToggleWhistle: () -> Unit,
    onConfirmSafeRelay: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .background(AfetColors.OledBlack)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.SpaceBetween,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Surface(
                color = Color(0xFF1A0505),
                shape = MaterialTheme.shapes.large,
                border = BorderStroke(1.5.dp, AfetColors.EmergencyRed),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = Icons.Default.Sos,
                        contentDescription = null,
                        tint = AfetColors.EmergencyRed,
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = "SOS YAYINI AKTİF (AMOLED GÜÇ TASARRUFU)",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = AfetColors.EmergencyRed,
                    )
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Text(
                text = "ENKAZ ALTINDAYIM",
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Black,
                color = Color.White,
                textAlign = TextAlign.Center,
            )
            Text(
                text = "Konum, şehir (${userProfile.cityName}) ve hayati durum paketiniz Bluetooth Mesh üzerinden yayınlanıyor.",
                style = MaterialTheme.typography.bodyMedium,
                color = AfetColors.TextSecondary,
                textAlign = TextAlign.Center,
            )

            if (batteryState.isLowBatteryMode) {
                Card(
                    colors = CardDefaults.cardColors(containerColor = AfetColors.WarningAmberContainer),
                    border = BorderStroke(1.5.dp, AfetColors.WarningAmber),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Row(
                        modifier = Modifier.padding(14.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Icon(
                            imageVector = Icons.Default.BatteryAlert,
                            contentDescription = null,
                            tint = AfetColors.WarningAmber,
                        )
                        Spacer(modifier = Modifier.width(10.dp))
                        Text(
                            text = "Bencil Mod Aktif: Pil korumak için tarama kapatıldı, sadece konum/durum sinyaliniz yayılıyor",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = Color(0xFFFEF3C7),
                        )
                    }
                }
            }

            Card(
                colors = CardDefaults.cardColors(containerColor = Color(0xFF0A0A0A)),
                border = BorderStroke(1.dp, Color(0xFF262626)),
                modifier = Modifier.fillMaxWidth(),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = "Cihaz Kimliği: ${userProfile.deviceId} (${userProfile.cityDisplayLabel})",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = Color.White,
                    )
                    Text(
                        text = "Kan Grubu: ${userProfile.bloodType.toDisplayLabel()} • Pil: %${batteryState.effectiveLevel}",
                        style = MaterialTheme.typography.bodyMedium,
                        color = AfetColors.TextSecondary,
                    )
                    if (userProfile.medicalConditions.isNotEmpty()) {
                        Text(
                            text = "Tıbbi Etiket: ${userProfile.medicalConditions.joinToString { it.label }}",
                            style = MaterialTheme.typography.bodySmall,
                            color = AfetColors.WarningAmber,
                        )
                    }
                    Text(
                        text = "BLE Durumu: ${bleStatusLabel(bleState)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = AfetColors.SafeEmerald,
                    )
                }
            }
        }

        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            BigWhistleButton(
                isActive = isWhistleActive,
                onClick = onToggleWhistle,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )

            OutlinedButton(
                onClick = onConfirmSafeRelay,
                modifier = Modifier.fillMaxWidth(),
                border = BorderStroke(1.dp, Color(0xFF404040)),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = Color(0xFFD4D4D4)),
            ) {
                Text("Güvendeyim (Köprü Moduna Geç)")
            }
        }
    }
}

/**
 * Enkaz altındaki kazazedenin tek dokunuşla düdük sesi başlatıp durdurabileceği büyük, nabız
 * efektli yuvarlak buton. Karanlıkta ve panik anında kolay bulunması için ekranın ortasına konur.
 */
@Composable
private fun BigWhistleButton(
    isActive: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val transition = rememberInfiniteTransition(label = "whistlePulse")
    val pulse by transition.animateFloat(
        initialValue = 1f,
        targetValue = 1.12f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 550),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "whistleScale",
    )

    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Box(contentAlignment = Alignment.Center, modifier = Modifier.size(190.dp)) {
            if (isActive) {
                Box(
                    modifier = Modifier
                        .size(170.dp)
                        .scale(pulse)
                        .background(AfetColors.WarningAmber.copy(alpha = 0.25f), CircleShape),
                )
            }
            Button(
                onClick = onClick,
                shape = CircleShape,
                modifier = Modifier.size(150.dp),
                border = BorderStroke(3.dp, if (isActive) Color.White else AfetColors.WarningAmber),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isActive) AfetColors.WarningAmber else Color(0xFF111111),
                    contentColor = if (isActive) AfetColors.OledBlack else AfetColors.WarningAmber,
                ),
            ) {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Icon(
                        imageVector = Icons.Default.Campaign,
                        contentDescription = null,
                        modifier = Modifier.size(48.dp),
                    )
                    Text(
                        text = if (isActive) "DURDUR" else "DÜDÜK",
                        fontSize = 20.sp,
                        fontWeight = FontWeight.Black,
                    )
                }
            }
        }
        Text(
            text = if (isActive) {
                "Düdük çalıyor — kurtarma ekibi sesinizi takip edebilir"
            } else {
                "Yakında ses duyarsanız basın: telefonunuz yüksek sesle öter"
            },
            style = MaterialTheme.typography.bodySmall,
            color = if (isActive) AfetColors.WarningAmber else AfetColors.TextSecondary,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * Görevli cihazından BLE ile uzaktan düdük isteği geldiğinde gösterilen şerit.
 */
@Composable
private fun RemoteWhistleBanner(
    rescuerId: String?,
    onStop: () -> Unit,
) {
    val transition = rememberInfiniteTransition(label = "remoteBanner")
    val alpha by transition.animateFloat(
        initialValue = 0.6f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 500),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "remoteBannerAlpha",
    )
    Surface(
        color = AfetColors.WarningAmber,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .padding(12.dp),
        shadowElevation = 8.dp,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.Campaign,
                contentDescription = null,
                tint = AfetColors.OledBlack,
                modifier = Modifier
                    .size(30.dp)
                    .alpha(alpha),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "KURTARMA EKİBİ YAKINDA!",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Black,
                    color = AfetColors.OledBlack,
                )
                Text(
                    text = "Görevli ${rescuerId ?: ""} telefonunuzu çaldırıyor. Sesinizi duyup yerinizi bulmaya çalışıyorlar. Susturursanız görevliye bildirilir ve yeni çağrı gelene kadar tekrar çalmaz.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AfetColors.OledBlack,
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            OutlinedButton(
                onClick = onStop,
                border = BorderStroke(1.dp, AfetColors.OledBlack),
                colors = ButtonDefaults.outlinedButtonColors(contentColor = AfetColors.OledBlack),
            ) {
                Text("Sustur", fontWeight = FontWeight.Bold)
            }
        }
    }
}

@Composable
private fun SelfishModeWarningCard() {
    Card(
        colors = CardDefaults.cardColors(containerColor = AfetColors.WarningAmberContainer),
        border = BorderStroke(1.5.dp, AfetColors.WarningAmber),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier.padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = Icons.Default.BatteryAlert,
                contentDescription = null,
                tint = AfetColors.WarningAmber,
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = "Bencil Mod Aktif: Pil <%25 olduğu için tarama kapatıldı, sadece kendi durumunuz yayınlanıyor.",
                style = MaterialTheme.typography.bodySmall,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFFFEF3C7),
            )
        }
    }
}

@Composable
private fun MetricCard(
    title: String,
    value: String,
    subtitle: String,
    accent: Color,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier,
        colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
        border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Text(
                text = value,
                style = MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.Black,
                color = accent,
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun StatusPill(
    icon: ImageVector,
    text: String,
    tint: Color,
) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = tint,
            modifier = Modifier.size(16.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = tint,
        )
    }
}

internal fun BloodType.toDisplayLabel(): String = when (this) {
    BloodType.A_POSITIVE -> "A Rh+"
    BloodType.A_NEGATIVE -> "A Rh-"
    BloodType.B_POSITIVE -> "B Rh+"
    BloodType.B_NEGATIVE -> "B Rh-"
    BloodType.AB_POSITIVE -> "AB Rh+"
    BloodType.AB_NEGATIVE -> "AB Rh-"
    BloodType.O_POSITIVE -> "0 Rh+"
    BloodType.O_NEGATIVE -> "0 Rh-"
}

private fun bleStatusLabel(state: BleEngineState): String = when (state) {
    is BleEngineState.Active -> when {
        state.isSelfishMode -> "Bencil Yayın"
        state.isScanning && state.isAdvertising -> "Tarama + Yayın"
        state.isAdvertising -> "Yayın Aktif"
        state.isScanning -> "Tarama Aktif"
        else -> "Beklemede"
    }
    BleEngineState.BluetoothDisabled -> "BT Kapalı"
    is BleEngineState.PermissionMissing -> "İzin Eksik"
    is BleEngineState.HardwareUnsupported -> "BLE Yok"
    is BleEngineState.Error -> "BLE Hatası"
    BleEngineState.Idle -> "Hazır"
}