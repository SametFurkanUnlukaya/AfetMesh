package com.afet.mesh.ui.rescuer

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.TrendingDown
import androidx.compose.material.icons.automirrored.filled.TrendingFlat
import androidx.compose.material.icons.automirrored.filled.TrendingUp
import androidx.compose.material.icons.filled.Badge
import androidx.compose.material.icons.filled.BatteryAlert
import androidx.compose.material.icons.filled.BatteryFull
import androidx.compose.material.icons.filled.Campaign
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.FilterAlt
import androidx.compose.material.icons.filled.Hub
import androidx.compose.material.icons.filled.LocationCity
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.MedicalServices
import androidx.compose.material.icons.filled.NotificationsActive
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Route
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.afet.mesh.ble.BleEngineState
import com.afet.mesh.model.CityCatalog
import com.afet.mesh.model.DiscoveredNode
import com.afet.mesh.model.MeshEdge
import com.afet.mesh.ui.components.CityPickerDialog
import com.afet.mesh.ui.theme.AfetColors
import com.afet.mesh.ui.victim.toDisplayLabel
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Arama Kurtarma Görevlisi kurumsal kimlik doğrulama ve Operasyon Şehri seçim ekranı.
 */
@Composable
fun RescuerLoginScreen(
    initialOperationCityCode: Int,
    authError: String?,
    onClearError: () -> Unit,
    onLogin: (username: String, password: String, operationCityCode: Int) -> Boolean,
    onBackToModeSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var username by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var passwordVisible by rememberSaveable { mutableStateOf(false) }
    var selectedOperationCity by rememberSaveable(initialOperationCityCode) {
        mutableIntStateOf(initialOperationCityCode)
    }
    var showCityPicker by rememberSaveable { mutableStateOf(false) }

    if (showCityPicker) {
        CityPickerDialog(
            title = "Operasyon Şehri Seç (81 İl / Ulusal)",
            selectedCityCode = selectedOperationCity,
            includeNationalOption = true,
            onCitySelected = { selectedOperationCity = it },
            onDismiss = { showCityPicker = false },
        )
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
            border = BorderStroke(1.dp, AfetColors.RescuerCyan.copy(alpha = 0.6f)),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Badge,
                        contentDescription = null,
                        tint = AfetColors.RescuerCyan,
                        modifier = Modifier.size(30.dp),
                    )
                    Column {
                        Text(
                            text = "Arama Kurtarma Yetkili Girişi",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Black,
                        )
                        Text(
                            text = "Kurumsal Operasyon Kontrol Merkezi",
                            style = MaterialTheme.typography.bodySmall,
                            color = AfetColors.TextSecondary,
                        )
                    }
                }

                OutlinedTextField(
                    value = username,
                    onValueChange = {
                        username = it
                        onClearError()
                    },
                    label = { Text("Yetkili Kullanıcı Adı") },
                    placeholder = { Text("afad") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        onClearError()
                    },
                    label = { Text("Kurumsal Şifre") },
                    placeholder = { Text("••••") },
                    singleLine = true,
                    leadingIcon = { Icon(Icons.Default.Lock, contentDescription = null) },
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) {
                                    Icons.Default.VisibilityOff
                                } else {
                                    Icons.Default.Visibility
                                },
                                contentDescription = "Şifreyi Göster/Gizle",
                            )
                        }
                    },
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    modifier = Modifier.fillMaxWidth(),
                )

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
                        text = "Operasyon Şehri: ${CityCatalog.formatLabel(selectedOperationCity)}",
                        fontWeight = FontWeight.SemiBold,
                    )
                }

                if (authError != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                    ) {
                        Text(
                            text = authError,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                Button(
                    onClick = { onLogin(username, password, selectedOperationCity) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(54.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AfetColors.RescuerCyan,
                        contentColor = AfetColors.OledBlack,
                    ),
                ) {
                    Text("Yetkili Girişi Yap", fontWeight = FontWeight.ExtraBold)
                }

                Text(
                    text = "Demo Kurumsal Bilgi: Kullanıcı adı 'afad', Şifre '1122'",
                    style = MaterialTheme.typography.labelSmall,
                    color = AfetColors.TextSecondary,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }

        Spacer(modifier = Modifier.height(14.dp))

        OutlinedButton(
            onClick = onBackToModeSelection,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text("Mod Seçimine Dön")
        }
    }
}

@Composable
fun RescuerDashboardScreen(
    localDeviceId: String,
    discoveredNodes: List<DiscoveredNode>,
    meshEdges: List<MeshEdge>,
    isTopologyGraphMode: Boolean,
    isScanning: Boolean,
    bleState: BleEngineState,
    operationCityCode: Int,
    includeGuestCities: Boolean,
    filteredOutCityPacketCount: Int,
    activeBeepTargets: Set<String>,
    onToggleRemoteBeep: (String) -> Unit,
    onSetTopologyGraphMode: (Boolean) -> Unit,
    onChangeOperationCity: (Int) -> Unit,
    onToggleIncludeGuestCities: (Boolean) -> Unit,
    onToggleScanning: () -> Unit,
    onRefreshStaleNodes: () -> Unit,
    onBackToModeSelection: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var currentTimeMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    var showCityPicker by rememberSaveable { mutableStateOf(false) }
    var selectedNodeId by rememberSaveable { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val coroutineScope = rememberCoroutineScope()

    // Seçili düğüm listeden tamamen düşerse seçimi temizle
    LaunchedEffect(discoveredNodes, selectedNodeId) {
        if (selectedNodeId != null && discoveredNodes.none { it.deviceId == selectedNodeId }) {
            selectedNodeId = null
        }
    }

    LaunchedEffect(Unit) {
        while (true) {
            currentTimeMs = System.currentTimeMillis()
            onRefreshStaleNodes()
            delay(1_000L)
        }
    }

    if (showCityPicker) {
        CityPickerDialog(
            title = "Operasyon Şehri Değiştir",
            selectedCityCode = operationCityCode,
            includeNationalOption = true,
            onCitySelected = onChangeOperationCity,
            onDismiss = { showCityPicker = false },
        )
    }

    val trappedCount = discoveredNodes.count { it.isTrapped && !it.isStale }
    val criticalCount = discoveredNodes.count {
        it.isTrapped && !it.isStale && (it.isCriticalBattery || it.hasCriticalMedicalCondition)
    }
    val relayCount = discoveredNodes.count { !it.isTrapped && !it.isStale }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        state = listState,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            RescuerControlHeader(
                isScanning = isScanning,
                bleState = bleState,
                operationCityCode = operationCityCode,
                includeGuestCities = includeGuestCities,
                filteredOutCityPacketCount = filteredOutCityPacketCount,
                trappedCount = trappedCount,
                criticalCount = criticalCount,
                relayCount = relayCount,
                onOpenCityPicker = { showCityPicker = true },
                onToggleIncludeGuestCities = onToggleIncludeGuestCities,
                onToggleScanning = onToggleScanning,
            )
        }

        item {
            RescuerRadarCard(
                localDeviceId = localDeviceId,
                nodes = discoveredNodes,
                edges = meshEdges,
                isTopologyGraphMode = isTopologyGraphMode,
                isRadarActive = isScanning || discoveredNodes.isNotEmpty(),
                operationCityCode = operationCityCode,
                selectedNodeId = selectedNodeId,
                beepingNodeIds = activeBeepTargets,
                onSelectNode = { tappedId ->
                    selectedNodeId = if (selectedNodeId == tappedId) null else tappedId
                },
                onToggleRemoteBeep = onToggleRemoteBeep,
                onSetTopologyGraphMode = onSetTopologyGraphMode,
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = "Akıllı Triyaj Listesi (${discoveredNodes.size})",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                )
                Text(
                    text = "Öncelik: Enkaz + Pil<%25 + Hastalık",
                    style = MaterialTheme.typography.labelSmall,
                    color = AfetColors.EmergencyRed,
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }

        if (discoveredNodes.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
                    border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Radar,
                            contentDescription = null,
                            tint = AfetColors.RescuerCyan,
                            modifier = Modifier.size(36.dp),
                        )
                        Text(
                            text = "Bu operasyon şehrinde sinyal bekleniyor",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "WAKE_UP taramasını başlatın veya sağ üstteki Simülasyon ikonu üzerinden Büyük Deprem Senaryosunu çalıştırın.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }
            }
        } else {
            items(
                items = discoveredNodes,
                key = { it.deviceId },
            ) { node ->
                TriageNodeCard(
                    node = node,
                    operationCityCode = operationCityCode,
                    currentTimeMs = currentTimeMs,
                    isSelected = node.deviceId == selectedNodeId,
                    isBeeping = node.deviceId in activeBeepTargets,
                    onSelect = {
                        // Karttan seçilen düğümü radarda göster ve radar kartına kaydır
                        selectedNodeId = node.deviceId
                        coroutineScope.launch { listState.animateScrollToItem(1) }
                    },
                    onToggleBeep = { onToggleRemoteBeep(node.deviceId) },
                )
            }
        }

        item {
            Spacer(modifier = Modifier.height(4.dp))
            OutlinedButton(
                onClick = onBackToModeSelection,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text("Mod Seçimine Dön")
            }
        }
    }
}

@Composable
private fun RescuerControlHeader(
    isScanning: Boolean,
    bleState: BleEngineState,
    operationCityCode: Int,
    includeGuestCities: Boolean,
    filteredOutCityPacketCount: Int,
    trappedCount: Int,
    criticalCount: Int,
    relayCount: Int,
    onOpenCityPicker: () -> Unit,
    onToggleIncludeGuestCities: (Boolean) -> Unit,
    onToggleScanning: () -> Unit,
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceCard),
        border = BorderStroke(
            width = 1.dp,
            color = if (isScanning) AfetColors.RescuerCyan else AfetColors.OutlineSubtle,
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Button(
                onClick = onToggleScanning,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(60.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isScanning) AfetColors.EmergencyRed else AfetColors.RescuerCyan,
                    contentColor = if (isScanning) Color.White else AfetColors.OledBlack,
                ),
            ) {
                Icon(
                    imageVector = if (isScanning) Icons.Default.NotificationsActive else Icons.Default.Radar,
                    contentDescription = null,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isScanning) {
                        "TARAMAYI VE YAYINI DURDUR"
                    } else {
                        "TARAMAYI BAŞLAT / AĞI UYANDIR (WAKE_UP YAYINLA)"
                    },
                    fontWeight = FontWeight.ExtraBold,
                    textAlign = TextAlign.Center,
                )
            }

            OutlinedButton(
                onClick = onOpenCityPicker,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Icon(
                    imageVector = Icons.Default.LocationCity,
                    contentDescription = null,
                    tint = AfetColors.RescuerCyan,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = "Operasyon Şehri: ${CityCatalog.formatLabel(operationCityCode)}",
                    fontWeight = FontWeight.SemiBold,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Misafir / Diğer Şehirleri de Göster (Ulusal Filtre)",
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = Icons.Default.FilterAlt,
                            contentDescription = null,
                            tint = AfetColors.WarningAmber,
                            modifier = Modifier.size(14.dp),
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "Farklı şehir filtrelenen paket: $filteredOutCityPacketCount",
                            style = MaterialTheme.typography.labelSmall,
                            color = AfetColors.WarningAmber,
                        )
                    }
                }
                Switch(
                    checked = includeGuestCities,
                    onCheckedChange = onToggleIncludeGuestCities,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SummaryBadge(
                    label = "Enkazda",
                    value = "$trappedCount",
                    color = AfetColors.EmergencyRed,
                    modifier = Modifier.weight(1f),
                )
                SummaryBadge(
                    label = "Kritik Triyaj",
                    value = "$criticalCount",
                    color = AfetColors.WarningAmber,
                    modifier = Modifier.weight(1f),
                )
                SummaryBadge(
                    label = "Köprü",
                    value = "$relayCount",
                    color = AfetColors.SafeEmerald,
                    modifier = Modifier.weight(1f),
                )
            }

            Text(
                text = "BLE Durumu: ${rescuerBleStateText(bleState)}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun SummaryBadge(
    label: String,
    value: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        color = AfetColors.SurfaceElevated,
        shape = MaterialTheme.shapes.medium,
        border = BorderStroke(1.dp, color.copy(alpha = 0.45f)),
    ) {
        Column(
            modifier = Modifier.padding(vertical = 8.dp, horizontal = 6.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Text(
                text = value,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Black,
                color = color,
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RescuerRadarCard(
    localDeviceId: String,
    nodes: List<DiscoveredNode>,
    edges: List<MeshEdge>,
    isTopologyGraphMode: Boolean,
    isRadarActive: Boolean,
    operationCityCode: Int,
    selectedNodeId: String?,
    beepingNodeIds: Set<String>,
    onSelectNode: (String) -> Unit,
    onToggleRemoteBeep: (String) -> Unit,
    onSetTopologyGraphMode: (Boolean) -> Unit,
) {
    val selectedNode = remember(selectedNodeId, nodes) {
        nodes.firstOrNull { it.deviceId == selectedNodeId }
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = Color(0xFF07111A)),
        border = BorderStroke(1.dp, AfetColors.OutlineSubtle),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = if (isTopologyGraphMode) {
                            "İŞBİRLİKÇİ MESH TOPOLOJİ HARİTASI"
                        } else {
                            "CANLI BLE MESAFE RADARI"
                        },
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = AfetColors.RescuerCyan,
                    )
                    Text(
                        text = if (isTopologyGraphMode) {
                            "${nodes.size} düğüm • ${edges.size} bağlantı (${edges.count { !it.isStale }} aktif)"
                        } else if (isRadarActive) {
                            "Aktif Tarama"
                        } else {
                            "Beklemede"
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isRadarActive) AfetColors.SafeEmerald else AfetColors.TextSecondary,
                    )
                }
            }

            // Tek dokunuşla Mesh Topoloji <-> Klasik Mesafe Halkası Radarı geçişi
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                FilterChip(
                    selected = isTopologyGraphMode,
                    onClick = { onSetTopologyGraphMode(true) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Hub,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text("Mesh Topoloji", fontWeight = FontWeight.SemiBold) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AfetColors.RescuerCyan,
                        selectedLabelColor = AfetColors.OledBlack,
                        selectedLeadingIconColor = AfetColors.OledBlack,
                    ),
                    modifier = Modifier.weight(1f),
                )
                FilterChip(
                    selected = !isTopologyGraphMode,
                    onClick = { onSetTopologyGraphMode(false) },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Default.Radar,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                    label = { Text("Klasik Radar", fontWeight = FontWeight.SemiBold) },
                    colors = FilterChipDefaults.filterChipColors(
                        selectedContainerColor = AfetColors.RescuerCyan,
                        selectedLabelColor = AfetColors.OledBlack,
                        selectedLeadingIconColor = AfetColors.OledBlack,
                    ),
                    modifier = Modifier.weight(1f),
                )
            }

            if (isTopologyGraphMode) {
                TopologyGraphView(
                    localDeviceId = localDeviceId,
                    nodes = nodes,
                    edges = edges,
                    selectedNodeId = selectedNodeId,
                    beepingNodeIds = beepingNodeIds,
                    operationCityCode = operationCityCode,
                    onSelectNode = onSelectNode,
                )
            } else {
                ClassicDistanceRadarCanvas(
                    nodes = nodes,
                    isRadarActive = isRadarActive,
                    selectedNodeId = selectedNodeId,
                    beepingNodeIds = beepingNodeIds,
                    onSelectNode = onSelectNode,
                )
            }

            if (selectedNode == null && nodes.isNotEmpty()) {
                Text(
                    text = "İpucu: Bir düğüme dokunarak yön bulma ve uzaktan düdük panelini açın.",
                    style = MaterialTheme.typography.labelSmall,
                    color = AfetColors.TextSecondary,
                    textAlign = TextAlign.Center,
                )
            }

            AnimatedVisibility(visible = selectedNode != null) {
                selectedNode?.let { node ->
                    TargetHomingPanel(
                        node = node,
                        isBeeping = node.deviceId in beepingNodeIds,
                        onToggleBeep = { onToggleRemoteBeep(node.deviceId) },
                        onClose = { onSelectNode(node.deviceId) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TopologyGraphView(
    localDeviceId: String,
    nodes: List<DiscoveredNode>,
    edges: List<MeshEdge>,
    selectedNodeId: String?,
    beepingNodeIds: Set<String>,
    operationCityCode: Int,
    onSelectNode: (String) -> Unit,
) {
    val layoutEngine = remember { TopologyLayoutEngine() }
    var physicsTick by remember { mutableIntStateOf(0) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }
    val density = LocalDensity.current
    val textMeasurer = rememberTextMeasurer()

    val nodeLookup = remember(nodes) { nodes.associateBy { it.deviceId } }
    val selectedNode = selectedNodeId?.let { nodeLookup[it] }

    val highlightedPath = remember(selectedNodeId, localDeviceId, edges, selectedNode) {
        if (selectedNodeId == null) {
            emptyList()
        } else {
            layoutEngine.findPathToRescuer(
                targetNodeId = selectedNodeId,
                rescuerNodeId = localDeviceId,
                edges = edges,
                fallbackNode = selectedNode,
            )
        }
    }
    val highlightedPathNodeSet = remember(highlightedPath) { highlightedPath.toSet() }
    val highlightedEdgeKeys = remember(highlightedPath) {
        TopologyLayoutEngine.pathEdgeKeys(highlightedPath)
    }

    LaunchedEffect(localDeviceId, nodes, edges) {
        layoutEngine.syncNodes(
            rescuerNodeId = localDeviceId,
            discoveredNodes = nodes,
            edges = edges,
        )
        physicsTick++
        // Sönümlü yay-kuvvet yerleşimi (~3 sn sonra kendiliğinden durur)
        repeat(90) {
            layoutEngine.step(edges)
            physicsTick++
            delay(33L)
        }
    }

    val infiniteTransition = rememberInfiniteTransition(label = "topologyPulse")
    val pulseFactor by infiniteTransition.animateFloat(
        initialValue = 1.15f,
        targetValue = 1.95f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 850),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "topologyPulseFactor",
    )

    val dashEffect = remember {
        PathEffect.dashPathEffect(floatArrayOf(12f, 8f), 0f)
    }

    val positionsSnapshot = remember(physicsTick) {
        layoutEngine.snapshotPositions()
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(290.dp)
            .onSizeChanged { canvasSize = it }
            .pointerInput(localDeviceId, physicsTick, canvasSize) {
                val hitRadiusPx = with(density) { 28.dp.toPx() }
                val paddingPx = with(density) { 12.dp.toPx() }
                detectTapGestures { tapOffset ->
                    if (canvasSize.width == 0 || canvasSize.height == 0) return@detectTapGestures
                    val centerX = canvasSize.width / 2f
                    val centerY = canvasSize.height / 2f
                    val maxRadius = (minOf(canvasSize.width, canvasSize.height) / 2f - paddingPx)
                        .coerceAtLeast(1f)

                    var closestId: String? = null
                    var closestDist = Float.MAX_VALUE
                    for ((id, pos) in layoutEngine.snapshotPositions()) {
                        if (id == localDeviceId) continue
                        val px = centerX + pos.x * maxRadius
                        val py = centerY + pos.y * maxRadius
                        val dist = hypot(tapOffset.x - px, tapOffset.y - py)
                        if (dist <= hitRadiusPx && dist < closestDist) {
                            closestDist = dist
                            closestId = id
                        }
                    }
                    closestId?.let(onSelectNode)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxRadius = size.minDimension / 2f - 12.dp.toPx()

            // Arka plan mesafe referans halkaları
            listOf(0.33f, 0.66f, 1.0f).forEach { factor ->
                drawCircle(
                    color = AfetColors.RescuerCyan.copy(alpha = 0.14f),
                    radius = maxRadius * factor,
                    center = center,
                    style = Stroke(width = 1.dp.toPx()),
                )
            }

            fun toScreen(pos: GraphNodePosition): Offset = Offset(
                x = center.x + pos.x * maxRadius,
                y = center.y + pos.y * maxRadius,
            )

            // 1. Önce kenarları (MeshEdge) çiz
            for (edge in edges) {
                val posA = positionsSnapshot[edge.nodeA] ?: continue
                val posB = positionsSnapshot[edge.nodeB] ?: continue
                val start = toScreen(posA)
                val end = toScreen(posB)
                val isPathEdge = edge.edgeKey in highlightedEdgeKeys

                val lineColor = when {
                    isPathEdge -> AfetColors.WarningAmber
                    edge.isStale -> AfetColors.TextSecondary.copy(alpha = 0.35f)
                    else -> AfetColors.RescuerCyan.copy(alpha = 0.55f)
                }
                val strokeWidth = when {
                    isPathEdge -> 3.5.dp.toPx()
                    edge.isStale -> 1.5.dp.toPx()
                    else -> 2.dp.toPx()
                }

                drawLine(
                    color = lineColor,
                    start = start,
                    end = end,
                    strokeWidth = strokeWidth,
                    pathEffect = if (edge.isStale && !isPathEdge) dashEffect else null,
                    cap = StrokeCap.Round,
                )

                // Aktif (veya seçili yol) kenarların ortasına tahmini metre etiketi yaz
                if (!edge.isStale || isPathEdge) {
                    val mid = Offset((start.x + end.x) / 2f, (start.y + end.y) / 2f)
                    val distText = "~${edge.estimatedDistanceMeters}m"
                    val measured = textMeasurer.measure(
                        text = distText,
                        style = TextStyle(
                            color = if (isPathEdge) AfetColors.WarningAmber else Color(0xFFBAE6FD),
                            fontSize = 8.5.sp,
                            fontWeight = if (isPathEdge) FontWeight.Bold else FontWeight.Medium,
                        ),
                    )
                    drawText(
                        textLayoutResult = measured,
                        topLeft = Offset(
                            x = (mid.x - measured.size.width / 2f).coerceIn(0f, size.width - measured.size.width),
                            y = (mid.y - measured.size.height / 2f).coerceIn(0f, size.height - measured.size.height),
                        ),
                    )
                }
            }

            // 2. Düğümleri (Nodes) çiz
            for ((id, pos) in positionsSnapshot) {
                val screenPos = toScreen(pos)
                val isRescuer = id == localDeviceId
                val nodeInfo = nodeLookup[id]
                val isHighlightedNode = id in highlightedPathNodeSet
                val isSelected = id == selectedNodeId
                val isTrapped = nodeInfo?.isTrapped == true
                val isStale = nodeInfo?.isStale == true
                val isSelfish = nodeInfo?.isCriticalBattery == true
                val isUrgent = nodeInfo != null &&
                    !isStale &&
                    isTrapped &&
                    (nodeInfo.isCriticalBattery || nodeInfo.hasCriticalMedicalCondition)

                val fillColor = when {
                    isRescuer -> AfetColors.SafeEmerald
                    isStale -> Color(0xFF475569)
                    isTrapped -> AfetColors.EmergencyRed
                    else -> AfetColors.RescuerCyan
                }

                val baseRadius = when {
                    isRescuer -> 9.dp.toPx()
                    isSelected -> 8.5.dp.toPx()
                    isTrapped -> 7.5.dp.toPx()
                    else -> 6.5.dp.toPx()
                }

                if (isUrgent) {
                    drawCircle(
                        color = AfetColors.EmergencyRed.copy(alpha = 0.30f),
                        radius = baseRadius * pulseFactor,
                        center = screenPos,
                    )
                }

                // Uzaktan düdük çalan düğümde amber ses dalgası halkaları
                if (id in beepingNodeIds) {
                    drawBeepWaves(center = screenPos, baseRadius = baseRadius, pulseFactor = pulseFactor)
                }

                if (isHighlightedNode) {
                    drawCircle(
                        color = if (isSelected) Color.White else AfetColors.WarningAmber,
                        radius = baseRadius + 4.dp.toPx(),
                        center = screenPos,
                        style = Stroke(width = 2.2.dp.toPx()),
                    )
                }

                drawCircle(
                    color = fillColor,
                    radius = baseRadius,
                    center = screenPos,
                )

                // <%25 Bencil Mod düğümünde turuncu uyarı çerçevesi
                if (isSelfish && !isRescuer) {
                    drawCircle(
                        color = AfetColors.EmergencyOrange,
                        radius = baseRadius + 1.5.dp.toPx(),
                        center = screenPos,
                        style = Stroke(width = 2.5.dp.toPx()),
                    )
                } else if (isRescuer) {
                    drawCircle(
                        color = Color.White,
                        radius = 3.5.dp.toPx(),
                        center = screenPos,
                    )
                }

                val labelText = if (isRescuer) "GÖREVLİ" else id
                val labelMeasured = textMeasurer.measure(
                    text = labelText,
                    style = TextStyle(
                        color = when {
                            isSelected || isHighlightedNode -> AfetColors.WarningAmber
                            isRescuer -> AfetColors.SafeEmerald
                            isStale -> Color(0xFF94A3B8)
                            else -> Color.White
                        },
                        fontSize = if (isRescuer) 9.5.sp else 9.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                drawText(
                    textLayoutResult = labelMeasured,
                    topLeft = Offset(
                        x = (screenPos.x + baseRadius + 4.dp.toPx())
                            .coerceAtMost(size.width - labelMeasured.size.width),
                        y = (screenPos.y - labelMeasured.size.height / 2f)
                            .coerceIn(0f, size.height - labelMeasured.size.height),
                    ),
                )
            }
        }
    }

    // Renk ve Çizgi Açıklaması
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        RadarLegendDot(color = AfetColors.SafeEmerald, label = "Görevli")
        RadarLegendDot(color = AfetColors.EmergencyRed, label = "Enkazda")
        RadarLegendDot(color = AfetColors.RescuerCyan, label = "Köprü")
        RadarLegendDot(color = AfetColors.EmergencyOrange, label = "Bencil (<%25)")
        RadarLegendDot(color = Color(0xFF475569), label = "Kopan / Bayat")
    }

    // Düğüme dokunulduğunda açılan bağlantı yolu & tıbbi etiket kartı (yön bulma paneli radar kartında)
    AnimatedVisibility(visible = selectedNode != null) {
        selectedNode?.let { node ->
            val pathLabels = highlightedPath.map { id ->
                if (id == localDeviceId) "Görevli ($id)" else id
            }
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceElevated),
                border = BorderStroke(1.5.dp, AfetColors.WarningAmber),
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Default.Route,
                            contentDescription = null,
                            tint = AfetColors.WarningAmber,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            text = "Bağlantı Yolu: ${pathLabels.joinToString(" → ")}",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            color = AfetColors.WarningAmber,
                        )
                    }

                    Text(
                        text = "${CityCatalog.formatLabel(node.cityCode)}" +
                            (if (node.isGuestFor(operationCityCode)) " - Misafir" else "") +
                            " • ${node.hopLabel} • ${node.distanceLabel}",
                        style = MaterialTheme.typography.bodySmall,
                        color = AfetColors.TextSecondary,
                    )

                    if (node.medicalConditions.isNotEmpty()) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            node.medicalConditions.forEach { cond ->
                                Surface(
                                    color = AfetColors.WarningAmberContainer,
                                    shape = MaterialTheme.shapes.small,
                                    border = BorderStroke(1.dp, AfetColors.WarningAmber),
                                ) {
                                    Text(
                                        text = cond.label,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.Bold,
                                        color = Color(0xFFFDE68A),
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ClassicDistanceRadarCanvas(
    nodes: List<DiscoveredNode>,
    isRadarActive: Boolean,
    selectedNodeId: String?,
    beepingNodeIds: Set<String>,
    onSelectNode: (String) -> Unit,
) {
    val infiniteTransition = rememberInfiniteTransition(label = "radarSweep")
    val sweepAngle by infiniteTransition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 3_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "radarSweepAngle",
    )
    val pulseRadiusFactor by infiniteTransition.animateFloat(
        initialValue = 1.1f,
        targetValue = 1.9f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 900),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "blipPulse",
    )

    val textMeasurer = rememberTextMeasurer()
    val density = LocalDensity.current

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .height(230.dp),
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            modifier = Modifier
                .size(220.dp)
                .pointerInput(nodes) {
                    val hitRadiusPx = with(density) { 24.dp.toPx() }
                    val paddingPx = with(density) { 8.dp.toPx() }
                    detectTapGestures { tap ->
                        val center = Offset(size.width / 2f, size.height / 2f)
                        val maxRadius = minOf(size.width, size.height) / 2f - paddingPx
                        val closest = nodes
                            .map { node ->
                                val pos = radarBlipPosition(node, center, maxRadius)
                                node to hypot(tap.x - pos.x, tap.y - pos.y)
                            }
                            .filter { it.second <= hitRadiusPx }
                            .minByOrNull { it.second }
                        closest?.let { onSelectNode(it.first.deviceId) }
                    }
                },
        ) {
            val center = Offset(size.width / 2f, size.height / 2f)
            val maxRadius = size.minDimension / 2f - 8.dp.toPx()

            val ringRadii = listOf(maxRadius * 0.34f, maxRadius * 0.67f, maxRadius)
            ringRadii.forEach { radius ->
                drawCircle(
                    color = AfetColors.RescuerCyan.copy(alpha = 0.22f),
                    radius = radius,
                    center = center,
                    style = Stroke(width = 1.2.dp.toPx()),
                )
            }

            drawLine(
                color = AfetColors.RescuerCyan.copy(alpha = 0.16f),
                start = Offset(center.x - maxRadius, center.y),
                end = Offset(center.x + maxRadius, center.y),
                strokeWidth = 1.dp.toPx(),
            )
            drawLine(
                color = AfetColors.RescuerCyan.copy(alpha = 0.16f),
                start = Offset(center.x, center.y - maxRadius),
                end = Offset(center.x, center.y + maxRadius),
                strokeWidth = 1.dp.toPx(),
            )

            if (isRadarActive) {
                val arcTopLeft = Offset(center.x - maxRadius, center.y - maxRadius)
                val arcSize = Size(maxRadius * 2f, maxRadius * 2f)
                drawArc(
                    brush = Brush.radialGradient(
                        colors = listOf(
                            AfetColors.RescuerCyan.copy(alpha = 0.28f),
                            AfetColors.RescuerCyan.copy(alpha = 0.03f),
                        ),
                        center = center,
                        radius = maxRadius,
                    ),
                    startAngle = sweepAngle - 42f,
                    sweepAngle = 42f,
                    useCenter = true,
                    topLeft = arcTopLeft,
                    size = arcSize,
                )
                val sweepRad = (sweepAngle * PI / 180.0)
                val lineEnd = Offset(
                    x = center.x + (maxRadius * cos(sweepRad)).toFloat(),
                    y = center.y + (maxRadius * sin(sweepRad)).toFloat(),
                )
                drawLine(
                    color = AfetColors.RescuerCyan.copy(alpha = 0.85f),
                    start = center,
                    end = lineEnd,
                    strokeWidth = 2.dp.toPx(),
                    cap = StrokeCap.Round,
                )
            }

            drawCircle(
                color = AfetColors.SafeEmerald,
                radius = 5.dp.toPx(),
                center = center,
            )

            nodes.forEach { node ->
                val blipPos = radarBlipPosition(node, center, maxRadius)
                val blipBaseRadius = if (node.isTrapped) 6.5.dp.toPx() else 5.dp.toPx()

                if (node.deviceId in beepingNodeIds) {
                    drawBeepWaves(center = blipPos, baseRadius = blipBaseRadius, pulseFactor = pulseRadiusFactor)
                }
                if (node.deviceId == selectedNodeId) {
                    drawCircle(
                        color = Color.White,
                        radius = blipBaseRadius + 4.dp.toPx(),
                        center = blipPos,
                        style = Stroke(width = 2.dp.toPx()),
                    )
                }

                val blipColor = when {
                    node.isStale -> Color(0xFF64748B)
                    node.isTrapped -> AfetColors.EmergencyRed
                    else -> AfetColors.RescuerCyan
                }

                if (!node.isStale && node.isTrapped && (node.isCriticalBattery || node.hasCriticalMedicalCondition)) {
                    drawCircle(
                        color = AfetColors.EmergencyRed.copy(alpha = 0.35f),
                        radius = 7.dp.toPx() * pulseRadiusFactor,
                        center = blipPos,
                    )
                }

                drawCircle(
                    color = blipColor,
                    radius = blipBaseRadius,
                    center = blipPos,
                )

                val labelResult = textMeasurer.measure(
                    text = node.deviceId,
                    style = TextStyle(
                        color = Color.White.copy(alpha = if (node.isStale) 0.5f else 0.95f),
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                    ),
                )
                drawText(
                    textLayoutResult = labelResult,
                    topLeft = Offset(
                        x = (blipPos.x + 8.dp.toPx()).coerceAtMost(size.width - labelResult.size.width),
                        y = (blipPos.y - labelResult.size.height / 2f).coerceIn(0f, size.height - labelResult.size.height),
                    ),
                )
            }
        }
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        RadarLegendDot(color = AfetColors.EmergencyRed, label = "Enkazda")
        RadarLegendDot(color = AfetColors.RescuerCyan, label = "Köprü")
        RadarLegendDot(color = Color(0xFF64748B), label = "Sinyal Kayıp")
        RadarLegendDot(color = AfetColors.WarningAmber, label = "Düdük Çalıyor")
    }
}

/** Klasik radarda bir düğümün ekran konumu (çizim ve dokunma tespiti aynı formülü kullanır). */
private fun radarBlipPosition(node: DiscoveredNode, center: Offset, maxRadius: Float): Offset {
    val normalizedDist = ((-node.rssi - 45).coerceIn(0, 55) / 55f)
    val radialDist = maxRadius * (0.18f + normalizedDist * 0.72f)
    val angleDeg = ((node.deviceId.hashCode() and 0x7FFFFFFF) % 360).toDouble()
    val angleRad = angleDeg * PI / 180.0
    return Offset(
        x = center.x + (radialDist * cos(angleRad)).toFloat(),
        y = center.y + (radialDist * sin(angleRad)).toFloat(),
    )
}

/** Uzaktan düdük çalan düğümün etrafına iç içe amber "ses dalgası" halkaları çizer. */
private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBeepWaves(
    center: Offset,
    baseRadius: Float,
    pulseFactor: Float,
) {
    listOf(1.6f, 2.3f).forEachIndexed { index, factor ->
        drawCircle(
            color = AfetColors.WarningAmber.copy(alpha = if (index == 0) 0.85f else 0.45f),
            radius = baseRadius * factor * (0.85f + (pulseFactor - 1f) * 0.35f),
            center = center,
            style = Stroke(width = 2.dp.toPx()),
        )
    }
}

@Composable
private fun RadarLegendDot(color: Color, label: String) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .background(color, shape = MaterialTheme.shapes.small),
        )
        Spacer(modifier = Modifier.width(6.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TriageNodeCard(
    node: DiscoveredNode,
    operationCityCode: Int,
    currentTimeMs: Long,
    isSelected: Boolean,
    isBeeping: Boolean,
    onSelect: () -> Unit,
    onToggleBeep: () -> Unit,
) {
    val isTopUrgency = !node.isStale &&
        node.isTrapped &&
        (node.isCriticalBattery || node.hasCriticalMedicalCondition)
    val borderColor = when {
        isSelected -> Color.White
        isBeeping -> AfetColors.WarningAmber
        node.isStale -> AfetColors.OutlineSubtle
        isTopUrgency -> AfetColors.EmergencyRed
        node.isTrapped -> AfetColors.EmergencyRed.copy(alpha = 0.65f)
        else -> AfetColors.SafeEmerald.copy(alpha = 0.55f)
    }
    val cardAlpha = if (node.isStale) 0.55f else 1f
    val secondsAgo = ((currentTimeMs - node.lastSeenTimestampMs).coerceAtLeast(0L) / 1000L)
    val isGuest = node.isGuestFor(operationCityCode)

    Card(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onSelect),
        colors = CardDefaults.cardColors(
            containerColor = if (isTopUrgency) Color(0xFF240D10) else AfetColors.SurfaceCard,
        ),
        border = BorderStroke(if (isTopUrgency || isSelected || isBeeping) 2.dp else 1.dp, borderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = node.deviceId,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Black,
                        color = Color.White.copy(alpha = cardAlpha),
                    )
                    Surface(
                        color = if (node.isTrapped) AfetColors.EmergencyRed else AfetColors.SafeEmeraldDark,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = if (node.isTrapped) "ENKAZDA" else "KÖPRÜ",
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = Color.White,
                        )
                    }
                    Surface(
                        color = AfetColors.SurfaceElevated,
                        shape = MaterialTheme.shapes.small,
                    ) {
                        Text(
                            text = node.bloodType.toDisplayLabel(),
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = AfetColors.TextPrimary,
                        )
                    }
                }

                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(
                        imageVector = if (node.isCriticalBattery) {
                            Icons.Default.BatteryAlert
                        } else {
                            Icons.Default.BatteryFull
                        },
                        contentDescription = null,
                        tint = if (node.isCriticalBattery) AfetColors.EmergencyRed else AfetColors.SafeEmerald,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = "%${node.batteryLevel}",
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Bold,
                        color = if (node.isCriticalBattery) AfetColors.EmergencyRed else AfetColors.TextPrimary,
                    )
                }
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    color = if (isGuest) AfetColors.WarningAmberContainer else AfetColors.SurfaceElevated,
                    shape = MaterialTheme.shapes.small,
                    border = if (isGuest) BorderStroke(1.dp, AfetColors.WarningAmber) else null,
                ) {
                    Text(
                        text = CityCatalog.formatLabel(node.cityCode) + if (isGuest) " - Misafir" else "",
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = if (isGuest) Color(0xFFFEF3C7) else AfetColors.RescuerCyan,
                    )
                }
            }

            if (node.medicalConditions.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    node.medicalConditions.forEach { condition ->
                        Surface(
                            color = Color(0xFF451A03),
                            shape = MaterialTheme.shapes.small,
                            border = BorderStroke(1.dp, AfetColors.WarningAmber),
                        ) {
                            Row(
                                modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Icon(
                                    imageVector = Icons.Default.MedicalServices,
                                    contentDescription = null,
                                    tint = AfetColors.WarningAmber,
                                    modifier = Modifier.size(12.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = condition.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFFFDE68A),
                                )
                            }
                        }
                    }
                }
            }

            if (isTopUrgency) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.Warning,
                        contentDescription = null,
                        tint = AfetColors.WarningAmber,
                        modifier = Modifier.size(16.dp),
                    )
                    Text(
                        text = buildString {
                            append("KRİTİK ÖNCELİK: ")
                            if (node.isCriticalBattery) append("Pil <%25")
                            if (node.isCriticalBattery && node.hasCriticalMedicalCondition) append(" + ")
                            if (node.hasCriticalMedicalCondition) append("Kritik Sağlık Durumu")
                        },
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = AfetColors.WarningAmber,
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "${node.rssi} dBm • ${node.distanceLabel}",
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.SemiBold,
                    color = AfetColors.RescuerCyan.copy(alpha = cardAlpha),
                )
                Text(
                    text = node.hopLabel,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (node.isStale) {
                        "Sinyal Zayıf/Kayıp ($secondsAgo sn önce)"
                    } else {
                        "Canlı • $secondsAgo sn önce"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (node.isStale) FontWeight.Normal else FontWeight.SemiBold,
                    color = if (node.isStale) AfetColors.TextSecondary else AfetColors.SafeEmerald,
                    modifier = Modifier.weight(1f),
                )
                OutlinedButton(
                    onClick = onToggleBeep,
                    contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    border = BorderStroke(1.dp, AfetColors.WarningAmber),
                    colors = ButtonDefaults.outlinedButtonColors(
                        containerColor = if (isBeeping) AfetColors.WarningAmber else Color.Transparent,
                        contentColor = if (isBeeping) AfetColors.OledBlack else AfetColors.WarningAmber,
                    ),
                ) {
                    Icon(
                        imageVector = Icons.Default.Campaign,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = if (isBeeping) "Durdur" else "Düdük",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                    )
                }
            }
        }
    }
}

/**
 * Görevlinin radarda seçtiği hedef cihaza yaklaşırken kullandığı "sıcak-soğuk" yön bulma paneli.
 * Sinyal gücü çubuğu, eğilim (yaklaşıyor/uzaklaşıyor) ve uzaktan düdük butonu içerir.
 */
@Composable
private fun TargetHomingPanel(
    node: DiscoveredNode,
    isBeeping: Boolean,
    onToggleBeep: () -> Unit,
    onClose: () -> Unit,
) {
    // Hedef değişince geçmişi sıfırla; her yeni ölçümde son 8 RSSI değerini tut
    val rssiHistory = remember(node.deviceId) { mutableStateListOf<Int>() }
    LaunchedEffect(node.deviceId, node.lastSeenTimestampMs) {
        rssiHistory.add(node.rssi)
        while (rssiHistory.size > 8) rssiHistory.removeAt(0)
    }
    val trend = rssiTrend(rssiHistory)
    val strength = ((node.rssi + 100).coerceIn(0, 60) / 60f)
    val isRelayed = node.hopCount > 0

    val transition = rememberInfiniteTransition(label = "homingPulse")
    val beepAlpha by transition.animateFloat(
        initialValue = 0.55f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 450),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "homingBeepAlpha",
    )

    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = AfetColors.SurfaceElevated),
        border = BorderStroke(1.5.dp, if (isBeeping) AfetColors.WarningAmber else AfetColors.RescuerCyan),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    imageVector = Icons.Default.MyLocation,
                    contentDescription = null,
                    tint = AfetColors.RescuerCyan,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "HEDEF: ${node.deviceId}",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Black,
                        color = Color.White,
                    )
                    Text(
                        text = (if (node.isTrapped) "Enkazda" else "Köprü") +
                            " • ${node.bloodType.toDisplayLabel()} • Pil %${node.batteryLevel} • ${node.hopLabel}",
                        style = MaterialTheme.typography.labelMedium,
                        color = AfetColors.TextSecondary,
                    )
                }
                IconButton(onClick = onClose, modifier = Modifier.size(28.dp)) {
                    Icon(
                        imageVector = Icons.Default.Close,
                        contentDescription = "Hedefi Kapat",
                        tint = AfetColors.TextSecondary,
                        modifier = Modifier.size(18.dp),
                    )
                }
            }

            // Sinyal gücü çubuğu (10 segment, kırmızı → yeşil)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                val filled = (strength * 10).toInt().coerceIn(if (node.isStale) 0 else 1, 10)
                repeat(10) { index ->
                    val segmentColor = when {
                        index >= filled -> AfetColors.OutlineSubtle
                        index < 3 -> AfetColors.EmergencyRed
                        index < 6 -> AfetColors.WarningAmber
                        else -> AfetColors.SafeEmerald
                    }
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(14.dp + (index * 1.5).dp)
                            .background(segmentColor, MaterialTheme.shapes.extraSmall),
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column {
                    Text(
                        text = node.distanceLabel,
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Black,
                        color = AfetColors.RescuerCyan,
                    )
                    Text(
                        text = "${node.rssi} dBm",
                        style = MaterialTheme.typography.labelSmall,
                        color = AfetColors.TextSecondary,
                    )
                }
                val (trendIcon, trendText, trendColor) = when (trend) {
                    RssiTrend.APPROACHING -> Triple(Icons.AutoMirrored.Filled.TrendingUp, "YAKLAŞIYORSUNUZ", AfetColors.SafeEmerald)
                    RssiTrend.MOVING_AWAY -> Triple(Icons.AutoMirrored.Filled.TrendingDown, "UZAKLAŞIYORSUNUZ", AfetColors.EmergencyRed)
                    RssiTrend.STEADY -> Triple(Icons.AutoMirrored.Filled.TrendingFlat, "SABİT", AfetColors.TextSecondary)
                    RssiTrend.UNKNOWN -> Triple(Icons.AutoMirrored.Filled.TrendingFlat, "ÖLÇÜLÜYOR…", AfetColors.TextSecondary)
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(trendIcon, contentDescription = null, tint = trendColor, modifier = Modifier.size(22.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(
                        text = trendText,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.Black,
                        color = trendColor,
                    )
                }
            }

            if (node.isCriticalBattery) {
                Text(
                    text = "Uyarı: Bu cihazın pili %${node.batteryLevel} (Bencil Mod). Pil tasarrufu için Bluetooth taraması " +
                        "kapalı olduğundan uzaktan düdük isteğini duyamayabilir. Kazazedenin kendi düdük butonuna güvenin.",
                    style = MaterialTheme.typography.labelSmall,
                    color = AfetColors.EmergencyOrange,
                )
            }

            if (isRelayed) {
                Text(
                    text = "Not: Bu sinyal ${node.hopCount} köprü üzerinden geliyor; mesafe köprü cihaza göredir. " +
                        "Yaklaştıkça doğrudan sinyal alındığında ölçüm hedefin kendisini gösterir.",
                    style = MaterialTheme.typography.labelSmall,
                    color = AfetColors.WarningAmber,
                )
            }

            Button(
                onClick = onToggleBeep,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(56.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (isBeeping) AfetColors.WarningAmber else AfetColors.RescuerCyan,
                    contentColor = AfetColors.OledBlack,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.Campaign,
                    contentDescription = null,
                    modifier = if (isBeeping) Modifier.alpha(beepAlpha) else Modifier,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isBeeping) "DÜDÜĞÜ DURDUR" else "HEDEFTE DÜDÜK ÇALDIR",
                    fontWeight = FontWeight.ExtraBold,
                )
            }
            Text(
                text = if (isBeeping) {
                    "İstek yayınlanıyor: ${node.deviceId} yüksek sesle ötüyor. Sesi dinleyerek yaklaşın (en fazla 2 dk)."
                } else {
                    "Hedef cihaz BLE ile uyarılır ve ~20 sn yüksek sesle öter; durdurana kadar istek yenilenir."
                },
                style = MaterialTheme.typography.labelSmall,
                color = if (isBeeping) AfetColors.WarningAmber else AfetColors.TextSecondary,
            )
        }
    }
}

private enum class RssiTrend { APPROACHING, MOVING_AWAY, STEADY, UNKNOWN }

/** Son ölçümlerin ilk yarısı ile ikinci yarısının ortalamasını karşılaştırarak eğilim çıkarır. */
private fun rssiTrend(history: List<Int>): RssiTrend {
    if (history.size < 4) return RssiTrend.UNKNOWN
    val half = history.size / 2
    val older = history.subList(0, half).average()
    val newer = history.subList(half, history.size).average()
    val delta = newer - older
    return when {
        delta >= 3.0 -> RssiTrend.APPROACHING
        delta <= -3.0 -> RssiTrend.MOVING_AWAY
        else -> RssiTrend.STEADY
    }
}

private fun rescuerBleStateText(state: BleEngineState): String = when (state) {
    is BleEngineState.Active -> when {
        state.isScanning && state.isAdvertising -> "WAKE_UP Yayını + Canlı Tarama"
        state.isScanning -> "Canlı Tarama"
        state.isAdvertising -> "WAKE_UP Yayını"
        else -> "Aktif"
    }
    BleEngineState.BluetoothDisabled -> "Bluetooth Kapalı"
    is BleEngineState.PermissionMissing -> "İzin Bekleniyor"
    is BleEngineState.HardwareUnsupported -> "BLE Donanımı Yok"
    is BleEngineState.Error -> state.message
    BleEngineState.Idle -> "Hazır"
}
