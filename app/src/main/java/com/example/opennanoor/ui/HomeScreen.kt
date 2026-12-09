package com.example.opennanoor.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.opennanoor.core.Feature
import com.example.opennanoor.core.FeatureCatalog
import com.example.opennanoor.core.Requirement
import com.example.opennanoor.launcher.IconPackInfo
import kotlin.math.roundToInt

data class FeatureState(
    val feature: Feature,
    val enabled: Boolean,
    val permissionGranted: Boolean
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    features: List<FeatureState>,
    foregroundApp: String?,
    iconPacks: List<IconPackInfo>,
    activePack: String?,
    isDefaultHome: Boolean,
    pageColumns: Int,
    pageRows: Int,
    onToggle: (Feature, Boolean) -> Unit,
    onGrant: (Requirement) -> Unit,
    onSelectPack: (String?) -> Unit,
    onOpenHomeSettings: () -> Unit,
    onSetPageColumns: (Int) -> Unit,
    onSetPageRows: (Int) -> Unit,
    isKeyboardEnabled: Boolean,
    onOpenKeyboardPicker: () -> Unit,
    onOpenAirPods: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = { TopAppBar(title = { Text("OpenNaNoor") }) }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { Spacer(Modifier.height(4.dp)) }

            item {
                HomeSwitcherCard(
                    isDefaultHome = isDefaultHome,
                    onOpenHomeSettings = onOpenHomeSettings
                )
            }

            if (foregroundApp != null) {
                item { ForegroundAppCard(foregroundApp) }
            }

            features.forEach { state ->
                item(key = state.feature.id) {
                    FeatureCard(
                        state = state,
                        onToggle = { onToggle(state.feature, it) },
                        onGrant = { onGrant(state.feature.requirement) }
                    )
                }
                if (state.feature.id == FeatureCatalog.ID_TINT) {
                    item(key = "keyboard_picker") {
                        KeyboardCard(
                            isEnabled = isKeyboardEnabled,
                            onOpenKeyboardPicker = onOpenKeyboardPicker
                        )
                    }
                }
            }

            item(key = "airpods_page") {
                Card(Modifier.fillMaxWidth()) {
                    Row(
                        Modifier.fillMaxWidth().padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(Modifier.weight(1f)) {
                            Text("AirPods", style = MaterialTheme.typography.titleMedium)
                            Text(
                                "Battery, case popup, safe volume, finder and ear detection.",
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                        TextButton(onClick = onOpenAirPods) { Text("Open") }
                    }
                }
            }

            item {
                IconPackCard(
                    packs = iconPacks,
                    active = activePack,
                    onSelect = onSelectPack
                )
            }

            item {
                PageLayoutCard(
                    columns = pageColumns,
                    rows = pageRows,
                    onChangeColumns = onSetPageColumns,
                    onChangeRows = onSetPageRows
                )
            }

            item { Spacer(Modifier.height(24.dp)) }
        }
    }
}

@Composable
private fun HomeSwitcherCard(
    isDefaultHome: Boolean,
    onOpenHomeSettings: () -> Unit
) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (isDefaultHome) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            }
        )
    ) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Home screen", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (isDefaultHome) {
                        "OpenNaNoor is your home screen."
                    } else {
                        "The Pixel launcher is your home screen."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onOpenHomeSettings) {
                Text(if (isDefaultHome) "Switch back" else "Switch to OpenNaNoor")
            }
        }
    }
}

/**
 * Android never lets an app silently switch the active keyboard - the
 * system's own picker is the only thing that can actually change it - so
 * this button opens that picker on demand instead of sending the user out
 * to Settings to dig for it. Whether OpenNaNoor's own keyboard shows up in
 * that list depends on it being switched on first, under Settings > System
 * > Languages & input > On-screen keyboard > Manage keyboards.
 */
@Composable
private fun KeyboardCard(isEnabled: Boolean, onOpenKeyboardPicker: () -> Unit) {
    Card(Modifier.fillMaxWidth()) {
        Row(
            Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text("Keyboard", style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(4.dp))
                Text(
                    text = if (isEnabled) {
                        "Pick which installed keyboard is active, including OpenNaNoor's own."
                    } else {
                        "OpenNaNoor's keyboard is built but needs switching on once in system settings before it can be chosen."
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            TextButton(onClick = onOpenKeyboardPicker) {
                Text(if (isEnabled) "Choose" else "Enable")
            }
        }
    }
}

@Composable
private fun IconPackCard(
    packs: List<IconPackInfo>,
    active: String?,
    onSelect: (String?) -> Unit
) {
    var open by remember { mutableStateOf(false) }
    val activeLabel = packs.firstOrNull { it.packageName == active }?.label
        ?: "System icons"

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Icon pack", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                text = if (packs.isEmpty()) {
                    "No icon packs installed. Any pack that works with Nova or ADW will work here."
                } else {
                    "Artwork used on the OpenNaNoor home screen."
                },
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Box {
                TextButton(onClick = { open = true }, enabled = packs.isNotEmpty()) {
                    Text(activeLabel)
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    DropdownMenuItem(
                        text = { Text("System icons") },
                        onClick = { onSelect(null); open = false }
                    )
                    packs.forEach { pack ->
                        DropdownMenuItem(
                            text = { Text(pack.label) },
                            onClick = { onSelect(pack.packageName); open = false }
                        )
                    }
                }
            }
        }
    }
}

/** How many columns and rows a home page's grid is divided into, 1-6 each. */
@Composable
private fun PageLayoutCard(
    columns: Int,
    rows: Int,
    onChangeColumns: (Int) -> Unit,
    onChangeRows: (Int) -> Unit
) {
    var columnsValue by remember(columns) { mutableFloatStateOf(columns.toFloat()) }
    var rowsValue by remember(rows) { mutableFloatStateOf(rows.toFloat()) }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Text("Page layout", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                text = "${columnsValue.toInt()} x ${rowsValue.toInt()} icons per home page.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Slider(
                value = columnsValue,
                onValueChange = { columnsValue = it.roundToInt().toFloat().coerceIn(1f, 6f) },
                onValueChangeFinished = { onChangeColumns(columnsValue.toInt()) },
                valueRange = 1f..6f,
                steps = 4
            )
            PageLayoutScale(selected = columnsValue.toInt())
            Spacer(Modifier.height(8.dp))
            Slider(
                value = rowsValue,
                onValueChange = { rowsValue = it.roundToInt().toFloat().coerceIn(1f, 6f) },
                onValueChangeFinished = { onChangeRows(rowsValue.toInt()) },
                valueRange = 1f..6f,
                steps = 4
            )
            PageLayoutScale(selected = rowsValue.toInt())
        }
    }
}

@Composable
private fun PageLayoutScale(selected: Int) {
    // Lines up with where the Slider's own thumb actually stops for each
    // step - its track is inset from the full width by the thumb's own
    // radius at both ends, so an unpadded SpaceBetween row would drift out
    // from under the thumb by that same amount at 1 and 6.
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        (1..6).forEach { n ->
            Text(
                text = "$n",
                style = MaterialTheme.typography.labelSmall,
                color = if (n == selected) {
                    MaterialTheme.colorScheme.primary
                } else {
                    MaterialTheme.colorScheme.outline
                }
            )
        }
    }
}

@Composable
private fun ForegroundAppCard(packageName: String) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer
        )
    ) {
        Column(Modifier.padding(16.dp)) {
            Text("Currently in front", style = MaterialTheme.typography.labelMedium)
            Spacer(Modifier.height(4.dp))
            Text(
                text = packageName,
                style = MaterialTheme.typography.bodyLarge,
                fontFamily = FontFamily.Monospace
            )
        }
    }
}

@Composable
private fun FeatureCard(
    state: FeatureState,
    onToggle: (Boolean) -> Unit,
    onGrant: () -> Unit
) {
    val feature = state.feature
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(Modifier.weight(1f)) {
                    Text(feature.title, style = MaterialTheme.typography.titleMedium)
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = feature.description,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = state.enabled,
                    onCheckedChange = onToggle,
                    enabled = feature.available && state.permissionGranted
                )
            }

            Spacer(Modifier.height(8.dp))

            when {
                !feature.available -> Text(
                    text = "Not built yet - needs ${feature.requirement.label}",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline
                )

                !state.permissionGranted -> Row(
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Needs ${feature.requirement.label}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.error
                    )
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = onGrant) { Text("Grant") }
                }

                feature.requirement == Requirement.NONE -> Text(
                    text = "Ready",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline
                )

                else -> Text(
                    text = feature.requirement.label + " granted",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.outline
                )
            }
        }
    }
}
