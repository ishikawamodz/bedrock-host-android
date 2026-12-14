package com.ishikawamodz.bedrockhost.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import com.ishikawamodz.bedrockhost.R
import com.ishikawamodz.bedrockhost.core.theme.BedrockColors
import com.ishikawamodz.bedrockhost.core.theme.BedrockNumericStyles

@Composable
fun HostScaffoldShell(
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        containerColor = MaterialTheme.colorScheme.background,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.app_name),
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.onBackground,
                )
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = BedrockColors.CobaltMuted,
                    border = BorderStroke(1.dp, BedrockColors.CobaltAccent),
                ) {
                    Text(
                        text = stringResource(R.string.host_engine_badge),
                        style = BedrockNumericStyles.labelNumeric,
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                    )
                }
            }

            Text(
                text = stringResource(R.string.host_shell_subtitle),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                ),
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outline),
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SpecRow(
                        label = stringResource(R.string.spec_abi_label),
                        value = stringResource(R.string.spec_abi_value),
                        valueStyle = BedrockNumericStyles.bodyNumeric,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SpecRow(
                        label = stringResource(R.string.spec_ipv4_port_label),
                        value = stringResource(R.string.spec_ipv4_port_value),
                        valueStyle = BedrockNumericStyles.bodyNumeric,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SpecRow(
                        label = stringResource(R.string.spec_ipv6_port_label),
                        value = stringResource(R.string.spec_ipv6_port_value),
                        valueStyle = BedrockNumericStyles.bodyNumeric,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SpecRow(
                        label = stringResource(R.string.spec_runtime_label),
                        value = stringResource(R.string.spec_runtime_value),
                        valueStyle = BedrockNumericStyles.bodyNumeric,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    SpecRow(
                        label = stringResource(R.string.spec_transport_label),
                        value = stringResource(R.string.spec_transport_value),
                        valueStyle = MaterialTheme.typography.bodyMedium,
                    )
                }
            }
        }
    }
}

@Composable
private fun SpecRow(
    label: String,
    value: String,
    valueStyle: TextStyle,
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
            style = valueStyle,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}
