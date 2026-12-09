package com.example.opennanoor.airpods

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel

private val REQUIRED_PERMISSIONS = arrayOf(
    Manifest.permission.BLUETOOTH_SCAN,
    Manifest.permission.BLUETOOTH_CONNECT,
)

/** The AirPods page opened from OpenNaNoor's settings screen. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AirPodsScreen(onBack: () -> Unit, vm: AirPodsViewModel = viewModel()) {
    BackHandler(onBack = onBack)
    val ctx = LocalContext.current
    val ui by vm.state.collectAsStateWithLifecycle()
    var showFinder by androidx.compose.runtime.saveable.rememberSaveable { androidx.compose.runtime.mutableStateOf(false) }

    fun allGranted() = REQUIRED_PERMISSIONS.all {
        ContextCompat.checkSelfPermission(ctx, it) == PackageManager.PERMISSION_GRANTED
    }

    val launcher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { vm.onPermissionsResult(allGranted()) }

    LaunchedEffect(Unit) { vm.onPermissionsResult(allGranted()) }

    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e ->
            if (e == Lifecycle.Event.ON_RESUME) vm.onPermissionsResult(allGranted())
        }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }

    if (showFinder) {
        FinderScreen(ui.rssiRecent, ui.filteredDbm, ui.locked, ui.signalSeq, ui.pairedAirPods.any { it.connected }) { showFinder = false }
        return
    }

    Scaffold(
        modifier = Modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = { Text("AirPods") },
                navigationIcon = { TextButton(onClick = onBack) { Text("Back") } },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Spacer(Modifier.height(4.dp))
            when {
                !ui.permissionsGranted -> {
                    Text("Nearby devices permission is needed to find your AirPods.")
                    Button(onClick = { launcher.launch(REQUIRED_PERMISSIONS) }) {
                        Text("Grant permission")
                    }
                }

                !ui.bluetoothEnabled -> {
                    Text("Bluetooth is off.")
                    Button(onClick = {
                        ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    }) { Text("Open Bluetooth settings") }
                }

                else -> {
                    PopupCard()
                    SafeVolumeCard()
                    AutoTransparencyCard()
                    AutoDisconnectCard()
                    val connected = ui.pairedAirPods.any { it.connected }
                    ConnectAndFindMyCard(connected)
                    FinderCard(ui.rssiRecent, onOpen = { showFinder = true })
                    LastSeenCard()
                    BeepCard(connected)
                    StatusCard(ui)
                    PairedCard(ui)
                    OutlinedButton(
                        onClick = { ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS)) },
                        modifier = Modifier.fillMaxWidth(),
                    ) { Text("Pair / connect in Bluetooth settings") }
                    OutlinedButton(onClick = vm::refresh, modifier = Modifier.fillMaxWidth()) {
                        Text("Rescan")
                    }
                }
            }
            ui.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private enum class Step { NONE, OVERLAY, BATTERY }

private fun needsOverlay(ctx: Context) = !Settings.canDrawOverlays(ctx)
private fun needsBattery(ctx: Context) =
    !ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName)

@Composable
private fun PopupCard() {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(Prefs.popupEnabled(ctx)) }
    var step by remember { mutableStateOf(Step.NONE) }

    fun firstNeeded(from: Step): Step = when {
        from <= Step.OVERLAY && needsOverlay(ctx) && from == Step.OVERLAY -> Step.OVERLAY
        from <= Step.BATTERY && needsBattery(ctx) -> Step.BATTERY
        else -> Step.NONE
    }
    fun begin() { step = if (needsOverlay(ctx)) Step.OVERLAY else firstNeeded(Step.BATTERY) }
    fun after(current: Step) { step = if (current == Step.OVERLAY) firstNeeded(Step.BATTERY) else Step.NONE }

    val notifLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { begin() } // service still works without it; continue the setup either way

    if (step == Step.OVERLAY) {
        AlertDialog(
            onDismissRequest = { after(Step.OVERLAY) },
            title = { Text("Show the card over other apps") },
            text = {
                Text(
                    "To pop up when you open your AirPods case, Android needs “Display over other apps” " +
                        "turned on for this app. Without it you'll only get a notification.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    ctx.startActivity(
                        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}")),
                    )
                    after(Step.OVERLAY)
                }) { Text("Open settings") }
            },
            dismissButton = { TextButton(onClick = { after(Step.OVERLAY) }) { Text("Not now") } },
        )
    }
    if (step == Step.BATTERY) {
        AlertDialog(
            onDismissRequest = { after(Step.BATTERY) },
            title = { Text("Keep it running in the background") },
            text = {
                Text(
                    "Android may stop background apps to save battery, which would stop the popup. " +
                        "Allow this app to run unrestricted so it keeps watching for your AirPods.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    ctx.startActivity(
                        Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${ctx.packageName}"),
                        ),
                    )
                    after(Step.BATTERY)
                }) { Text("Allow") }
            },
            dismissButton = { TextButton(onClick = { after(Step.BATTERY) }) { Text("Not now") } },
        )
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text("Popup when case opens", style = MaterialTheme.typography.titleMedium)
                Switch(checked = enabled, onCheckedChange = { on ->
                    enabled = on
                    Prefs.setPopupEnabled(ctx, on)
                    if (on) {
                        AirPodsAssistService.start(ctx)
                        if (ContextCompat.checkSelfPermission(
                                ctx, Manifest.permission.POST_NOTIFICATIONS,
                            ) != PackageManager.PERMISSION_GRANTED
                        ) notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                        else begin()
                    } else if (!Prefs.serviceWanted(ctx)) AirPodsAssistService.stop(ctx)
                })
            }
            Text(
                "Shows your AirPods' battery over any app when you open the case nearby.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@Composable
private fun StatusCard(ui: UiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            val pods = ui.airPods
            if (pods == null) {
                Text("No AirPods nearby", style = MaterialTheme.typography.titleMedium)
                Text(
                    "Open the case lid next to the phone, or put the buds in your ears.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                Text(pods.model.label, style = MaterialTheme.typography.titleMedium)
                BatteryRow("Left", pods.left)
                BatteryRow("Right", pods.right)
                BatteryRow("Case", pods.case)
                Text("Signal ${pods.rssi} dBm", style = MaterialTheme.typography.labelMedium)
            }
        }
    }
}

@Composable
private fun BatteryRow(label: String, battery: PodBattery) {
    Column {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label)
            val pct = battery.percent?.let { "$it%" } ?: "—"
            Text(if (battery.charging) "$pct ⚡" else pct)
        }
        Spacer(Modifier.height(4.dp))
        LinearProgressIndicator(
            progress = { (battery.percent ?: 0) / 100f },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun PairedCard(ui: UiState) {
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Paired AirPods", style = MaterialTheme.typography.titleMedium)
            if (ui.pairedAirPods.isEmpty()) {
                Text("None paired yet.", style = MaterialTheme.typography.bodyMedium)
            }
            ui.pairedAirPods.forEach {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(it.name)
                    Text(if (it.connected) "Connected" else "Not connected")
                }
            }
        }
    }
}
