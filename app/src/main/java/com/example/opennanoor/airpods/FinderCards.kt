package com.example.opennanoor.airpods

import android.content.Intent
import android.net.Uri
import android.provider.Settings
import android.widget.Toast
import com.example.opennanoor.airpods.AirPodsConnector
import com.example.opennanoor.airpods.ConnectResult
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Job

/** Signal strength is jumpy (a wall or your body swings it 10-20 dBm); this settles it. */
fun smoothRssi(readings: List<Int>): Double {
    val w = readings.takeLast(14)
    if (w.isEmpty()) return Double.NaN
    // Radio fading only ever makes a reading look WEAKER than the truth in short bursts, so the
    // stronger half of the recent readings is the better guide to where the AirPods really are.
    val strongHalf = w.sortedDescending().take((w.size + 1) / 2)
    return strongHalf.average()
}

/** "Warmer / colder" finder driven by advert signal strength, with a Geiger-counter beep. */
@Composable
fun FinderCard(rssiRecent: List<Int>, onOpen: () -> Unit = {}) {
    val ctx = LocalContext.current
    var beep by remember { mutableStateOf(false) }
    val smoothed = smoothRssi(rssiRecent)
    val level = if (smoothed.isNaN()) 0f else ((smoothed + 90) / 60).coerceIn(0.0, 1.0).toFloat()

    GeigerBeep(active = beep && rssiRecent.isNotEmpty(), level = level)

    Card(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Find my AirPods", style = MaterialTheme.typography.titleMedium)
            Button(onClick = onOpen, modifier = Modifier.fillMaxWidth()) { Text("Open finder") }
            if (rssiRecent.isEmpty()) {
                Text(
                    "No signal yet. The case and buds only advertise every few seconds, so walk " +
                        "around slowly and give it a moment.",
                    style = MaterialTheme.typography.bodyMedium,
                )
                return@Column
            }
            val before = smoothRssi(rssiRecent.dropLast(2)).takeIf { rssiRecent.size > 3 && !it.isNaN() }
            val label = when {
                smoothed > -45 -> "Very close"
                smoothed > -60 -> "Close"
                smoothed > -75 -> "Nearby"
                else -> "Far"
            }
            val trend = when {
                before == null -> ""
                smoothed - before > 3 -> "  ·  getting warmer"
                smoothed - before < -3 -> "  ·  getting colder"
                else -> ""
            }
            Text(label + trend, style = MaterialTheme.typography.headlineSmall)
            LinearProgressIndicator(progress = { level }, modifier = Modifier.fillMaxWidth())
            Text("${smoothed.toInt()} dBm (smoothed)", style = MaterialTheme.typography.labelMedium)
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text("Beep and vibrate faster as you get closer", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                androidx.compose.material3.Switch(checked = beep, onCheckedChange = { beep = it })
            }
        }
    }
}

/** Where the phone was when it last heard the AirPods, with a button to open it in Maps. */
@Composable
fun LastSeenCard() {
    val ctx = LocalContext.current
    LastSeen.load(ctx)
    val sighting by LastSeen.sighting.collectAsState()
    var fg by remember { mutableStateOf(LastSeen.hasForegroundLocation(ctx)) }
    var bg by remember { mutableStateOf(LastSeen.hasBackgroundLocation(ctx)) }
    val launcher = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.RequestMultiplePermissions(),
    ) { fg = LastSeen.hasForegroundLocation(ctx); bg = LastSeen.hasBackgroundLocation(ctx) }
    val owner = androidx.lifecycle.compose.LocalLifecycleOwner.current
    androidx.compose.runtime.DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            if (e == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                fg = LastSeen.hasForegroundLocation(ctx); bg = LastSeen.hasBackgroundLocation(ctx)
            }
        }
        owner.lifecycle.addObserver(obs)
        onDispose { owner.lifecycle.removeObserver(obs) }
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Last seen", style = MaterialTheme.typography.titleMedium)
            val s = sighting
            if (s == null) {
                Text(
                    "Not recorded yet. Whenever your phone hears the AirPods (or they disconnect) it " +
                        "saves where you were, so you know where to start looking.",
                    style = MaterialTheme.typography.bodyMedium,
                )
            } else {
                val ago = android.text.format.DateUtils.getRelativeTimeSpanString(
                    s.timeMillis, System.currentTimeMillis(), android.text.format.DateUtils.MINUTE_IN_MILLIS,
                )
                Text("$ago", style = MaterialTheme.typography.headlineSmall)
                Text(
                    "Within about ${s.accuracyM.toInt().coerceAtLeast(5)} m of %.5f, %.5f".format(s.lat, s.lon),
                    style = MaterialTheme.typography.bodyMedium,
                )
                Button(onClick = {
                    val uri = Uri.parse("geo:${s.lat},${s.lon}?q=${s.lat},${s.lon}(My AirPods)")
                    runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        .onFailure { Toast.makeText(ctx, "No maps app found", Toast.LENGTH_SHORT).show() }
                }) { Text("Open in Maps") }
            }
            if (!fg) {
                Button(onClick = {
                    launcher.launch(arrayOf(android.Manifest.permission.ACCESS_FINE_LOCATION, android.Manifest.permission.ACCESS_COARSE_LOCATION))
                }) { Text("Allow location") }
            } else if (!bg) {
                Text(
                    "To record it while the app is closed, set Location to \"Allow all the time\" in the app's settings.",
                    style = MaterialTheme.typography.bodySmall,
                )
                OutlinedButton(onClick = {
                    ctx.startActivity(
                        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
                            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                    )
                }) { Text("Open app settings") }
            }
        }
    }
}

/** Loud locator tone through the buds (see [FindBeeper] for why it isn't a real Find My ring). */
@Composable
fun BeepCard(connected: Boolean) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var playing by remember { mutableStateOf<BeepSide?>(null) }
    var job by remember { mutableStateOf<Job?>(null) }
    var confirm by remember { mutableStateOf<BeepSide?>(null) }

    confirm?.let { side ->
        AlertDialog(
            onDismissRequest = { confirm = null },
            title = { Text("Very loud!") },
            text = {
                Text(
                    "This plays a loud tone at maximum volume. Make sure the AirPods are NOT in " +
                        "your ears. It stops after 30 seconds, or when you tap Stop.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirm = null
                    playing = side
                    job = scope.launchBeep(ctx, side) { played ->
                        playing = null
                        if (!played) Toast.makeText(
                            ctx,
                            "Nothing was played: the AirPods aren't the active audio output, or a bud is in an ear.",
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }) { Text("Play") }
            },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } },
        )
    }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Loud finder beep", style = MaterialTheme.typography.titleMedium)
            Text(
                if (connected) "AirPods are connected for audio."
                else "Connect the AirPods to this phone first (Bluetooth settings), with the buds " +
                    "out of the case.",
                style = MaterialTheme.typography.bodyMedium,
            )
            if (playing != null) {
                Button(onClick = { job?.cancel() }, modifier = Modifier.fillMaxWidth()) {
                    Text("Stop")
                }
            } else {
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { confirm = BeepSide.LEFT }, enabled = connected) { Text("Left") }
                    OutlinedButton(onClick = { confirm = BeepSide.RIGHT }, enabled = connected) { Text("Right") }
                    OutlinedButton(onClick = { confirm = BeepSide.BOTH }, enabled = connected) { Text("Both") }
                }
            }
            Text(
                "The case can't be made to beep from Android: its chime is triggered through " +
                    "Apple's Find My network.",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/** One-tap connect (best effort) plus the real Apple "Play Sound" via iCloud Find Devices. */
@Composable
fun ConnectAndFindMyCard(connected: Boolean) {
    val ctx = LocalContext.current
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Connect and ring", style = MaterialTheme.typography.titleMedium)
            Text(
                if (connected) "● Connected" else "○ Not connected",
                style = MaterialTheme.typography.titleSmall,
            )
            Button(
                enabled = !connected,
                onClick = {
                    AirPodsConnector.connect(ctx) { result ->
                        when (result) {
                            ConnectResult.REQUESTED ->
                                Toast.makeText(ctx, "Connecting AirPods…", Toast.LENGTH_SHORT).show()
                            ConnectResult.NOT_PAIRED ->
                                Toast.makeText(ctx, "Pair the AirPods in Bluetooth settings first", Toast.LENGTH_LONG).show()
                            ConnectResult.BLOCKED -> {
                                Toast.makeText(
                                    ctx, "Android won't let apps connect directly. Tap your AirPods here.",
                                    Toast.LENGTH_LONG,
                                ).show()
                                ctx.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                            }
                        }
                    }
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text(if (connected) "Connected" else "Connect AirPods") }
            Text(
                "If your iPhone is nearby with Bluetooth on, it may grab the AirPods first. " +
                    "Turn its Bluetooth off, or switch the AirPods to this phone.",
                style = MaterialTheme.typography.labelMedium,
            )
            OutlinedButton(
                onClick = {
                    ctx.startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://www.icloud.com/find")),
                    )
                },
                modifier = Modifier.fillMaxWidth(),
            ) { Text("Ring with Apple Find My (icloud.com)") }
            Text(
                "Sign in with your Apple ID on Apple's page, pick your AirPods, then tap Play Sound. " +
                    "This is Apple's real beep and can ring the case too.",
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

/** Caps media volume to 25% whenever the AirPods connect. On by default. */
@Composable
fun SafeVolumeCard() {
    val ctx = LocalContext.current
    var enabled by remember { mutableStateOf(com.example.opennanoor.airpods.Prefs.safeVolumeEnabled(ctx)) }
    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                Text("Safe volume (25%)", style = MaterialTheme.typography.titleMedium)
                androidx.compose.material3.Switch(checked = enabled, onCheckedChange = { on ->
                    enabled = on
                    com.example.opennanoor.airpods.Prefs.setSafeVolumeEnabled(ctx, on)
                    if (on) com.example.opennanoor.airpods.AirPodsAssistService.start(ctx)
                    else if (!com.example.opennanoor.airpods.Prefs.serviceWanted(ctx)) {
                        com.example.opennanoor.airpods.AirPodsAssistService.stop(ctx)
                    }
                })
            }
            Text(
                "Every time your AirPods connect, media volume is lowered to 25% if it is higher, so " +
                    "sound never starts loud in your ears. It applies to both buds together, because " +
                    "Android has a single volume for the connection. It never raises your volume.",
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}


@androidx.compose.runtime.Composable
fun AutoTransparencyCard() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var enabled by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(Prefs.autoTransparency(ctx))
    }
    androidx.compose.material3.Card(androidx.compose.ui.Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Column(
            androidx.compose.ui.Modifier.padding(16.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.foundation.layout.Row(
                androidx.compose.ui.Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Text(
                    "Transparency when a bud is out",
                    style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                    modifier = androidx.compose.ui.Modifier.weight(1f),
                )
                androidx.compose.material3.Switch(checked = enabled, onCheckedChange = {
                    enabled = it
                    Prefs.setAutoTransparency(ctx, it)
                })
            }
            androidx.compose.material3.Text(
                "Take a bud out and playback pauses and your AirPods switch to Transparency, so you " +
                    "can hear around you. Put it back and they return to the mode you had before " +
                    "(noise cancellation, adaptive or off) and playback resumes.",
                style = androidx.compose.material3.MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

@androidx.compose.runtime.Composable
fun AutoDisconnectCard() {
    val ctx = androidx.compose.ui.platform.LocalContext.current
    var enabled by androidx.compose.runtime.remember {
        androidx.compose.runtime.mutableStateOf(Prefs.autoDisconnect(ctx))
    }
    androidx.compose.material3.Card(androidx.compose.ui.Modifier.fillMaxWidth()) {
        androidx.compose.foundation.layout.Column(
            androidx.compose.ui.Modifier.padding(16.dp),
            verticalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp),
        ) {
            androidx.compose.foundation.layout.Row(
                androidx.compose.ui.Modifier.fillMaxWidth(),
                horizontalArrangement = androidx.compose.foundation.layout.Arrangement.SpaceBetween,
                verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
            ) {
                androidx.compose.material3.Text(
                    "Disconnect when both buds are out",
                    style = androidx.compose.material3.MaterialTheme.typography.titleMedium,
                    modifier = androidx.compose.ui.Modifier.weight(1f),
                )
                androidx.compose.material3.Switch(checked = enabled, onCheckedChange = {
                    enabled = it
                    Prefs.setAutoDisconnect(ctx, it)
                })
            }
            androidx.compose.material3.Text(
                "Both buds out for 5 seconds disconnects the AirPods, so audio you start afterwards " +
                    "plays from the phone. Put one bud back in and they reconnect, then playback resumes.",
                style = androidx.compose.material3.MaterialTheme.typography.bodySmall,
            )
        }
    }
}
