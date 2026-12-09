package com.example.opennanoor.airpods

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationManager
import android.os.Build
import androidx.core.content.ContextCompat
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

/** Where the phone was the last time it heard the AirPods. */
data class Sighting(val lat: Double, val lon: Double, val accuracyM: Float, val timeMillis: Long, val rssi: Int)

/**
 * Remembers the phone's position whenever the AirPods are heard (and when they disconnect), so
 * there is somewhere to start looking when they go missing. Stored only on this device.
 */
object LastSeen {
    private const val FILE = "last_seen"
    private const val MAX_ACCURACY_M = 50f
    private const val CACHED_MAX_AGE_MS = 2 * 60_000L
    private const val FIX_TIMEOUT_MS = 20_000L
    private const val STRONGEST_WINDOW_MS = 5 * 60_000L
    private const val MIN_GAP_MS = 30_000L

    private val _sighting = MutableStateFlow<Sighting?>(null)
    val sighting: StateFlow<Sighting?> = _sighting
    private var loaded = false
    private var lastSaved = 0L
    @Volatile private var pending = false

    fun load(ctx: Context) {
        if (loaded) return
        loaded = true
        val p = ctx.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (!p.contains("lat")) return
        _sighting.value = Sighting(
            Double.fromBits(p.getLong("lat", 0)), Double.fromBits(p.getLong("lon", 0)),
            p.getFloat("acc", 0f), p.getLong("time", 0), p.getInt("rssi", 0),
        )
    }

    fun hasForegroundLocation(ctx: Context) =
        ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    /** Needed for the background service to read location while the app is closed (API 29+). */
    fun hasBackgroundLocation(ctx: Context) =
        Build.VERSION.SDK_INT < 29 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.ACCESS_BACKGROUND_LOCATION) == PackageManager.PERMISSION_GRANTED

    /**
     * Saves where the phone is as the last sighting. Asks for a *fresh* fix (cached fixes can be
     * minutes old or from a different place) and refuses anything vaguer than [MAX_ACCURACY_M].
     * A weaker signal never overwrites a stronger one from the last few minutes, because the
     * strongest signal is the one closest to the AirPods. [force] (used on disconnect) skips the
     * rate limit but still respects that rule.
     */
    @SuppressLint("MissingPermission")
    fun record(ctx: Context, rssi: Int, force: Boolean = false) {
        val app = ctx.applicationContext
        load(app)
        val now = System.currentTimeMillis()
        if (!force && now - lastSaved < MIN_GAP_MS) return
        if (pending || !hasForegroundLocation(app)) return
        val old = _sighting.value
        if (old != null && now - old.timeMillis < STRONGEST_WINDOW_MS && rssi != 0 && old.rssi != 0 && rssi < old.rssi - 3) return
        if (force && old != null && now - old.timeMillis < 2 * 60_000L) return
        val lm = app.getSystemService(LocationManager::class.java) ?: return
        pending = true

        fun accept(fix: Location?) {
            pending = false
            if (fix == null || fix.accuracy > MAX_ACCURACY_M) return
            lastSaved = System.currentTimeMillis()
            val s = Sighting(fix.latitude, fix.longitude, fix.accuracy, lastSaved, rssi)
            _sighting.value = s
            app.getSharedPreferences(FILE, Context.MODE_PRIVATE).edit()
                .putLong("lat", s.lat.toRawBits()).putLong("lon", s.lon.toRawBits())
                .putFloat("acc", s.accuracyM).putLong("time", s.timeMillis).putInt("rssi", rssi)
                .apply()
        }

        // Best recent cached fix, used only if a fresh one can't be had.
        val cached = runCatching { lm.getProviders(true).mapNotNull { lm.getLastKnownLocation(it) } }
            .getOrNull().orEmpty()
            .filter { now - it.time <= CACHED_MAX_AGE_MS }
            .minByOrNull { it.accuracy }

        val provider = when {
            Build.VERSION.SDK_INT >= 31 && lm.isProviderEnabled(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
            lm.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
            lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
            else -> null
        }
        if (provider == null || Build.VERSION.SDK_INT < 30) { accept(cached); return }
        val cancel = android.os.CancellationSignal()
        android.os.Handler(android.os.Looper.getMainLooper()).postDelayed({ cancel.cancel() }, FIX_TIMEOUT_MS)
        runCatching {
            lm.getCurrentLocation(provider, cancel, ContextCompat.getMainExecutor(app)) { fresh -> accept(fresh ?: cached) }
        }.onFailure { accept(cached) }
    }
}
