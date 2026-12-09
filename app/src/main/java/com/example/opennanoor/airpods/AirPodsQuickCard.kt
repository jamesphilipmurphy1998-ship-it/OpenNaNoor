package com.example.opennanoor.airpods

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.opennanoor.service.AirPodsMonitor

/** Name for a listening mode the AirPods report. */
fun noiseModeLabel(mode: Int?): String = when (mode) {
    1 -> "Off"
    2 -> "Noise Cancellation"
    3 -> "Transparency"
    4 -> "Adaptive"
    else -> "Unknown"
}

/** Shown on long-press of the Bluetooth tile: connected AirPods, battery, noise control mode. */
@SuppressLint("MissingPermission")
@Composable
fun AirPodsQuickCard(onDismiss: () -> Unit) {
    val status by AirPodsMonitor.status.collectAsState()
    val name = runCatching {
        BluetoothAdapter.getDefaultAdapter()?.bondedDevices
            ?.mapNotNull { it.name }?.firstOrNull { it.contains("airpods", ignoreCase = true) }
    }.getOrNull() ?: "AirPods"
    val st = status
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
        title = { Text(if (st != null) name else "No AirPods connected") },
        text = {
            if (st == null) {
                Text("Open the case or put your AirPods in to connect them.")
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                        fun b(p: com.example.opennanoor.service.PodBattery?) =
                            PodBattery(p?.percent, p?.charging ?: false)
                        Ring("Left", b(st.leftBattery))
                        Ring("Right", b(st.rightBattery))
                        Ring("Case", b(st.caseBattery))
                    }
                    Text("Noise control", style = MaterialTheme.typography.bodyMedium)
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf(2 to "Noise Cancellation", 3 to "Transparency", 4 to "Adaptive", 1 to "Off").forEach { (mode, label) ->
                            val selected = st.noiseMode == mode
                            if (selected) {
                                Button(onClick = {}, modifier = Modifier.fillMaxWidth()) { Text(label) }
                            } else {
                                OutlinedButton(
                                    onClick = { AirPodsMonitor.setNoiseMode(mode) },
                                    modifier = Modifier.fillMaxWidth()
                                ) { Text(label) }
                            }
                        }
                    }
                }
            }
        },
    )
}
