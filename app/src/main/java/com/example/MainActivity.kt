package com.example

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.HealthAndSafety
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.rounded.BatteryChargingFull
import androidx.compose.material.icons.rounded.BluetoothConnected
import androidx.compose.material.icons.rounded.BluetoothDisabled
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.HealthAndSafety
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material.icons.rounded.Watch
import androidx.compose.material3.AssistChip
import androidx.compose.material3.AssistChipDefaults
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CenterAlignedTopAppBar
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBarDefaults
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.PermissionController
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.data.HealthConnectSyncStatus
import com.example.data.SyncedBatchEntity
import com.example.data.SyncedVitalEntity
import com.example.health.HealthConnectRecordItem
import com.example.ui.ExtendedVitalsOverviewCard
import com.example.ui.HealthConnectVitalRecordCard
import com.example.ui.LogVitalDialog
import com.example.ui.PulseBridgeUiState
import com.example.ui.PulseBridgeViewModel
import com.example.ui.PulseWaveformChart
import com.example.ui.SyncedVitalQueueCard
import com.example.ui.theme.PulseBridgeTheme
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private enum class BridgeDestination(
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val tag: String
) {
    BRIDGE("Bridge", Icons.Rounded.Favorite, Icons.Outlined.FavoriteBorder, "nav_bridge"),
    BATCHES("Batches", Icons.Rounded.History, Icons.Outlined.History, "nav_batches"),
    HEALTH_CONNECT(
        "Health Connect",
        Icons.Rounded.HealthAndSafety,
        Icons.Outlined.HealthAndSafety,
        "nav_health_connect"
    )
}

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            PulseBridgeTheme {
                PulseBridgePhoneApp()
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PulseBridgePhoneApp(viewModel: PulseBridgeViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var showLogVitalDialog by rememberSaveable { mutableStateOf(false) }

    val permissionLauncher = rememberLauncherForActivityResult(
        contract = PermissionController.createRequestPermissionResultContract()
    ) { granted ->
        viewModel.onHealthConnectPermissionsResult(granted)
    }

    LaunchedEffect(uiState.bannerMessage) {
        uiState.bannerMessage?.let { msg ->
            snackbarHostState.showSnackbar(msg)
            viewModel.dismissBanner()
        }
    }

    val openHealthConnectSettings: () -> Unit = {
        val intent = Intent(HealthConnectClient.ACTION_HEALTH_CONNECT_SETTINGS)
        runCatching { context.startActivity(intent) }
    }

    val requestPermissions: () -> Unit = {
        permissionLauncher.launch(viewModel.healthConnectRepo.requiredPermissions)
    }

    if (showLogVitalDialog) {
        LogVitalDialog(
            onDismiss = { showLogVitalDialog = false },
            onSubmit = { metricType, primary, secondary ->
                showLogVitalDialog = false
                viewModel.logAndSyncVital(metricType, primary, secondary)
            }
        )
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 700.dp

        Scaffold(
            modifier = Modifier.fillMaxSize(),
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            contentWindowInsets = WindowInsets.navigationBars,
            topBar = {
                CenterAlignedTopAppBar(
                    title = {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Favorite,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "PulseBridge",
                                style = MaterialTheme.typography.titleLarge,
                                fontWeight = FontWeight.Bold
                            )
                        }
                    },
                    actions = {
                        IconButton(
                            onClick = viewModel::refreshAll,
                            modifier = Modifier.testTag("refresh_button")
                        ) {
                            Icon(
                                imageVector = Icons.Rounded.Refresh,
                                contentDescription = "Refresh status"
                            )
                        }
                    },
                    colors = TopAppBarDefaults.centerAlignedTopAppBarColors(
                        containerColor = MaterialTheme.colorScheme.background
                    )
                )
            },
            bottomBar = {
                if (!useRail) {
                    NavigationBar {
                        BridgeDestination.entries.forEachIndexed { index, dest ->
                            NavigationBarItem(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == index) {
                                            dest.selectedIcon
                                        } else {
                                            dest.unselectedIcon
                                        },
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail) {
                    NavigationRail(
                        modifier = Modifier.fillMaxHeight(),
                        containerColor = MaterialTheme.colorScheme.surface
                    ) {
                        Spacer(modifier = Modifier.height(12.dp))
                        BridgeDestination.entries.forEachIndexed { index, dest ->
                            NavigationRailItem(
                                selected = selectedTab == index,
                                onClick = { selectedTab = index },
                                icon = {
                                    Icon(
                                        imageVector = if (selectedTab == index) {
                                            dest.selectedIcon
                                        } else {
                                            dest.unselectedIcon
                                        },
                                        contentDescription = dest.label
                                    )
                                },
                                label = { Text(dest.label) },
                                modifier = Modifier.testTag(dest.tag)
                            )
                        }
                    }
                }

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxSize(),
                    contentAlignment = Alignment.TopCenter
                ) {
                    val contentModifier = Modifier
                        .widthIn(max = 820.dp)
                        .fillMaxSize()

                    when (BridgeDestination.entries[selectedTab]) {
                        BridgeDestination.BRIDGE -> BridgeDashboardScreen(
                            uiState = uiState,
                            onRequestPermissions = requestPermissions,
                            onOpenHealthConnect = openHealthConnectSettings,
                            onRequestWatchFlush = viewModel::requestWatchFlush,
                            onRetryPendingWrites = viewModel::retryPendingWrites,
                            onOpenLogVitalDialog = { showLogVitalDialog = true },
                            modifier = contentModifier
                        )

                        BridgeDestination.BATCHES -> BatchesScreen(
                            batches = uiState.recentBatches,
                            vitals = uiState.recentVitals,
                            onRetryPending = viewModel::retryPendingWrites,
                            modifier = contentModifier
                        )

                        BridgeDestination.HEALTH_CONNECT -> HealthConnectInspectorScreen(
                            uiState = uiState,
                            onRequestPermissions = requestPermissions,
                            onOpenHealthConnect = openHealthConnectSettings,
                            onRefresh = viewModel::refreshAll,
                            modifier = contentModifier
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BridgeDashboardScreen(
    uiState: PulseBridgeUiState,
    onRequestPermissions: () -> Unit,
    onOpenHealthConnect: () -> Unit,
    onRequestWatchFlush: () -> Unit,
    onRetryPendingWrites: () -> Unit,
    onOpenLogVitalDialog: () -> Unit,
    modifier: Modifier = Modifier
) {
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(16.dp)
    ) {
        item {
            HeroBridgeBanner(uiState = uiState)
        }

        item {
            HealthConnectStatusCard(
                uiState = uiState,
                onRequestPermissions = onRequestPermissions,
                onOpenHealthConnect = onOpenHealthConnect
            )
        }

        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                shape = RoundedCornerShape(24.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(20.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column {
                            Text(
                                text = "LATEST PIXEL WATCH 2 PULSE",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Row(verticalAlignment = Alignment.Bottom) {
                                Text(
                                    text = uiState.latestSample?.let {
                                        "${it.bpm.roundToInt()}"
                                    } ?: "--",
                                    style = MaterialTheme.typography.displayLarge,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = "BPM",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(bottom = 8.dp)
                                )
                            }
                        }

                        AssistChip(
                            onClick = {},
                            label = {
                                Text(
                                    text = "${uiState.totalWrittenSamples} synced",
                                    style = MaterialTheme.typography.labelMedium
                                )
                            },
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Rounded.BatteryChargingFull,
                                    contentDescription = "Power Optimized",
                                    modifier = Modifier.size(18.dp),
                                    tint = MaterialTheme.colorScheme.tertiary
                                )
                            },
                            colors = AssistChipDefaults.assistChipColors(
                                containerColor = MaterialTheme.colorScheme.surface
                            )
                        )
                    }

                    Spacer(modifier = Modifier.height(8.dp))
                    PulseWaveformChart(samples = uiState.latestSamples)
                }
            }
        }

        item {
            ExtendedVitalsOverviewCard(
                recentVitals = uiState.recentVitals,
                healthConnectVitals = uiState.healthConnectSnapshot.vitalRecords,
                onOpenLogDialog = onOpenLogVitalDialog
            )
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                FilledTonalButton(
                    onClick = onRequestWatchFlush,
                    enabled = !uiState.isRefreshing,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .testTag("request_watch_flush_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Watch,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Flush Watch")
                }

                val pendingTotal = uiState.pendingBatchCount + uiState.pendingVitalsCount
                OutlinedButton(
                    onClick = onRetryPendingWrites,
                    modifier = Modifier
                        .weight(1f)
                        .height(52.dp)
                        .testTag("retry_hc_write_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Sync,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text("Retry Queue ($pendingTotal)")
                }
            }
        }

        item {
            PowerEfficiencyExplainerCard()
        }
    }
}

@Composable
private fun HeroBridgeBanner(uiState: PulseBridgeUiState) {
    Card(
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(176.dp)
        ) {
            Image(
                painter = painterResource(id = R.drawable.img_pulse_hero_1797076058365),
                contentDescription = "Pixel Watch 2 to Health Connect Telemetry Bridge",
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(
                                Color.Black.copy(alpha = 0.25f),
                                Color.Black.copy(alpha = 0.80f)
                            )
                        )
                    )
            )
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(18.dp),
                verticalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = Color.Black.copy(alpha = 0.55f),
                        shape = CircleShape
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val connected = uiState.watchStatus.connectedNodeId != null
                            Icon(
                                imageVector = if (connected) {
                                    Icons.Rounded.BluetoothConnected
                                } else {
                                    Icons.Rounded.BluetoothDisabled
                                },
                                contentDescription = "Watch Connection",
                                tint = if (connected) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.tertiary
                                },
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = uiState.watchStatus.connectedNodeName
                                    ?: "No Watch Paired",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }

                    Surface(
                        color = if (uiState.watchStatus.watchAppInstalled) {
                            MaterialTheme.colorScheme.secondary.copy(alpha = 0.22f)
                        } else {
                            MaterialTheme.colorScheme.surface.copy(alpha = 0.6f)
                        },
                        shape = CircleShape
                    ) {
                        Text(
                            text = if (uiState.watchStatus.watchAppInstalled) {
                                "WATCH READY"
                            } else {
                                "PAIR WEAR APP"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }

                Column {
                    Text(
                        text = "Secondary Heart Rate Bridge",
                        style = MaterialTheme.typography.titleLarge,
                        color = Color.White
                    )
                    Text(
                        text = "MCU Passive Monitoring -> Wearable Data Layer -> Health Connect",
                        style = MaterialTheme.typography.bodyMedium,
                        color = Color.White.copy(alpha = 0.82f)
                    )
                }
            }
        }
    }
}

@Composable
private fun HealthConnectStatusCard(
    uiState: PulseBridgeUiState,
    onRequestPermissions: () -> Unit,
    onOpenHealthConnect: () -> Unit
) {
    val sdkAvailable = uiState.healthConnectSnapshot.sdkStatus == HealthConnectClient.SDK_AVAILABLE
    val hrGranted = uiState.healthConnectSnapshot.permissionsGranted
    val allVitalsGranted = uiState.healthConnectSnapshot.allVitalsPermissionsGranted

    Card(
        colors = CardDefaults.cardColors(
            containerColor = if (sdkAvailable && allVitalsGranted) {
                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.45f)
            } else {
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.55f)
            }
        ),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Icon(
                    imageVector = if (sdkAvailable && allVitalsGranted) {
                        Icons.Rounded.CheckCircle
                    } else {
                        Icons.Rounded.Warning
                    },
                    contentDescription = "Health Connect Status",
                    tint = if (sdkAvailable && allVitalsGranted) {
                        MaterialTheme.colorScheme.secondary
                    } else {
                        MaterialTheme.colorScheme.tertiary
                    }
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = when {
                            !sdkAvailable -> "Health Connect Unavailable"
                            allVitalsGranted -> "Health Connect Full Vitals Active"
                            hrGranted -> "Extended Vitals Permission Needed"
                            else -> "Health Connect Permission Needed"
                        },
                        style = MaterialTheme.typography.titleMedium
                    )
                    Text(
                        text = when {
                            !sdkAvailable -> "Install or update Health Connect from Google Play / System Settings."
                            allVitalsGranted -> "Authorized for Heart Rate, VO2 Max, Resp Rate, BP, SpO2, Skin Temp & HRV."
                            hrGranted -> "Heart Rate active. Grant VO2 Max, Resp Rate, BP, SpO2, Skin Temp & HRV permissions."
                            else -> "Allow PulseBridge to write & verify Watch heart rate and extended vitals."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            AnimatedVisibility(visible = sdkAvailable) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 14.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    if (!allVitalsGranted) {
                        Button(
                            onClick = onRequestPermissions,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("grant_hc_permissions_button")
                        ) {
                            Text(if (hrGranted) "Grant Vitals" else "Grant Access")
                        }
                    }
                    OutlinedButton(
                        onClick = onOpenHealthConnect,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("open_hc_settings_button")
                    ) {
                        Text("Health Connect")
                    }
                }
            }
        }
    }
}

@Composable
private fun PowerEfficiencyExplainerCard() {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Text(
                text = "PIXEL WATCH 2 POWER ARCHITECTURE",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.tertiary
            )
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "1. Watch delegates continuous PPG sensing to Health Services PassiveMonitoringClient (MCU batching, 15s Eco buckets).\n" +
                    "2. GZIP-compressed Wearable Assets carry up to 5,000 samples per batch plus Watch R-R HRV & Skin Temp readings in one drain loop.\n" +
                    "3. Phone writes idempotent HeartRate, VO2 Max, Resp Rate, BP, SpO2, Skin Temp & HRV records to Health Connect.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun BatchesScreen(
    batches: List<SyncedBatchEntity>,
    vitals: List<SyncedVitalEntity>,
    onRetryPending: () -> Unit,
    modifier: Modifier = Modifier
) {
    if (batches.isEmpty() && vitals.isEmpty()) {
        Box(
            modifier = modifier.padding(24.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(
                    imageVector = Icons.Rounded.Watch,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(48.dp)
                )
                Spacer(modifier = Modifier.height(12.dp))
                Text(
                    text = "No Watch Batches Received Yet",
                    style = MaterialTheme.typography.titleMedium
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "Enable Passive Bridge on your Pixel Watch 2 or log a vital to begin syncing with Health Connect.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "HR Batches (${batches.size}) • Vitals (${vitals.size})",
                    style = MaterialTheme.typography.titleLarge
                )
                FilledTonalButton(onClick = onRetryPending) {
                    Text("Sync Queue")
                }
            }
        }

        if (vitals.isNotEmpty()) {
            item {
                Text(
                    text = "EXTENDED VITALS QUEUE",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            items(vitals, key = { "vital_${it.readingId}" }) { vital ->
                SyncedVitalQueueCard(vital = vital)
            }
        }

        if (batches.isNotEmpty()) {
            item {
                Text(
                    text = "HEART RATE BATCHES",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(batches, key = { "hr_${it.batchId}" }) { batch ->
                BatchCard(batch = batch)
            }
        }
    }
}

@Composable
private fun BatchCard(batch: SyncedBatchEntity) {
    val formatter = remember { SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()) }
    val statusColor = when (batch.healthConnectStatus) {
        HealthConnectSyncStatus.WRITTEN -> MaterialTheme.colorScheme.secondary
        HealthConnectSyncStatus.PERMISSION_REQUIRED -> MaterialTheme.colorScheme.tertiary
        else -> MaterialTheme.colorScheme.primary
    }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(18.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${batch.avgBpm} BPM avg • ${batch.sampleCount} pts",
                    style = MaterialTheme.typography.titleMedium
                )
                Surface(
                    color = statusColor.copy(alpha = 0.16f),
                    shape = CircleShape
                ) {
                    Text(
                        text = batch.healthConnectStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(6.dp))
            Text(
                text = "Range ${batch.minBpm}-${batch.maxBpm} BPM • ${batch.powerMode}",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "${batch.deviceModel} • ${formatter.format(Date(batch.receivedEpochMs))}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            batch.errorMessage?.let { err ->
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun HealthConnectInspectorScreen(
    uiState: PulseBridgeUiState,
    onRequestPermissions: () -> Unit,
    onOpenHealthConnect: () -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier
) {
    val snapshot = uiState.healthConnectSnapshot
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        item {
            Card(
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainer
                ),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(18.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "Health Connect 24h Aggregate",
                            style = MaterialTheme.typography.titleMedium
                        )
                        IconButton(onClick = onRefresh) {
                            Icon(Icons.Rounded.Refresh, contentDescription = "Reload Health Connect")
                        }
                    }

                    if (!snapshot.permissionsGranted && !snapshot.allVitalsPermissionsGranted) {
                        Text(
                            text = "Grant Health Connect permissions to inspect heart rate and extended vital records exposed to third-party apps.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(modifier = Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Button(onClick = onRequestPermissions) {
                                Text("Grant Access")
                            }
                            OutlinedButton(onClick = onOpenHealthConnect) {
                                Text("Open Settings")
                            }
                        }
                    } else {
                        Spacer(modifier = Modifier.height(8.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            MetricColumn("AVG", snapshot.aggregateAvgBpm?.let { "$it bpm" } ?: "--")
                            MetricColumn("MIN", snapshot.aggregateMinBpm?.let { "$it bpm" } ?: "--")
                            MetricColumn("MAX", snapshot.aggregateMaxBpm?.let { "$it bpm" } ?: "--")
                            MetricColumn("SAMPLES", "${snapshot.totalMeasurements}")
                        }
                        if (!snapshot.allVitalsPermissionsGranted) {
                            Spacer(modifier = Modifier.height(12.dp))
                            OutlinedButton(onClick = onRequestPermissions) {
                                Text("Grant Remaining Vitals Permissions")
                            }
                        }
                    }
                }
            }
        }

        if (snapshot.vitalRecords.isNotEmpty()) {
            item {
                Text(
                    text = "EXTENDED VITALS IN HEALTH CONNECT (24H)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            items(snapshot.vitalRecords, key = { "hc_vital_${it.metricType}_${it.id}" }) { vital ->
                HealthConnectVitalRecordCard(item = vital)
            }
        }

        if (snapshot.permissionsGranted && snapshot.records.isEmpty() && snapshot.vitalRecords.isEmpty()) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    shape = RoundedCornerShape(18.dp),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "No HeartRateRecord or extended vital entries in Health Connect over the last 24 hours.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(18.dp)
                    )
                }
            }
        }

        if (snapshot.records.isNotEmpty()) {
            item {
                Text(
                    text = "HEART RATE RECORDS (24H)",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            items(snapshot.records, key = { "hc_hr_${it.id}" }) { item ->
                HealthConnectRecordCard(item = item)
            }
        }
    }
}

@Composable
private fun MetricColumn(label: String, value: String) {
    Column {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            style = MaterialTheme.typography.titleMedium,
            color = MaterialTheme.colorScheme.onSurface
        )
    }
}

@Composable
private fun HealthConnectRecordCard(item: HealthConnectRecordItem) {
    val formatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(16.dp))
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${item.avgBpm} BPM avg (${item.minBpm}-${item.maxBpm})",
                    style = MaterialTheme.typography.titleMedium
                )
                Text(
                    text = "${item.sampleCount} samples",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${formatter.format(Date(item.startTimeEpochMs))} - ${formatter.format(Date(item.endTimeEpochMs))}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = "Origin: ${item.originPackage} • Device: ${item.deviceModel ?: "Watch"}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}
