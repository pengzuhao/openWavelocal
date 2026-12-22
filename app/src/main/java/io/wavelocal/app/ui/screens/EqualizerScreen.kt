package io.wavelocal.app.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.wavelocal.app.viewmodel.WaveLocalUiState
import io.wavelocal.core.EqualizerEngine
import io.wavelocal.core.ReplayGainMode
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EqualizerScreen(
    state: WaveLocalUiState,
    onToggleEnabled: (Boolean) -> Unit,
    onToggleAutoHeadroom: (Boolean) -> Unit,
    onPreampChange: (Float) -> Unit,
    onBandGainChange: (Int, Float) -> Unit,
    onApplyPreset: (String) -> Unit,
    onSaveCustomPreset: (String) -> Unit,
    onDeleteCustomPreset: (String) -> Unit,
    onSelectReplayGainMode: (ReplayGainMode) -> Unit,
    onTogglePreventClipping: (Boolean) -> Unit,
    onReplayGainPreampChange: (Float) -> Unit
) {
    val eq = state.equalizerState
    val rgSettings = state.replayGainSettings
    val rgResult = state.replayGainResult
    var showSaveDialog by remember { mutableStateOf(false) }
    var customPresetName by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        // Header + Master Toggle
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column {
                Text(
                    text = "10-Band EQ Studio",
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold
                )
                Text(
                    text = "31 Hz – 16 kHz Parametric DSP & ReplayGain",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Switch(checked = eq.enabled, onCheckedChange = onToggleEnabled)
        }

        // Preset selector
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Presets",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    OutlinedButton(onClick = { showSaveDialog = true }) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(modifier = Modifier.width(4.dp))
                        Text("Save Custom")
                    }
                }
                Spacer(modifier = Modifier.height(8.dp))
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    eq.allPresets.forEach { preset ->
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FilterChip(
                                selected = eq.activePresetId == preset.id,
                                onClick = { onApplyPreset(preset.id) },
                                label = { Text(preset.name) }
                            )
                            if (!preset.isBuiltIn) {
                                IconButton(onClick = { onDeleteCustomPreset(preset.id) }) {
                                    Icon(Icons.Default.Delete, contentDescription = "Delete Preset")
                                }
                            }
                        }
                    }
                }
            }
        }

        // Preamp & 10-Band Sliders
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = String.format(Locale.US, "Preamp: %+.1f dB (Effective %+.1f dB)", eq.preampDb, eq.effectivePreampDb),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold
                    )
                }
                Slider(
                    value = eq.preampDb,
                    onValueChange = onPreampChange,
                    valueRange = EqualizerEngine.MIN_GAIN_DB..EqualizerEngine.MAX_GAIN_DB,
                    enabled = eq.enabled
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Auto Headroom Compensation",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Switch(
                        checked = eq.autoPreampHeadroom,
                        onCheckedChange = onToggleAutoHeadroom,
                        enabled = eq.enabled
                    )
                }

                Spacer(modifier = Modifier.height(6.dp))

                eq.bands.forEach { band ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${band.label}Hz",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.width(54.dp)
                        )
                        Slider(
                            value = band.gainDb,
                            onValueChange = { onBandGainChange(band.index, it) },
                            valueRange = EqualizerEngine.MIN_GAIN_DB..EqualizerEngine.MAX_GAIN_DB,
                            enabled = eq.enabled,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = String.format(Locale.US, "%+.1f", band.gainDb),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.width(44.dp)
                        )
                    }
                }
            }
        }

        // ReplayGain & Anti-Clipping Limiter
        Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(
                    text = "ReplayGain & Anti-Clipping Limiter",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ReplayGainMode.entries.forEach { mode ->
                        FilterChip(
                            selected = rgSettings.mode == mode,
                            onClick = { onSelectReplayGainMode(mode) },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Prevent Peak Clipping",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "Clamps linear gain using track/album peak ceiling",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = rgSettings.preventClipping,
                        onCheckedChange = onTogglePreventClipping
                    )
                }
                Text(
                    text = String.format(Locale.US, "ReplayGain Preamp: %+.1f dB", rgSettings.preampWithRgDb),
                    style = MaterialTheme.typography.labelMedium
                )
                Slider(
                    value = rgSettings.preampWithRgDb,
                    onValueChange = onReplayGainPreampChange,
                    valueRange = -12f..12f
                )
                Text(
                    text = String.format(
                        Locale.US,
                        "Active Output: %+.2f dB (%.3fx linear) • Source: %s%s",
                        rgResult.appliedGainDb,
                        rgResult.linearGain,
                        rgResult.source.name,
                        if (rgResult.clippingPrevented) " • Limiter Active" else ""
                    ),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.secondary
                )
            }
        }
    }

    if (showSaveDialog) {
        AlertDialog(
            onDismissRequest = { showSaveDialog = false },
            title = { Text("Save Custom EQ Preset") },
            text = {
                OutlinedTextField(
                    value = customPresetName,
                    onValueChange = { customPresetName = it },
                    label = { Text("Preset Name") },
                    singleLine = true
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        onSaveCustomPreset(customPresetName)
                        customPresetName = ""
                        showSaveDialog = false
                    }
                ) { Text("Save") }
            },
            dismissButton = {
                TextButton(onClick = { showSaveDialog = false }) { Text("Cancel") }
            }
        )
    }
}
