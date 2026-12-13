package com.example.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.DirectionsRun
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.Air
import androidx.compose.material.icons.rounded.Bloodtype
import androidx.compose.material.icons.rounded.MonitorHeart
import androidx.compose.material.icons.rounded.Thermostat
import androidx.compose.material.icons.rounded.WaterDrop
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.HealthConnectSyncStatus
import com.example.data.SyncedVitalEntity
import com.example.health.HealthConnectVitalItem
import com.example.shared.VitalMetricType
import com.example.shared.VitalReadingPayload
import com.example.shared.VitalsPayloadCodec
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private fun iconForMetric(type: VitalMetricType): ImageVector = when (type) {
    VitalMetricType.VO2_MAX -> Icons.AutoMirrored.Rounded.DirectionsRun
    VitalMetricType.RESPIRATORY_RATE -> Icons.Rounded.Air
    VitalMetricType.BLOOD_PRESSURE -> Icons.Rounded.Bloodtype
    VitalMetricType.OXYGEN_SATURATION -> Icons.Rounded.WaterDrop
    VitalMetricType.SKIN_TEMPERATURE -> Icons.Rounded.Thermostat
    VitalMetricType.HRV_RMSSD -> Icons.Rounded.MonitorHeart
}

fun formatVitalValue(
    metricType: VitalMetricType,
    primaryValue: Double,
    secondaryValue: Double?
): String = when (metricType) {
    VitalMetricType.VO2_MAX -> String.format(Locale.US, "%.1f mL/kg/min", primaryValue)
    VitalMetricType.RESPIRATORY_RATE -> String.format(Locale.US, "%.1f rpm", primaryValue)
    VitalMetricType.BLOOD_PRESSURE -> {
        val sys = primaryValue.roundToInt()
        val dia = secondaryValue?.roundToInt() ?: 0
        "$sys/$dia mmHg"
    }
    VitalMetricType.OXYGEN_SATURATION -> String.format(Locale.US, "%.1f%%", primaryValue)
    VitalMetricType.SKIN_TEMPERATURE -> {
        val sign = if (primaryValue >= 0) "+" else ""
        val base = secondaryValue?.let { String.format(Locale.US, " (%.1f°C)", it) }.orEmpty()
        "$sign${String.format(Locale.US, "%.2f°C", primaryValue)}$base"
    }
    VitalMetricType.HRV_RMSSD -> String.format(Locale.US, "%.1f ms", primaryValue)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ExtendedVitalsOverviewCard(
    recentVitals: List<SyncedVitalEntity>,
    healthConnectVitals: List<HealthConnectVitalItem>,
    onOpenLogDialog: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "EXTENDED HEALTH CONNECT VITALS",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = "VO2 Max, Resp, BP, SpO2, Skin Temp & HRV",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                FilledTonalButton(
                    onClick = onOpenLogDialog,
                    modifier = Modifier.testTag("open_log_vital_dialog_button")
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Add,
                        contentDescription = null,
                        modifier = Modifier.size(18.dp)
                    )
                    Spacer(modifier = Modifier.width(4.dp))
                    Text("Log Vital")
                }
            }

            Spacer(modifier = Modifier.height(14.dp))

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                maxItemsInEachRow = 2
            ) {
                VitalMetricType.entries.forEach { metric ->
                    val hcItem = healthConnectVitals.firstOrNull { it.metricType == metric }
                    val localItem = recentVitals.firstOrNull { it.metricType == metric.name }

                    val displayValue = when {
                        hcItem != null -> formatVitalValue(metric, hcItem.primaryValue, hcItem.secondaryValue)
                        localItem != null -> formatVitalValue(metric, localItem.primaryValue, localItem.secondaryValue)
                        else -> "--"
                    }

                    val sourceBadge = when {
                        hcItem != null -> "Health Connect"
                        localItem != null -> localItem.healthConnectStatus
                        else -> "No reading"
                    }

                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(16.dp),
                        modifier = Modifier
                            .weight(1f, fill = true)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(
                                    imageVector = iconForMetric(metric),
                                    contentDescription = metric.displayLabel,
                                    tint = MaterialTheme.colorScheme.secondary,
                                    modifier = Modifier.size(16.dp)
                                )
                                Text(
                                    text = metric.displayLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = displayValue,
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = sourceBadge,
                                style = MaterialTheme.typography.labelSmall,
                                color = if (hcItem != null) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun SyncedVitalQueueCard(vital: SyncedVitalEntity) {
    val metric = remember(vital.metricType) {
        runCatching { VitalMetricType.valueOf(vital.metricType) }.getOrNull()
    }
    val formatter = remember { SimpleDateFormat("MMM d, HH:mm:ss", Locale.getDefault()) }
    val statusColor = when (vital.healthConnectStatus) {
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
                    text = metric?.let {
                        "${it.displayLabel}: ${formatVitalValue(it, vital.primaryValue, vital.secondaryValue)}"
                    } ?: vital.metricType,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                Surface(color = statusColor.copy(alpha = 0.16f), shape = CircleShape) {
                    Text(
                        text = vital.healthConnectStatus,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${vital.deviceModel} • ${vital.sourceLabel} • ${formatter.format(Date(vital.timestampEpochMs))}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            vital.errorMessage?.let { err ->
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
fun HealthConnectVitalRecordCard(item: HealthConnectVitalItem) {
    val formatter = remember { SimpleDateFormat("HH:mm:ss", Locale.getDefault()) }
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = iconForMetric(item.metricType),
                        contentDescription = item.metricType.displayLabel,
                        tint = MaterialTheme.colorScheme.secondary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = item.metricType.displayLabel,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Text(
                    text = formatVitalValue(item.metricType, item.primaryValue, item.secondaryValue),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "${formatter.format(Date(item.timestampEpochMs))} • Origin: ${item.originPackage} (${item.deviceModel ?: "Manual"})",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LogVitalDialog(
    onDismiss: () -> Unit,
    onSubmit: (VitalMetricType, Double, Double?) -> Unit
) {
    var selectedMetric by remember { mutableStateOf(VitalMetricType.OXYGEN_SATURATION) }
    var primaryInput by remember { mutableStateOf("") }
    var secondaryInput by remember { mutableStateOf("") }
    var errorText by remember { mutableStateOf<String?>(null) }

    val primaryLabel = when (selectedMetric) {
        VitalMetricType.VO2_MAX -> "VO2 Max (mL/kg/min, 10–100)"
        VitalMetricType.RESPIRATORY_RATE -> "Respiratory Rate (rpm, 4–60)"
        VitalMetricType.BLOOD_PRESSURE -> "Systolic (mmHg, 50–260)"
        VitalMetricType.OXYGEN_SATURATION -> "SpO2 (%, 50–100)"
        VitalMetricType.SKIN_TEMPERATURE -> "Temp Delta (°C, -10 to +10)"
        VitalMetricType.HRV_RMSSD -> "HRV RMSSD (ms, 1–500)"
    }

    val secondaryLabel = when (selectedMetric) {
        VitalMetricType.BLOOD_PRESSURE -> "Diastolic (mmHg, 30–180)"
        VitalMetricType.SKIN_TEMPERATURE -> "Baseline Temp °C (optional, 25–43)"
        else -> null
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Sync Vital to Health Connect") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "Select vital metric (for measurements from cuff, oximeter, or watch display):",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    VitalMetricType.entries.forEach { metric ->
                        FilterChip(
                            selected = selectedMetric == metric,
                            onClick = {
                                selectedMetric = metric
                                primaryInput = ""
                                secondaryInput = ""
                                errorText = null
                            },
                            label = { Text(metric.displayLabel, maxLines = 1) },
                            modifier = Modifier.testTag("vital_chip_${metric.name.lowercase()}")
                        )
                    }
                }

                OutlinedTextField(
                    value = primaryInput,
                    onValueChange = {
                        primaryInput = it
                        errorText = null
                    },
                    label = { Text(primaryLabel) },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("vital_primary_input")
                )

                if (secondaryLabel != null) {
                    OutlinedTextField(
                        value = secondaryInput,
                        onValueChange = {
                            secondaryInput = it
                            errorText = null
                        },
                        label = { Text(secondaryLabel) },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("vital_secondary_input")
                    )
                }

                errorText?.let { err ->
                    Text(
                        text = err,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val primary = primaryInput.replace(',', '.').toDoubleOrNull()
                    if (primary == null) {
                        errorText = "Enter a valid numeric value."
                        return@Button
                    }
                    val secondary = if (secondaryLabel != null && secondaryInput.isNotBlank()) {
                        secondaryInput.replace(',', '.').toDoubleOrNull() ?: run {
                            errorText = "Enter a valid secondary value."
                            return@Button
                        }
                    } else {
                        null
                    }
                    val probePayload = VitalReadingPayload(
                        readingId = "probe",
                        metricType = selectedMetric,
                        timestampEpochMs = System.currentTimeMillis(),
                        primaryValue = primary,
                        secondaryValue = secondary,
                        sourceLabel = "PHONE_MANUAL"
                    )
                    if (!VitalsPayloadCodec.isPhysiologicallyValid(probePayload)) {
                        errorText = "Value is outside valid physiological bounds."
                        return@Button
                    }
                    onSubmit(selectedMetric, primary, secondary)
                },
                modifier = Modifier.testTag("confirm_log_vital_button")
            ) {
                Text("Save & Sync")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("Cancel")
            }
        }
    )
}
