package com.example.opennanoor.airpods

import android.Manifest
import android.content.pm.PackageManager
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.opennanoor.ui.theme.OpenNaNoorTheme

/**
 * "Find My" as its own app icon: opens straight into the Geiger-style finder. It is part of the
 * OpenNaNoor app (same code and settings), and the same finder is still on the AirPods page.
 */
class FindMyActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            OpenNaNoorTheme {
                val vm: AirPodsViewModel = viewModel()
                val ui by vm.state.collectAsStateWithLifecycle()
                val perms = arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
                fun granted() = perms.all {
                    ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED
                }
                val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    vm.onPermissionsResult(granted())
                }
                LaunchedEffect(Unit) { vm.onPermissionsResult(granted()) }

                if (!ui.permissionsGranted) {
                    Column(
                        Modifier.fillMaxSize().padding(24.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Find My needs the Nearby devices permission to hear your AirPods.")
                        Button(onClick = { launcher.launch(perms) }, modifier = Modifier.padding(top = 16.dp)) {
                            Text("Grant permission")
                        }
                    }
                } else {
                    FinderScreen(
                        rssiRecent = ui.rssiRecent,
                        filteredDbm = ui.filteredDbm,
                        locked = ui.locked,
                        signalSeq = ui.signalSeq,
                        connected = ui.pairedAirPods.any { it.connected },
                        onClose = { finish() },
                    )
                }
            }
        }
    }
}
