package com.example.opennanoor.airpods

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothProfile
import com.example.opennanoor.service.AirPodsMonitor
import com.example.opennanoor.service.AirPodsStatus
import kotlinx.coroutines.flow.collect
import com.example.opennanoor.airpods.FindBeeper
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.IntentFilter
import android.util.Log
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.example.opennanoor.MainActivity
import com.example.opennanoor.airpods.AirPodsScanner
import com.example.opennanoor.airpods.AirPodsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.catch
import com.example.opennanoor.airpods.AirPodsConnector
import com.example.opennanoor.airpods.AirPodsModel
import com.example.opennanoor.airpods.PodBattery
import kotlinx.coroutines.launch

/**
 * Keeps a filtered BLE scan running. When AirPods start advertising nearby after being quiet
 * (case lid opened / buds taken out) it shows the popup card, like iOS does.
 */
class AirPodsAssistService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var scanJob: Job? = null
    private lateinit var overlay: AirPodsOverlay

    private var lastSeen = 0L
    private var lastPopup = 0L

    // One popup per lid-open episode. The popup is "armed" only after the case has been seen
    // closed (or the AirPods disconnected) since the last one, and it additionally needs
    // evidence the buds were in the case just before - so buds that are merely out of the
    // case, connecting and disconnecting while you use your phone, never trigger it.
    private var popupArmed = true
    private var lastInCaseSeen = 0L
    private var lastNotifUpdate = 0L
    private var latest: AirPodsState? = null
    private var lastLidOpen = false
    private var popupPending = false
    private var lastConnectTry = 0L
    private var lastConnectAt = 0L
    private var wasBothInEar = false

    private var pausedByEar = false
    private var prevInCount = 0
    private var savedNoiseMode: Int? = null // mode to restore when both buds are back in
    // Recent (time, listening mode) readings taken while both buds were in. The AirPods can flip
    // to Transparency themselves a moment before we hear that a bud is out, so the mode to
    // restore is the one from a few seconds BEFORE the removal, not the one at that instant.
    private val modeHistory = ArrayDeque<Pair<Long, Int>>()

    private fun mediaKey(code: Int) {
        val am = getSystemService(android.media.AudioManager::class.java)
        am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(android.view.KeyEvent(android.view.KeyEvent.ACTION_UP, code))
    }

    /**
     * Ear detection: pause as soon as either bud comes out; when both are back in, cap the volume if the
     * AirPods only just connected, then resume whatever we paused (the ear pause or the beep's
     * pause). Never resumes while the loud beep is playing.
     */
    private fun onEarChanged(inCount: Int) {
        val both = inCount == 2
        val am = getSystemService(android.media.AudioManager::class.java)

        // Bud taken out: remember the current listening mode and switch to Transparency.
        if (prevInCount == 2 && inCount < 2 && Prefs.autoTransparency(this) && savedNoiseMode == null) {
            val nowT = SystemClock.elapsedRealtime()
            val before = modeHistory.lastOrNull { nowT - it.first >= MODE_LOOKBACK_MS }
                ?: modeHistory.firstOrNull()
            val mode = before?.second
            if (mode != null && mode != 3) {
                savedNoiseMode = mode
                Log.d(TAG, "bud removed -> transparency (was mode $mode)")
                if (AirPodsMonitor.status.value?.noiseMode != 3) AirPodsMonitor.setNoiseMode(3)
            }
        }
        if (prevInCount > inCount && !FindBeeper.active && am.isMusicActive) {
            Log.d(TAG, "a bud removed -> pause")
            pausedByEar = true
            mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PAUSE)
        }
        // We dropped the audio link while they were out: one bud going back in is enough to
        // bring it back. Resume only after A2DP is up again (see aclReceiver), or the music
        // would start on the phone.
        if (disconnectedByUs && inCount >= 1 && !reconnecting) {
            Log.d(TAG, "a bud back in -> reconnect audio (play waits for both buds)")
            reconnecting = true
            AirPodsConnector.connect(this) { Log.d(TAG, "reconnect -> $it") }
        }
        if (both && !wasBothInEar) {
            Log.d(TAG, "both buds in ear")
            if (SystemClock.elapsedRealtime() - lastConnectAt < JUST_CONNECTED_MS) {
                VolumeGuard.capImmediately(this)
            }
            savedNoiseMode?.let { saved ->
                // Only restore if it's still on the Transparency we set (not changed by hand).
                if (AirPodsMonitor.status.value?.noiseMode == 3) {
                    Log.d(TAG, "both buds in -> restore mode $saved")
                    AirPodsMonitor.setNoiseMode(saved)
                }
                savedNoiseMode = null
            }
            if (reconnecting) {
                // Second bud in before the audio is back: play as soon as it is (see aclReceiver).
                resumeAfterReconnect = true
                reconnectJob?.cancel()
                reconnectJob = scope.launch {
                    delay(RECONNECT_TIMEOUT_MS)
                    if (reconnecting) {
                        // Audio never came back to the pods: stay paused rather than play on the phone.
                        Log.d(TAG, "reconnect timed out -> staying paused")
                        reconnecting = false
                        resumeAfterReconnect = false
                        disconnectedByUs = false
                        pausedByEar = false
                    }
                }
            } else if ((pausedByEar || FindBeeper.pausedByBeep) && !FindBeeper.active) {
                pausedByEar = false
                FindBeeper.pausedByBeep = false
                mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY)
                Log.d(TAG, "resumed paused media")
            }
        }
        // Both buds out for 5 s: the media is already paused above; now drop the AirPods so that
        // pressing play on the phone plays from the phone speaker instead of the idle buds.
        // Started once per removal (not restarted by every status update while both stay out).
        if (inCount > 0) {
            removedJob?.cancel()
            removedJob = null
        } else if (removedJob?.isActive != true && !disconnectedByUs && Prefs.autoDisconnect(this)) {
            removedJob = scope.launch {
                delay(BOTH_OUT_DISCONNECT_MS)
                Log.d(TAG, "both buds out for ${BOTH_OUT_DISCONNECT_MS}ms -> disconnect")
                AirPodsConnector.disconnect(this@AirPodsAssistService)
                disconnectedByUs = true
            }
        }
        prevInCount = inCount
        wasBothInEar = both
    }

    private var removedJob: Job? = null
    private var disconnectedByUs = false
    private var resumeAfterReconnect = false
    private var reconnectJob: Job? = null
    private var reconnecting = false // audio reconnect requested, A2DP not up yet

    private fun resumeIfPaused() {
        reconnectJob?.cancel()
        reconnecting = false
        resumeAfterReconnect = false
        disconnectedByUs = false
        if ((pausedByEar || FindBeeper.pausedByBeep) && !FindBeeper.active) {
            pausedByEar = false
            FindBeeper.pausedByBeep = false
            mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_PLAY)
            Log.d(TAG, "resumed paused media")
        }
    }

    /** Battery for the popup straight from the pods' own channel, when OpenNaNoor has it. */
    private fun fromMonitor(st: AirPodsStatus): AirPodsState = AirPodsState(
        address = "", model = AirPodsModel.UNKNOWN,
        left = PodBattery(st.leftBattery?.percent, st.leftBattery?.charging ?: false),
        right = PodBattery(st.rightBattery?.percent, st.rightBattery?.charging ?: false),
        case = PodBattery(st.caseBattery?.percent, st.caseBattery?.charging ?: false),
        rssi = 0, seenAtMillis = SystemClock.elapsedRealtime(),
    )

    /** Double press on a stem skips to the next track. */
    private fun startStemWatch() {
        scope.launch {
            AirPodsMonitor.stemPresses.collect { press ->
                Log.d(TAG, "stem press type=${press.type} bud=${press.bud}")
                if (press.type == 6) mediaKey(android.view.KeyEvent.KEYCODE_MEDIA_NEXT)
            }
        }
    }

    /** Follows OpenNaNoor's AAP monitor: ear changes drive pause/resume, battery fills the popup. */
    private fun startMonitorWatch() {
        scope.launch {
            AirPodsMonitor.status.collect { st ->
                if (st == null) {
                    wasBothInEar = false
                    prevInCount = 0
                } else {
                    if (st.inEarCount == 2 && st.noiseMode != null) {
                        val t = SystemClock.elapsedRealtime()
                        modeHistory.addLast(t to st.noiseMode)
                        while (modeHistory.size > 1 && t - modeHistory.first().first > 30_000) modeHistory.removeFirst()
                    }
                    Prefs.updatePodFingerprint(
                        this@AirPodsAssistService, st.leftBattery?.percent, st.rightBattery?.percent, st.caseBattery?.percent,
                    )
                    onEarChanged(st.inEarCount)
                    if (overlay.isShowing && (st.leftBattery != null || st.rightBattery != null)) {
                        overlay.update(fromMonitor(st))
                    }
                }
            }
        }
    }

    /**
     * Paired AirPods connecting = lid opened; disconnecting = lid closed. Exact and fast, so these
     * drive the popup in and out; adverts fill in battery numbers and act as a fallback.
     */
    private val aclReceiver = object : BroadcastReceiver() {
        @SuppressLint("MissingPermission")
        override fun onReceive(c: Context, i: Intent) {
            val d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) ?: return
            if (d.bondState != BluetoothDevice.BOND_BONDED || !isAirPodsName(d.name)) return
            val now = SystemClock.elapsedRealtime()
            if (i.action == BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED) {
                if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_CONNECTED) {
                    Log.d(TAG, "A2DP connected -> cap volume")
                    AirPodsMonitor.wake()
                    lastConnectAt = now
                    VolumeGuard.capOnConnect(this@AirPodsAssistService)
                    val wasReconnecting = reconnecting
                    reconnectJob?.cancel()
                    reconnecting = false
                    disconnectedByUs = false
                    // Both buds already in: play now. Otherwise stay paused; the second bud
                    // going in resumes through the normal path.
                    if (resumeAfterReconnect || (wasReconnecting && prevInCount == 2)) {
                        scope.launch { delay(800); resumeIfPaused() }
                    }
                } else if (i.getIntExtra(BluetoothProfile.EXTRA_STATE, -1) == BluetoothProfile.STATE_DISCONNECTED) {
                    // Not our doing (case closed, out of range): nothing of ours to undo.
                    if (!disconnectedByUs && !reconnecting) resumeAfterReconnect = false
                }
                return
            }
            if (i.action == BluetoothDevice.ACTION_ACL_DISCONNECTED) {
                Log.d(TAG, "ACL disconnected -> dismiss")
                LastSeen.record(this@AirPodsAssistService, 0, force = true)
                removedJob?.cancel(); removedJob = null
                reconnectJob?.cancel()
                reconnecting = false
                disconnectedByUs = false
                resumeAfterReconnect = false
                popupArmed = true
                savedNoiseMode = null
                modeHistory.clear()
                wasBothInEar = false
                prevInCount = 0
                overlay.dismiss()
                return
            }
            Log.d(TAG, "ACL connected -> popup")
            AirPodsMonitor.wake()
            VolumeGuard.capOnConnect(this@AirPodsAssistService)
            if (!Prefs.popupEnabled(this@AirPodsAssistService)) return
            lastSeen = now
            if (now - lastPopup < COOLDOWN_MS) return
            if (!popupArmed || now - lastInCaseSeen > IN_CASE_WINDOW_MS) {
                Log.d(TAG, "  no popup: buds weren't just in the case (armed=$popupArmed)")
                return
            }
            if (budsKnownOutOfCase()) { Log.d(TAG, "  no popup: pods report no bud in the case"); return }
            lastPopup = now
            popupArmed = false
            // Show instantly with the last known battery (or dashes); live adverts update it.
            val known = latest?.takeIf { now - it.seenAtMillis < 60_000 }
            showPopup(known ?: AirPodsState(
                address = d.address, model = AirPodsModel.UNKNOWN,
                left = PodBattery(null, false), right = PodBattery(null, false),
                case = PodBattery(null, false), rssi = 0, seenAtMillis = now,
            ))
        }
    }

    override fun onCreate() {
        super.onCreate()
        overlay = AirPodsOverlay(this)
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CH_SERVICE, "AirPods monitoring", NotificationManager.IMPORTANCE_MIN),
        )
        nm.createNotificationChannel(
            NotificationChannel(CH_POPUP, "AirPods popup", NotificationManager.IMPORTANCE_HIGH),
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!hasBluetoothPermissions()) {
            stopSelf()
            return START_NOT_STICKY
        }
        VolumeGuard.restoreAfterCrash(this)
        startForeground(
            NOTIF_ID,
            serviceNotification(null),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
        )
        if (scanJob == null) {
            registerReceiver(
                aclReceiver, IntentFilter().apply {
                    addAction(BluetoothDevice.ACTION_ACL_CONNECTED)
                    addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
                    addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
                }, Context.RECEIVER_EXPORTED,
            )
            startScan()
            AirPodsMonitor.start(this)
            startMonitorWatch()
            startStemWatch()
        }
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startScan() {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter
        scanJob = scope.launch {
            AirPodsScanner(adapter).scan()
                .catch { stopSelf() }
                .collect { onAirPods(it) }
        }
    }

    /** If adverts stop while the card is up (lid closed), take it down quickly. */
    private fun startWatchdog() {
        scope.launch {
            while (true) {
                delay(500)
                if (overlay.isShowing && SystemClock.elapsedRealtime() - lastSeen > SILENCE_MS) {
                    overlay.dismiss()
                }
            }
        }
    }

    private fun onAirPods(s: AirPodsState) {
        Log.d(TAG, "advert model=${"%04X".format(s.model.id)} ${s.model} rssi=${s.rssi} addr=${s.address} raw=${s.raw}")
        // Only react if the user actually has AirPods of this kind paired.
        if (!matchesPaired(s)) { Log.d(TAG, "  ignored: no matching paired AirPods"); return }
        latest = s
        LastSeen.record(this, s.rssi)
        val now = SystemClock.elapsedRealtime()
        lastSeen = now

        if (now - lastNotifUpdate > 5_000) {
            lastNotifUpdate = now
            getSystemService(NotificationManager::class.java).notify(NOTIF_ID, serviceNotification(s))
        }

        val close = s.rssi >= MIN_RSSI
        // Buds out of the case report no case battery and aren't charging; only an advert that
        // shows a pod in the case says anything about the lid.
        val inCase = s.case.percent != null || s.left.charging || s.right.charging
        Log.d(TAG, "  lidOpen=${s.lidOpen} close=$close inCase=$inCase showing=${overlay.isShowing}")
        if (!inCase) return
        if (close) lastInCaseSeen = now

        if (!s.lidOpen) {
            overlay.dismiss()
            lastLidOpen = false
            popupPending = false
            if (close) popupArmed = true // the case was closed: the next opening gets a popup
        } else {
            // A lid-open episode wants exactly one popup; keep it pending until a close-enough
            // advert arrives (the first one can be a weak reading).
            if (!lastLidOpen) popupPending = true
            // Adverts only arrive while the buds are NOT connected to us, so an open-lid advert
            // means we should be connected but aren't: (re)request the connection, rate-limited.
            if (now - lastConnectTry > CONNECT_RETRY_MS) {
                lastConnectTry = now
                AirPodsConnector.connect(this) { Log.d(TAG, "auto-connect (lid open, not connected): $it") }
            }
            lastLidOpen = true
            if (overlay.isShowing) {
                overlay.update(s)
                popupPending = false
            } else if (popupPending && popupArmed && close && now - lastPopup > COOLDOWN_MS && !budsKnownOutOfCase()) {
                popupPending = false
                popupArmed = false
                lastPopup = now
                showPopup(s)
            }
        }
    }

    private fun isAirPodsName(name: String?) = name?.contains("airpods", ignoreCase = true) == true

    private fun family(name: String): String = when {
        name.contains("max", ignoreCase = true) -> "max"
        name.contains("pro", ignoreCase = true) -> "pro"
        else -> "base"
    }

    /**
     * BLE adverts use rotating private addresses Android can't tie to the bonded device, so match
     * on "something AirPods-like is paired and this advert is the same family".
     */
    @SuppressLint("MissingPermission")
    private fun matchesPaired(s: AirPodsState): Boolean {
        val adapter = getSystemService(BluetoothManager::class.java)?.adapter ?: return false
        val paired = adapter.bondedDevices.orEmpty().mapNotNull { it.name }.filter(::isAirPodsName)
        if (paired.isEmpty()) return false
        val fam = s.model.family ?: return true
        return paired.any { family(it) == fam }
    }

    /**
     * The pods' own link says exactly where the buds are. If it is up and reports no bud in the
     * case, they're out being used (or lying about), so a "case opened" popup would be wrong.
     */
    private fun budsKnownOutOfCase(): Boolean {
        val st = AirPodsMonitor.status.value ?: return false
        return st.inCaseCount == 0
    }

    private fun showPopup(s: AirPodsState) {
        if (!Prefs.popupEnabled(this)) return
        Log.d(TAG, "showPopup called (overlay=${Settings.canDrawOverlays(this)})")
        if (Settings.canDrawOverlays(this)) {
            overlay.show(s)
        } else {
            // Fallback: heads-up notification.
            val n = NotificationCompat.Builder(this, CH_POPUP)
                .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
                .setContentTitle(s.model.label)
                .setContentText(summary(s))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setTimeoutAfter(8_000)
                .setContentIntent(openAppIntent())
                .build()
            getSystemService(NotificationManager::class.java).notify(POPUP_ID, n)
        }
    }

    private fun serviceNotification(s: AirPodsState?): Notification =
        NotificationCompat.Builder(this, CH_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle(s?.model?.label ?: "Watching for AirPods")
            .setContentText(s?.let(::summary) ?: "Open your case to see battery")
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .build()

    private fun summary(s: AirPodsState): String {
        fun p(v: Int?) = v?.let { "$it%" } ?: "—"
        return "L ${p(s.left.percent)}  R ${p(s.right.percent)}  Case ${p(s.case.percent)}"
    }

    private fun openAppIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )

    private fun hasBluetoothPermissions() = listOf(
        Manifest.permission.BLUETOOTH_SCAN,
        Manifest.permission.BLUETOOTH_CONNECT,
    ).all { ContextCompat.checkSelfPermission(this, it) == PackageManager.PERMISSION_GRANTED }

    override fun onDestroy() {
        runCatching { unregisterReceiver(aclReceiver) }
        overlay.dismiss()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CH_SERVICE = "service"
        private const val CH_POPUP = "popup"
        private const val NOTIF_ID = 1
        private const val POPUP_ID = 2
        private const val QUIET_MS = 3_000L    // no advert for this long => lid was closed
        private const val COOLDOWN_MS = 4_000L
        private const val IN_CASE_WINDOW_MS = 15_000L
        private const val MODE_LOOKBACK_MS = 3_000L
        private const val SILENCE_MS = 6_000L
        private const val TAG = "AirPodsAssistService"
        private const val JUST_CONNECTED_MS = 60_000L
        private const val BOTH_OUT_DISCONNECT_MS = 5_000L
        private const val RECONNECT_TIMEOUT_MS = 6_000L
        private const val CONNECT_RETRY_MS = 8_000L
        private const val MIN_RSSI = -65        // roughly "held next to the phone"

        fun start(ctx: Context) =
            ContextCompat.startForegroundService(ctx, Intent(ctx, AirPodsAssistService::class.java))

        fun stop(ctx: Context) {
            ctx.stopService(Intent(ctx, AirPodsAssistService::class.java))
        }
    }
}
