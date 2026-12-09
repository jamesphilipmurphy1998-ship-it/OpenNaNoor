package com.example.opennanoor.airpods

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.util.Log

enum class ConnectResult { REQUESTED, BLOCKED, NOT_PAIRED }

/**
 * Asks Android to connect the paired AirPods as an audio device.
 *
 * Android only exposes BluetoothA2dp/BluetoothHeadset.connect() to system apps, so this tries the
 * hidden method by reflection and reports BLOCKED when the OS refuses (hidden-API restrictions or
 * a missing privileged permission). Callers should then fall back to the system Bluetooth screen.
 */
object AirPodsConnector {
    private const val TAG = "AirPodsConnector"

    @SuppressLint("MissingPermission")
    fun pairedAirPods(ctx: Context): BluetoothDevice? {
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return null
        return adapter.bondedDevices.orEmpty()
            .firstOrNull { it.name?.contains("airpods", ignoreCase = true) == true }
    }

    /**
     * Drops the audio links (A2DP + headset) to the paired AirPods so sound falls back to the phone.
     * The pods stay paired and reconnect on their own when put back in. Same hidden-API caveat as
     * [connect]; the result is only logged.
     */
    @SuppressLint("MissingPermission")
    fun disconnect(ctx: Context) {
        val adapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter ?: return
        val device = pairedAirPods(ctx) ?: return
        for (profile in intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
            adapter.getProfileProxy(
                ctx,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                        val worked = runCatching {
                            org.lsposed.hiddenapibypass.HiddenApiBypass.invoke(
                                proxy.javaClass, proxy, "disconnect", device,
                            ) as? Boolean ?: true
                        }.onFailure { Log.d(TAG, "disconnect() failed for profile $p: $it") }
                            .getOrDefault(false)
                        Log.d(TAG, "profile $p disconnect() -> $worked")
                        adapter.closeProfileProxy(p, proxy)
                    }

                    override fun onServiceDisconnected(p: Int) = Unit
                },
                profile,
            )
        }
    }

    @SuppressLint("MissingPermission")
    fun connect(ctx: Context, onResult: (ConnectResult) -> Unit) {
        val adapter: BluetoothAdapter = ctx.getSystemService(BluetoothManager::class.java)?.adapter
            ?: return onResult(ConnectResult.BLOCKED)
        val device = pairedAirPods(ctx) ?: return onResult(ConnectResult.NOT_PAIRED)

        var pending = 2
        var anyRequested = false
        fun finish(ok: Boolean) {
            anyRequested = anyRequested || ok
            if (--pending == 0) onResult(if (anyRequested) ConnectResult.REQUESTED else ConnectResult.BLOCKED)
        }

        for (profile in intArrayOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET)) {
            val ok = adapter.getProfileProxy(
                ctx,
                object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(p: Int, proxy: BluetoothProfile) {
                        val worked = runCatching {
                            val m = proxy.javaClass.getMethod("connect", BluetoothDevice::class.java)
                            m.invoke(proxy, device) as? Boolean ?: true
                        }.onFailure { Log.d(TAG, "connect() unavailable for profile $p: $it") }
                            .getOrDefault(false)
                        Log.d(TAG, "profile $p connect() -> $worked")
                        adapter.closeProfileProxy(p, proxy)
                        finish(worked)
                    }

                    override fun onServiceDisconnected(p: Int) = Unit
                },
                profile,
            )
            if (!ok) finish(false)
        }
    }
}
