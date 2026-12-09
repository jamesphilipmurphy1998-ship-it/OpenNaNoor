package com.example.opennanoor.airpods

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_BOOT_COMPLETED && Prefs.serviceWanted(context)) {
            runCatching { AirPodsAssistService.start(context) }
        }
    }
}
