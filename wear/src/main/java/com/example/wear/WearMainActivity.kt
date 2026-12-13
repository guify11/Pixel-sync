package com.example.wear

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberOverscrollEffect
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.BatterySaver
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Security
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ButtonDefaults
import androidx.wear.compose.material3.Card
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.example.wear.health.WatchPermissions
import com.example.wear.ui.WearUiState
import com.example.wear.ui.WearViewModel
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private val WearColorScheme = ColorScheme(
    primary = Color(0xFFFF3B5C),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFF4A1220),
    onPrimaryContainer = Color(0xFFFFD9DF),
    secondary = Color(0xFF10B981),
    onSecondary = Color(0xFF002116),
    secondaryContainer = Color(0xFF0B3B2B),
    onSecondaryContainer = Color(0xFFA7F3D0),
    tertiary = Color(0xFFF59E0B),
    background = Color(0xFF090D12),
    surfaceContainer = Color(0xFF151C26),
    onSurface = Color(0xFFF3F6FA),
    onSurfaceVariant = Color(0xFF94A3B8)
)

class WearMainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(colorScheme = WearColorScheme) {
                WearAppScreen()
            }
        }
    }
}

@Composable
fun WearAppScreen(viewModel: WearViewModel = viewModel()) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()

    val backgroundPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) {
        viewModel.refreshEnvironment()
        if (WatchPermissions.hasAllRequiredPermissions(viewModel.getApplication())) {
            viewModel.setMonitoringEnabled(true)
        }
    }

    val foregroundPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshEnvironment()
        if (granted && !WatchPermissions.hasBackgroundPermission(viewModel.getApplication())) {
            backgroundPermissionLauncher.launch(WatchPermissions.backgroundHeartRatePermission())
        }
    }

    WearMonitorContent(
        state = state,
        onToggleMonitoring = { enable ->
            if (enable && !state.hasForegroundPermission) {
                foregroundPermissionLauncher.launch(WatchPermissions.foregroundHeartRatePermission())
            } else if (enable && !state.hasBackgroundPermission) {
                backgroundPermissionLauncher.launch(WatchPermissions.backgroundHeartRatePermission())
            } else {
                viewModel.setMonitoringEnabled(enable)
            }
        },
        onRequestPermissions = {
            if (!state.hasForegroundPermission) {
                foregroundPermissionLauncher.launch(WatchPermissions.foregroundHeartRatePermission())
            } else if (!state.hasBackgroundPermission) {
                backgroundPermissionLauncher.launch(WatchPermissions.backgroundHeartRatePermission())
            }
        },
        onToggleBatterySaver = viewModel::setBatterySaverBatching,
        onMeasureSpotHrv = {
            if (!state.hasForegroundPermission) {
                foregroundPermissionLauncher.launch(WatchPermissions.foregroundHeartRatePermission())
            } else {
                viewModel.measureSpotHrv()
            }
        },
        onMeasureSpotSkinTemp = viewModel::measureSpotSkinTemp,
        onSyncNow = viewModel::syncNow
    )
}

@Composable
private fun WearMonitorContent(
    state: WearUiState,
    onToggleMonitoring: (Boolean) -> Unit,
    onRequestPermissions: () -> Unit,
    onToggleBatterySaver: (Boolean) -> Unit,
    onMeasureSpotHrv: () -> Unit,
    onMeasureSpotSkinTemp: () -> Unit,
    onSyncNow: () -> Unit
) {
    AppScaffold(modifier = Modifier.background(MaterialTheme.colorScheme.background)) {
        val listState = rememberTransformingLazyColumnState()
        val transformationSpec = rememberTransformationSpec()

        ScreenScaffold(
            scrollState = listState,
            edgeButtonSpacing = 12.dp,
            edgeButton = {
                EdgeButton(
                    onClick = onSyncNow,
                    enabled = !state.isSyncing,
                    modifier = Modifier
                        .testTag("wear_sync_now_button")
                        .scrollable(
                            listState,
                            orientation = Orientation.Vertical,
                            reverseDirection = true,
                            overscrollEffect = rememberOverscrollEffect()
                        )
                ) {
                    Text(if (state.isSyncing) "Syncing..." else "Sync Now")
                }
            }
        ) { contentPadding ->
            TransformingLazyColumn(
                state = listState,
                contentPadding = contentPadding,
                modifier = Modifier.fillMaxSize()
            ) {
                item {
                    ListHeader(
                        transformation = SurfaceTransformation(transformationSpec),
                        modifier = Modifier.transformedHeight(this, transformationSpec)
                    ) {
                        Text("PulseBridge")
                    }
                }

                item {
                    Card(
                        onClick = {},
                        transformation = SurfaceTransformation(transformationSpec),
                        modifier = Modifier
                            .transformedHeight(this, transformationSpec)
                            .fillMaxWidth()
                            .testTag("wear_bpm_card")
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = Icons.Rounded.Favorite,
                                    contentDescription = "Heart Rate",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = state.latestSample?.let { "${it.bpm.roundToInt()} BPM" } ?: "-- BPM",
                                    style = MaterialTheme.typography.titleLarge,
                                    fontWeight = FontWeight.Bold
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = "HR: ${state.pendingSampleCount} • Vitals: ${state.pendingVitalsCount}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = state.statusMessage,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.secondary,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                if (!state.hasForegroundPermission || !state.hasBackgroundPermission) {
                    item {
                        Button(
                            onClick = onRequestPermissions,
                            label = {
                                Text(
                                    text = if (!state.hasForegroundPermission) {
                                        "Grant HR Sensor"
                                    } else {
                                        "Allow Background HR"
                                    },
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                            },
                            icon = {
                                Icon(
                                    imageVector = Icons.Rounded.Security,
                                    contentDescription = "Sensor Permission"
                                )
                            },
                            transformation = SurfaceTransformation(transformationSpec),
                            modifier = Modifier
                                .transformedHeight(this, transformationSpec)
                                .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                                .fillMaxWidth()
                                .testTag("wear_permission_button")
                        )
                    }
                }

                item {
                    SwitchButton(
                        checked = state.monitoringEnabled,
                        onCheckedChange = onToggleMonitoring,
                        label = { Text("Passive Bridge", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = {
                            Text(
                                text = if (state.monitoringEnabled) "MCU Batching Active" else "Paused",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.Sync,
                                contentDescription = "Passive Monitoring"
                            )
                        },
                        transformation = SurfaceTransformation(transformationSpec),
                        modifier = Modifier
                            .transformedHeight(this, transformationSpec)
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                            .fillMaxWidth()
                            .testTag("wear_passive_switch")
                    )
                }

                item {
                    SwitchButton(
                        checked = state.batterySaverBatching,
                        onCheckedChange = onToggleBatterySaver,
                        label = { Text("Eco Radio Batch", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = {
                            Text(
                                text = if (state.batterySaverBatching) "15s bucket • BLE defer" else "5s bucket • fast sync",
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.BatterySaver,
                                contentDescription = "Eco Battery Saver"
                            )
                        },
                        transformation = SurfaceTransformation(transformationSpec),
                        modifier = Modifier
                            .transformedHeight(this, transformationSpec)
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                            .fillMaxWidth()
                            .testTag("wear_eco_switch")
                    )
                }

                item {
                    Button(
                        onClick = onMeasureSpotHrv,
                        enabled = !state.isMeasuringSpotVital &&
                            (state.vitalSensorCapabilities.hasHeartBeatRriSensor || !state.hasForegroundPermission),
                        label = { Text("Spot HRV (22s)", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = {
                            Text(
                                text = when {
                                    state.isMeasuringSpotVital -> "Sampling beats..."
                                    !state.hasForegroundPermission -> "Needs HR permission"
                                    state.vitalSensorCapabilities.hasHeartBeatRriSensor -> "R-R RMSSD sensor"
                                    else -> "Sensor unavailable"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.MonitorHeart,
                                contentDescription = "Measure Spot HRV"
                            )
                        },
                        transformation = SurfaceTransformation(transformationSpec),
                        modifier = Modifier
                            .transformedHeight(this, transformationSpec)
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                            .fillMaxWidth()
                            .testTag("wear_spot_hrv_button")
                    )
                }

                item {
                    Button(
                        onClick = onMeasureSpotSkinTemp,
                        enabled = !state.isMeasuringSpotVital && state.vitalSensorCapabilities.hasSkinTemperatureSensor,
                        label = { Text("Spot Skin Temp", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        secondaryLabel = {
                            Text(
                                text = when {
                                    state.isMeasuringSpotVital -> "Reading temp..."
                                    state.vitalSensorCapabilities.hasSkinTemperatureSensor -> "Wrist temp sensor"
                                    else -> "Vendor restricted"
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        icon = {
                            Icon(
                                imageVector = Icons.Rounded.Thermostat,
                                contentDescription = "Measure Skin Temperature"
                            )
                        },
                        transformation = SurfaceTransformation(transformationSpec),
                        modifier = Modifier
                            .transformedHeight(this, transformationSpec)
                            .minimumVerticalContentPadding(ButtonDefaults.minimumVerticalListContentPadding)
                            .fillMaxWidth()
                            .testTag("wear_spot_skin_temp_button")
                    )
                }

                item {
                    Card(
                        onClick = {},
                        transformation = SurfaceTransformation(transformationSpec),
                        modifier = Modifier
                            .transformedHeight(this, transformationSpec)
                            .fillMaxWidth()
                            .padding(bottom = 8.dp)
                    ) {
                        val lastSyncLabel = if (state.lastSyncEpochMs > 0L) {
                            SimpleDateFormat("HH:mm:ss", Locale.getDefault())
                                .format(Date(state.lastSyncEpochMs))
                        } else {
                            "Never"
                        }
                        val hwSupport = when (state.supportsPassiveHeartRate) {
                            true -> "Supported"
                            false -> "Unsupported"
                            null -> "Checking..."
                        }
                        val rriLabel = if (state.vitalSensorCapabilities.hasHeartBeatRriSensor) "Ready" else "Restricted"
                        val tempLabel = if (state.vitalSensorCapabilities.hasSkinTemperatureSensor) "Ready" else "Restricted"
                        Text(
                            text = "Passive HR: $hwSupport\nR-R HRV: $rriLabel • Temp: $tempLabel\nLast BLE Sync: $lastSyncLabel",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
