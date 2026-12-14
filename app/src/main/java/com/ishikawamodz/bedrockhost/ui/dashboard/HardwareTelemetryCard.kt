package com.ishikawamodz.bedrockhost.ui.dashboard

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles
import com.ishikawamodz.bedrockhost.telemetry.HardwareTelemetrySnapshot
import com.ishikawamodz.bedrockhost.ui.components.SectionCard
import com.ishikawamodz.bedrockhost.ui.components.StatusPill
import com.ishikawamodz.bedrockhost.ui.components.formatBytes
import kotlinx.coroutines.flow.StateFlow
import java.util.Locale

/**
 * Visibility-gated Hardware Telemetry Card.
 *
 * Strictly collects hardware telemetry ONLY inside this visible card using
 * `Lifecycle.State.RESUMED`, backed by `SharingStarted.WhileSubscribed(0, 0)`.
 * Strictly read-only: NEVER triggers shutdown or throttling on temperature.
 */
@Composable
fun HardwareTelemetryCard(
    telemetryFlow: StateFlow<HardwareTelemetrySnapshot?>,
    modifier: Modifier = Modifier,
) {
    val telemetry by telemetryFlow.collectAsStateWithLifecycle(
        minActiveState = Lifecycle.State.RESUMED,
    )
    HardwareTelemetryCardContent(
        telemetry = telemetry,
        modifier = modifier,
    )
}

@Composable
fun HardwareTelemetryCardContent(
    telemetry: HardwareTelemetrySnapshot?,
    modifier: Modifier = Modifier,
) {
    SectionCard(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = "Hardware Telemetry",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
            )
            StatusPill(
                text = "Read-only",
                containerColor = BedrockColors.GraphiteElevated,
                borderColor = BedrockColors.GraphiteBorder,
                textColor = BedrockColors.TextSecondary,
            )
        }

        val battery = telemetry?.battery
        val memStorage = telemetry?.memoryStorage

        val batteryText = if (battery != null) {
            val chargingLabel = if (battery.isCharging) "Charging" else "Discharging"
            String.format(
                Locale.US,
                "%d%% (%s) • %.1f°C",
                battery.percent,
                chargingLabel,
                battery.temperatureCelsius,
            )
        } else {
            "Sampling..."
        }

        val deviceRamText = if (memStorage != null && memStorage.totalRamBytes > 0L) {
            "${formatBytes(memStorage.availableRamBytes)} free / ${formatBytes(memStorage.totalRamBytes)}"
        } else {
            "Sampling..."
        }

        val appHeapText = if (telemetry != null && telemetry.appHeapMaxBytes > 0L) {
            "${formatBytes(telemetry.appHeapUsedBytes)} / ${formatBytes(telemetry.appHeapMaxBytes)}"
        } else {
            "—"
        }

        val storageText = if (memStorage != null && memStorage.totalStorageBytes > 0L) {
            "${formatBytes(memStorage.freeStorageBytes)} free / ${formatBytes(memStorage.totalStorageBytes)}"
        } else {
            "Sampling..."
        }

        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            TelemetryRow(label = "Battery & Temp", value = batteryText)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TelemetryRow(label = "Device RAM", value = deviceRamText)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TelemetryRow(label = "Host App Heap", value = appHeapText)
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            TelemetryRow(label = "Internal Storage", value = storageText)
        }
    }
}

@Composable
private fun TelemetryRow(
    label: String,
    value: String,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = BedrockNumericStyles.bodyNumeric,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
