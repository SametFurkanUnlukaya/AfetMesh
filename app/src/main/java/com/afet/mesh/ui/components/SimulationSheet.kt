package com.afet.mesh.ui.components

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.LocationCity
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Science
import androidx.compose.material.icons.filled.SignalWifiOff
import androidx.compose.material.icons.filled.WifiTethering
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.afet.mesh.model.BloodType
import com.afet.mesh.model.CityCatalog
import com.afet.mesh.model.MedicalCondition
import com.afet.mesh.power.BatteryState
import com.afet.mesh.simulator.SimulatedFieldNode
import com.afet.mesh.simulator.SimulatedNodeState
import com.afet.mesh.simulator.SimulatorConfig
import com.afet.mesh.ui.theme.AfetColors
import com.afet.mesh.ui.victim.toDisplayLabel
import kotlin.math.roundToInt

/**
 * Gerçekçi Büyük Deprem Saha Simülatörü Kontrol Merkezi:
 * - Sekme 1 (Saha & Fizik): 14+ cihazlık Büyük Deprem Senaryosu, Auto-Tick (1x/5x/10x),
 *   Görevli Yürüyüşü ve Enkaz/Beton Zayıflaması (Attenuation) slider'ları.
 * - Sekme 2 (Sanal Cihazlar): Dinamik özel cihaz ekleme + her düğüme canlı pil/durum/RSSI müdahalesi.
 * - Sekme 3 (Yerel Test): Şehir bazlı WAKE_UP testi, yerel pil simülasyonu, 24s şehir değişim pop-up tetikleyici.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SimulationControlDialog(
    registeredCityCode: Int,
    operationCityCode: Int,
    batteryState: BatteryState,
    discoveredCount: Int,
    filteredOutCityPacketCount: Int,
    simulatedNodes: List<SimulatedFieldNode>,
    simulatorConfig: SimulatorConfig,
    simulatorTickCount: Int,
    onLoadMajorEarthquake: () -> Unit,
    onClearField: () -> Unit,
    onToggleAutoTick: (Boolean) -> Unit,
    onChangeSpeed: (Int) -> Unit,
    onRescuerWalkChange: (Int) -> Unit,
    onRubbleAttenuationChange: (Int) -> Unit,
    onAddCustomNode: (
        deviceId: String,
        label: String,
        cityCode: Int,
        bloodType: BloodType,
        medicalFlags: Int,
        batteryLevel: Int,
        state: SimulatedNodeState,
        baseRssi: Int,
        baseHopCount: Int,
    ) -> Unit,
    onDropNodeBattery: (String) -> Unit,
    onChangeNodeState: (String, SimulatedNodeState) -> Unit,
    onChangeNodeRssiOffset: (String, Int) -> Unit,
    onRemoveNode: (String) -> Unit,
    onSimulateWakeUpForCity: (Int) -> Unit,
    onSimulatedBatteryChange: (Int?) -> Unit,
    onSimulateIncomingBeep: (Boolean) -> Unit,
    onTriggerCityChangePopup: (Int) -> Unit,
    onOpenRescuerRadar: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    val tabs = listOf("Saha & Fizik", "Cihazlar (${simulatedNodes.size})", "Yerel Test")

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = AfetColors.BackgroundDark,
            topBar = {
                TopAppBar(
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = Icons.Default.Science,
                                contentDescription = null,
                                tint = AfetColors.RescuerCyan,
                            )
                            Spacer(modifier = Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = "Deprem Saha Simülatörü",
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = "Tick #$simulatorTickCount • Görünür: $discoveredCount • Filtrelenen: $filteredOutCityPacketCount",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = AfetColors.TextSecondary,
                                )
                            }
                        }
                    },
                    actions = {
                        IconButton(onClick = onDismiss) {
                            Icon(Icons.Default.Close, contentDescription = "Kapat")
                        }
                    },
                    colors = TopAppBarDefaults.topAppBarColors(
                        containerColor = AfetColors.SurfaceCard,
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
                PrimaryTabRow(
                    selectedTabIndex = selectedTab,
                    containerColor = AfetColors.SurfaceCard,
                    contentColor = AfetColors.RescuerCyan,
                ) {
                    tabs.forEachIndexed { index, title ->
                        Tab(
                            selected = selectedTab == index,
                            onClick = { selectedTab = index },
                            text = {
                                Text(
                                    text = title,
                                    fontWeight = if (selectedTab == index) FontWeight.Bold else FontWeight.Normal,
                                )
                            },
                        )
                    }
                }

                when (selectedTab) {
                    0 -> FieldAndPhysicsTab(
                        operationCityCode = operationCityCode,
                        config = simulatorConfig,
                        nodeCount = simulatedNodes.size,
                        onLoadMajorEarthquake = onLoadMajorEarthquake,
                        onClearField = onClearField,
                        onToggleAutoTick = onToggleAutoTick,
                        onChangeSpeed = onChangeSpeed,
                        onRescuerWalkChange = onRescuerWalkChange,
                        onRubbleAttenuationChange = onRubbleAttenuationChange,
                        onOpenRescuerRadar = {
                            onOpenRescuerRadar()
                            onDismiss()
                        },
                    )

                    1 -> VirtualDevicesTab(
                        defaultCityCode = if (operationCityCode == 0) registeredCityCode else operationCityCode,
                        nodes = simulatedNodes,
                        onAddCustomNode = onAddCustomNode,
                        onDropNodeBattery = onDropNodeBattery,
                        onChangeNodeState = onChangeNodeState,
                        onChangeNodeRssiOffset = onChangeNodeRssiOffset,
                        onRemoveNode = onRemoveNode,
                    )

                    else -> LocalDeviceTestsTab(
                        registeredCityCode = registeredCityCode,
                        batteryState = batteryState,
                        filteredOutCityPacketCount = filteredOutCityPacketCount,
                        onSimulateWakeUpForCity = { city ->
                            onSimulateWakeUpForCity(city)
                            val matchesLocal = city == CityCatalog.NATIONAL_CODE || city == registeredCityCode
                            if (matchesLocal) {
                                onDismiss()
                            }
                        },
                        onSimulatedBatteryChange = onSimulatedBatteryChange,
                        onSimulateIncomingBeep = { start ->
                            onSimulateIncomingBeep(start)
                            if (start) onDismiss()
                        },
                        onTriggerCityChangePopup = { targetCity ->
                            onTriggerCityChangePopup(targetCity)
                            onDismiss()
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun FieldAndPhysicsTab(
    operationCityCode: Int,
    config: SimulatorConfig,
    nodeCount: Int,
    onLoadMajorEarthquake: () -> Unit,
    onClearField: () -> Unit,
    onToggleAutoTick: (Boolean) -> Unit,
    onChangeSpeed: (Int) -> Unit,
    onRescuerWalkChange: (Int) -> Unit,
    onRubbleAttenuationChange: (Int) -> Unit,
    onOpenRescuerRadar: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.RescuerCyan.copy(alpha = 0.5f)),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Hazır Gerçekçi Deprem Senaryosu",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Operasyon şehri (${CityCatalog.formatLabel(operationCityCode)}) için farklı katlarda 8 kazazede, 3 köprü yaya (biri %29 sınırda) ve 3 komşu şehir misafiri (14 cihaz) oluşturur.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AfetColors.TextSecondary,
                )
                Button(
                    onClick = onLoadMajorEarthquake,
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(50.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AfetColors.EmergencyRed,
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Büyük Deprem Senaryosu Başlat (14 Cihaz)", fontWeight = FontWeight.Bold)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = onOpenRescuerRadar,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Radar, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Görevli Radarına Geç")
                    }
                    OutlinedButton(
                        onClick = onClearField,
                        enabled = nodeCount > 0,
                        modifier = Modifier.weight(1f),
                    ) {
                        Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(18.dp))
                        Spacer(modifier = Modifier.width(6.dp))
                        Text("Saha Temizle")
                    }
                }
            }
        }

        // Canlı Auto-Tick Döngüsü & Hız Çarpanı
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Canlı Dinamik Simülasyon (Auto-Tick)",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "±3 dBm RSSI dalgalanması, gerçek zamanlı pil tüketimi ve <%25 Bencil Mod köprü düşüşünü canlı üretir.",
                            style = MaterialTheme.typography.bodySmall,
                            color = AfetColors.TextSecondary,
                        )
                    }
                    Switch(
                        checked = config.autoTickEnabled,
                        onCheckedChange = onToggleAutoTick,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "Hız:",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                    )
                    listOf(1, 5, 10).forEach { speed ->
                        FilterChip(
                            selected = config.speedMultiplier == speed,
                            onClick = { onChangeSpeed(speed) },
                            label = { Text("${speed}x") },
                        )
                    }
                }
            }
        }

        // Çevresel & Fiziksel Etken Kontrolleri
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    text = "Çevresel & Fiziksel Etken Kontrolleri",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )

                // Görevli Yürüyüşü
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Görevli Yürüyüşü / Enkaza Yaklaşma",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "${if (config.rescuerWalkDeltaDb > 0) "+" else ""}${config.rescuerWalkDeltaDb} dB",
                        style = MaterialTheme.typography.labelMedium,
                        color = AfetColors.RescuerCyan,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Slider(
                    value = config.rescuerWalkDeltaDb.toFloat(),
                    onValueChange = { onRescuerWalkChange(it.roundToInt()) },
                    valueRange = -20f..20f,
                )

                HorizontalDivider(color = AfetColors.OutlineSubtle)

                // Enkaz / Beton Kalınlığı
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = "Enkaz / Beton Kalınlığı (Zayıflama)",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Text(
                        text = "-${config.rubbleAttenuationDb} dB",
                        style = MaterialTheme.typography.labelMedium,
                        color = AfetColors.WarningAmber,
                        fontWeight = FontWeight.Bold,
                    )
                }
                Slider(
                    value = config.rubbleAttenuationDb.toFloat(),
                    onValueChange = { onRubbleAttenuationChange(it.roundToInt()) },
                    valueRange = 0f..35f,
                    colors = SliderDefaults.colors(
                        thumbColor = AfetColors.WarningAmber,
                        activeTrackColor = AfetColors.WarningAmber,
                    ),
                )
                Text(
                    text = "Yüksek zayıflama doğrudan menzili keser; aynı şehirde pili >=%25 olan KÖPRÜ varsa multi-hop ile aktarım sürer.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AfetColors.TextSecondary,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VirtualDevicesTab(
    defaultCityCode: Int,
    nodes: List<SimulatedFieldNode>,
    onAddCustomNode: (
        String,
        String,
        Int,
        BloodType,
        Int,
        Int,
        SimulatedNodeState,
        Int,
        Int,
    ) -> Unit,
    onDropNodeBattery: (String) -> Unit,
    onChangeNodeState: (String, SimulatedNodeState) -> Unit,
    onChangeNodeRssiOffset: (String, Int) -> Unit,
    onRemoveNode: (String) -> Unit,
) {
    var showAddForm by rememberSaveable { mutableStateOf(false) }
    var showCityPicker by rememberSaveable { mutableStateOf(false) }

    var newId by rememberSaveable { mutableStateOf("T${(100..999).random()}") }
    var newLabel by rememberSaveable { mutableStateOf("Sanal Kazazede") }
    var newCityCode by rememberSaveable(defaultCityCode) { mutableIntStateOf(defaultCityCode) }
    var newBlood by remember { mutableStateOf(BloodType.O_NEGATIVE) }
    var newMedicalFlags by rememberSaveable { mutableIntStateOf(MedicalCondition.ASTHMA_COPD.bitMask) }
    var newBattery by rememberSaveable { mutableIntStateOf(45) }
    var newState by remember { mutableStateOf(SimulatedNodeState.TRAPPED) }
    var newRssi by rememberSaveable { mutableIntStateOf(-68) }
    var newHop by rememberSaveable { mutableIntStateOf(0) }

    if (showCityPicker) {
        CityPickerDialog(
            title = "Sanal Cihaz Şehri Seç",
            selectedCityCode = newCityCode,
            includeNationalOption = false,
            onCitySelected = { newCityCode = it },
            onDismiss = { showCityPicker = false },
        )
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            OutlinedButton(
                onClick = { showAddForm = !showAddForm },
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(Icons.Default.Add, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (showAddForm) "Yeni Cihaz Formunu Gizle" else "Yeni Sanal Cihaz Ekle (1..30+)")
            }

            AnimatedVisibility(visible = showAddForm) {
                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
                    border = BorderStroke(1.dp, AfetColors.RescuerCyan),
                ) {
                    Column(
                        modifier = Modifier.padding(14.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = newId,
                                onValueChange = { if (it.length <= 4) newId = it.uppercase() },
                                label = { Text("4 Haneli ID") },
                                singleLine = true,
                                modifier = Modifier.weight(1f),
                            )
                            OutlinedTextField(
                                value = newLabel,
                                onValueChange = { newLabel = it },
                                label = { Text("Etiket / Konum") },
                                singleLine = true,
                                modifier = Modifier.weight(1.6f),
                            )
                        }

                        OutlinedButton(
                            onClick = { showCityPicker = true },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Icon(Icons.Default.LocationCity, contentDescription = null)
                            Spacer(modifier = Modifier.width(8.dp))
                            Text("Şehir: ${CityCatalog.formatLabel(newCityCode)}")
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            SimulatedNodeState.entries.forEach { st ->
                                FilterChip(
                                    selected = newState == st,
                                    onClick = { newState = st },
                                    label = { Text(st.label) },
                                )
                            }
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            BloodType.entries.forEach { blood ->
                                FilterChip(
                                    selected = newBlood == blood,
                                    onClick = { newBlood = blood },
                                    label = { Text(blood.toDisplayLabel()) },
                                )
                            }
                        }

                        Text("Hastalık Etiketleri:", style = MaterialTheme.typography.labelMedium)
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            MedicalCondition.entries.forEach { cond ->
                                val selected = (newMedicalFlags and cond.bitMask) != 0
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        newMedicalFlags = newMedicalFlags xor cond.bitMask
                                    },
                                    label = { Text(cond.label) },
                                )
                            }
                        }

                        Text("Pil: %$newBattery • RSSI: $newRssi dBm • Hop: $newHop", style = MaterialTheme.typography.labelMedium)
                        Slider(
                            value = newBattery.toFloat(),
                            onValueChange = { newBattery = it.roundToInt() },
                            valueRange = 5f..100f,
                        )
                        Slider(
                            value = newRssi.toFloat(),
                            onValueChange = { newRssi = it.roundToInt() },
                            valueRange = -98f..-45f,
                        )
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text("Hop:", style = MaterialTheme.typography.labelMedium)
                            listOf(0, 1, 2, 4, 7).forEach { h ->
                                FilterChip(
                                    selected = newHop == h,
                                    onClick = { newHop = h },
                                    label = { Text("$h") },
                                )
                            }
                        }

                        Button(
                            onClick = {
                                onAddCustomNode(
                                    newId,
                                    newLabel,
                                    newCityCode,
                                    newBlood,
                                    newMedicalFlags,
                                    newBattery,
                                    newState,
                                    newRssi,
                                    newHop,
                                )
                                newId = "N${(100..999).random()}"
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text("Sanal Cihazı Sahaya Ekle", fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        if (nodes.isEmpty()) {
            item {
                Text(
                    text = "Sahada henüz sanal cihaz yok. Yukarıdan yeni cihaz ekleyin veya 'Saha & Fizik' sekmesinden Büyük Deprem Senaryosunu başlatın.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AfetColors.TextSecondary,
                )
            }
        } else {
            items(nodes, key = { it.deviceId }) { node ->
                SimulatedNodeInterventionCard(
                    node = node,
                    onDropBattery = { onDropNodeBattery(node.deviceId) },
                    onChangeState = { st -> onChangeNodeState(node.deviceId, st) },
                    onChangeRssiOffset = { offset -> onChangeNodeRssiOffset(node.deviceId, offset) },
                    onRemove = { onRemoveNode(node.deviceId) },
                )
            }
        }
    }
}

@Composable
private fun SimulatedNodeInterventionCard(
    node: SimulatedFieldNode,
    onDropBattery: () -> Unit,
    onChangeState: (SimulatedNodeState) -> Unit,
    onChangeRssiOffset: (Int) -> Unit,
    onRemove: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
        border = BorderStroke(
            width = 1.dp,
            color = when {
                node.state == SimulatedNodeState.DISCONNECTED -> AfetColors.OutlineSubtle
                node.isSelfishMode -> AfetColors.WarningAmber
                node.state == SimulatedNodeState.TRAPPED -> AfetColors.EmergencyRed.copy(alpha = 0.7f)
                else -> AfetColors.SafeEmerald.copy(alpha = 0.7f)
            },
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "${node.deviceId} • ${node.label}",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = "${CityCatalog.formatLabel(node.cityCode)} • ${node.bloodType.toDisplayLabel()} • ${node.state.label} • Pil %${node.batteryPercent}" +
                            if (node.isSelfishMode) " (Bencil Mod)" else "",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (node.isSelfishMode) AfetColors.WarningAmber else AfetColors.TextSecondary,
                    )
                }
                IconButton(onClick = onRemove) {
                    Icon(Icons.Default.Delete, contentDescription = "Sil", tint = AfetColors.TextSecondary)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                OutlinedButton(
                    onClick = onDropBattery,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("-15% Pil", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = { onChangeState(SimulatedNodeState.RELAY_SAFE) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.WifiTethering, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Kurtarıldı", style = MaterialTheme.typography.labelSmall)
                }
                OutlinedButton(
                    onClick = { onChangeState(SimulatedNodeState.DISCONNECTED) },
                    modifier = Modifier.weight(1f),
                ) {
                    Icon(Icons.Default.SignalWifiOff, contentDescription = null, modifier = Modifier.size(14.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Kes", style = MaterialTheme.typography.labelSmall)
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "Mesafe (${if (node.rssiOffsetDb > 0) "+" else ""}${node.rssiOffsetDb} dB)",
                    style = MaterialTheme.typography.labelSmall,
                    color = AfetColors.RescuerCyan,
                )
                Slider(
                    value = node.rssiOffsetDb.toFloat(),
                    onValueChange = { onChangeRssiOffset(it.roundToInt()) },
                    valueRange = -25f..25f,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun LocalDeviceTestsTab(
    registeredCityCode: Int,
    batteryState: BatteryState,
    filteredOutCityPacketCount: Int,
    onSimulateWakeUpForCity: (Int) -> Unit,
    onSimulatedBatteryChange: (Int?) -> Unit,
    onSimulateIncomingBeep: (Boolean) -> Unit,
    onTriggerCityChangePopup: (Int) -> Unit,
) {
    val neighborCityCode = if (registeredCityCode == 61) 25 else 61
    val defaultPopupTargetCity = if (registeredCityCode == 6) 34 else 6
    var selectedPopupCity by rememberSaveable { mutableIntStateOf(defaultPopupTargetCity) }
    var showPopupCityPicker by rememberSaveable { mutableStateOf(false) }

    if (showPopupCityPicker) {
        CityPickerDialog(
            title = "Algılanacak Yeni Şehir Seç",
            selectedCityCode = selectedPopupCity,
            includeNationalOption = false,
            onCitySelected = { selectedPopupCity = it },
            onDismiss = { showPopupCityPicker = false },
        )
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        // 1. Şehir İzolasyonlu WAKE_UP Testi
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.EmergencyRed.copy(alpha = 0.6f)),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Bu Cihaza WAKE_UP Sinyali Gönder",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Kayıtlı Şehir: ${CityCatalog.formatLabel(registeredCityCode)} • Şehir İzolasyonu ile Engellenen Paket: $filteredOutCityPacketCount",
                    style = MaterialTheme.typography.bodySmall,
                    color = AfetColors.TextSecondary,
                )
                Button(
                    onClick = { onSimulateWakeUpForCity(registeredCityCode) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AfetColors.EmergencyRed,
                        contentColor = Color.White,
                    ),
                ) {
                    Icon(Icons.Default.NotificationsActive, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Aynı Şehir WAKE_UP (${CityCatalog.getName(registeredCityCode)})", fontWeight = FontWeight.Bold)
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onSimulateWakeUpForCity(neighborCityCode) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Farklı Şehir (${CityCatalog.getName(neighborCityCode)})")
                    }
                    FilledTonalButton(
                        onClick = { onSimulateWakeUpForCity(CityCatalog.NATIONAL_CODE) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Ulusal (00)")
                    }
                }
            }
        }

        // 1b. Uzaktan Düdük (BEEP_REQUEST) Testi
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.WarningAmber.copy(alpha = 0.6f)),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "Görevliden Uzaktan Düdük İsteği",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Görevli radarda bu cihazı seçip 'Düdük Çaldır' demiş gibi BEEP_REQUEST paketi enjekte eder. Cihaz 20 sn yüksek sesle öter.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AfetColors.TextSecondary,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Button(
                        onClick = { onSimulateIncomingBeep(true) },
                        modifier = Modifier.weight(1f),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = AfetColors.WarningAmber,
                            contentColor = AfetColors.OledBlack,
                        ),
                    ) {
                        Text("Düdük İsteği Gönder", fontWeight = FontWeight.Bold)
                    }
                    OutlinedButton(
                        onClick = { onSimulateIncomingBeep(false) },
                        modifier = Modifier.weight(1f),
                    ) {
                        Text("Durdurma İsteği")
                    }
                }
            }
        }

        // 2. Yerel Pil Simülasyonu
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(
                1.dp,
                if (batteryState.isLowBatteryMode) AfetColors.WarningAmber else AfetColors.OutlineSubtle,
            ),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = if (batteryState.isLowBatteryMode) {
                                Icons.Default.BatteryAlert
                            } else {
                                Icons.Default.BatteryFull
                            },
                            contentDescription = null,
                            tint = if (batteryState.isLowBatteryMode) AfetColors.WarningAmber else AfetColors.SafeEmerald,
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text("Yerel Pil Simülasyonu", style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                    }
                    Text(
                        text = "%${batteryState.effectiveLevel}" + if (batteryState.isSimulated) " (Simüle)" else "",
                        fontWeight = FontWeight.Bold,
                        color = if (batteryState.isLowBatteryMode) AfetColors.WarningAmber else AfetColors.SafeEmerald,
                    )
                }
                Slider(
                    value = batteryState.effectiveLevel.toFloat(),
                    onValueChange = { onSimulatedBatteryChange(it.roundToInt().coerceIn(5, 100)) },
                    valueRange = 5f..100f,
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = if (batteryState.isLowBatteryMode) {
                            "Bencil Mod Aktif (<%25)"
                        } else {
                            "Normal Güç Politikası"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = AfetColors.TextSecondary,
                    )
                    OutlinedButton(
                        onClick = { onSimulatedBatteryChange(null) },
                        enabled = batteryState.isSimulated,
                    ) {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Gerçek Pil")
                    }
                }
            }
        }

        // 3. 24 Saatlik Şehir Değişikliği Pop-up Testi
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.RescuerCyan.copy(alpha = 0.5f)),
        ) {
            Column(
                modifier = Modifier.padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = "24 Saatlik Şehir Değişikliği Algılama Testi",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                )
                OutlinedButton(
                    onClick = { showPopupCityPicker = true },
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Icon(Icons.Default.LocationCity, contentDescription = null)
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Hedef Yeni Şehir: ${CityCatalog.formatLabel(selectedPopupCity)}")
                }
                Button(
                    onClick = { onTriggerCityChangePopup(selectedPopupCity) },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AfetColors.RescuerCyan,
                        contentColor = AfetColors.OledBlack,
                    ),
                ) {
                    Text("24 Saatlik Şehir Değişikliği Pop-up'ını Şimdi Tetikle", fontWeight = FontWeight.Bold)
                }
            }
        }
    }
}
