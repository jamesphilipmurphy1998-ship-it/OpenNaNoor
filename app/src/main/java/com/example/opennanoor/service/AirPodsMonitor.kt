package com.example.opennanoor.service

import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothSocket
import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import org.lsposed.hiddenapibypass.HiddenApiBypass
import kotlin.coroutines.coroutineContext

/** One AirPods bud or the case, as the pods themselves report it. */
data class PodBattery(val percent: Int, val charging: Boolean)

data class AirPodsStatus(
    val leftBattery: PodBattery? = null,
    val rightBattery: PodBattery? = null,
    val caseBattery: PodBattery? = null,
    /** The AAP channel reports "primary"/"secondary" pod, not physically left/right, so this is
     *  how many are currently in an ear - enough to drive pause/resume - not which side. */
    val inEarCount: Int = 0,
    /** How many buds the pods say are sitting in the charging case (ear state 0x02). */
    val inCaseCount: Int = 0,
    /** Listening mode the pods report: 1 off, 2 noise cancellation, 3 transparency, 4 adaptive. */
    val noiseMode: Int? = null
)

/**
 * Reads live status from an already-connected pair of AirPods over the same channel an iPhone
 * uses: AAP (Apple Accessory Protocol), a classic Bluetooth L2CAP socket on a fixed PSM the pods
 * always listen on once paired. This is NOT the "proximity pairing" BLE beacon AirPods also
 * broadcast (data starting `07 19` under Apple's manufacturer ID 0x004C) - that beacon is aimed at
 * OTHER, not-yet-connected devices ("look, pair with me"), and on-device testing confirmed it goes
 * quiet once this phone is already the connected one, which is exactly the case this feature cares
 * about. AAP is the channel the pods actually stay live on for a device they're already paired to.
 *
 * PSM 0x1001 and the packet layout below are the AAP protocol's own required bytes for
 * interoperating with AirPods hardware - functional wire-format constants (like a fixed port
 * number or opcode table), not creative content - collected by community reverse-engineering
 * (the LibrePods project) rather than sourced from Apple.
 *
 * `createInsecureL2capSocket(psm)` is a real method on BluetoothDevice but Android hides it from
 * ordinary reflection; HiddenApiBypass lifts that filter for this process only.
 */
object AirPodsMonitor {

    private const val TAG = "OnnAirPods"
    private const val AAP_PSM = 0x1001

    // Every AAP notification starts with this 4-byte header, then a 1-byte opcode.
    private val PACKET_HEADER = byteArrayOf(0x04, 0x00, 0x04, 0x00)
    private const val OPCODE_BATTERY = 0x04
    private const val OPCODE_EAR = 0x06
    private const val OPCODE_CONTROL = 0x09
    private const val OPCODE_STEM_PRESS = 0x19
    private const val CONTROL_LISTENING_MODE = 0x0D

    // The three packets a client sends right after the socket opens: handshake, then which
    // notifications to subscribe to, then an explicit request for them - AirPods occasionally miss
    // the first attempt while still initialising, so this whole sequence is retried below.
    private val PACKET_HANDSHAKE = byteArrayOf(
        0x00, 0x00, 0x04, 0x00, 0x01, 0x00, 0x02, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
    )
    private val PACKET_SET_FEATURES = byteArrayOf(
        0x04, 0x00, 0x04, 0x00, 0x4d, 0x00, 0xff.toByte(), 0x00, 0x00, 0x00, 0x00, 0x00, 0x00, 0x00
    )
    private val PACKET_SUBSCRIBE_NOTIFICATIONS = byteArrayOf(
        0x04, 0x00, 0x04, 0x00, 0x0f, 0x00, 0xff.toByte(), 0xff.toByte(), 0xff.toByte(), 0xff.toByte()
    )

    // Tells the pods to report double presses to us (control command 0x39, bit 0x02) instead of
    // handling them internally. Single press and press-and-hold keep their normal behaviour.
    private val PACKET_STEM_CONFIG_DOUBLE = byteArrayOf(
        0x04, 0x00, 0x04, 0x00, 0x09, 0x00, 0x39, 0x02, 0x00, 0x00, 0x00
    )

    /** A stem press reported by the pods: type 5 single, 6 double, 7 triple, 8 long; bud 1 left, 2 right. */
    data class StemPress(val type: Int, val bud: Int)
    private val _stemPresses = MutableSharedFlow<StemPress>(extraBufferCapacity = 8)
    val stemPresses: SharedFlow<StemPress> = _stemPresses.asSharedFlow()

    private val _status = MutableStateFlow<AirPodsStatus?>(null)
    val status: StateFlow<AirPodsStatus?> = _status.asStateFlow()

    private var job: Job? = null
    private var socket: BluetoothSocket? = null

    init {
        runCatching { HiddenApiBypass.addHiddenApiExemptions("Landroid/bluetooth/") }
            .onFailure { Log.w(TAG, "hidden-api exemption failed: ${it.message}") }
    }

    private val wakeups = kotlinx.coroutines.channels.Channel<Unit>(kotlinx.coroutines.channels.Channel.CONFLATED)

    /** The AirPods just connected: try the AAP link now instead of on the next poll. */
    fun wake() { wakeups.trySend(Unit) }

    @SuppressLint("MissingPermission")
    fun start(context: Context) {
        if (job?.isActive == true) return
        job = CoroutineScope(Dispatchers.IO).launch {
            var backoffMs = 1000L
            while (isActive) {
                val device = findConnectedAirPods(context)
                if (device == null) {
                    kotlinx.coroutines.withTimeoutOrNull(4000) { wakeups.receive() }
                    continue
                }
                val began = System.currentTimeMillis()
                runCatching { connectAndListen(device) }
                    .onFailure { Log.d(TAG, "AAP session ended: ${it.message}") }
                _status.value = null
                if (System.currentTimeMillis() - began > 10_000) backoffMs = 1000L // it was a good session
                if (!isActive) return@launch
                // A wake() (pods just connected) cuts the wait short and resets the backoff.
                if (kotlinx.coroutines.withTimeoutOrNull(backoffMs) { wakeups.receive() } != null) {
                    backoffMs = 1000L
                } else {
                    backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                }
            }
        }
    }

    /** Ask the AirPods to switch listening mode (1 off, 2 noise cancellation, 3 transparency,
     *  4 adaptive). The pods echo the change back, which updates [status]. */
    fun setNoiseMode(mode: Int) {
        if (mode !in 1..4) return
        val out = socket?.outputStream ?: return
        CoroutineScope(Dispatchers.IO).launch {
            runCatching {
                out.write(PACKET_HEADER + byteArrayOf(0x09, 0x00, CONTROL_LISTENING_MODE.toByte(), mode.toByte(), 0x00, 0x00, 0x00))
                out.flush()
            }.onFailure { Log.w(TAG, "set noise mode failed: ${it.message}") }
        }
    }

    fun stop(context: Context) {
        job?.cancel()
        job = null
        runCatching { socket?.close() }
        socket = null
        _status.value = null
    }

    /**
     * A bonded device whose Android connection state is currently "connected" and whose name
     * looks like AirPods - the AAP socket only succeeds against a device actually connected over
     * classic Bluetooth right now, so this is a cheap pre-filter before attempting one.
     */
    @SuppressLint("MissingPermission")
    private fun findConnectedAirPods(context: Context): BluetoothDevice? {
        val adapter = BluetoothAdapter.getDefaultAdapter() ?: return null
        val bonded = runCatching { adapter.bondedDevices }.getOrNull() ?: return null
        return bonded.firstOrNull { device ->
            val name = device.name ?: return@firstOrNull false
            name.contains("airpods", ignoreCase = true) && isAclConnected(device)
        }
    }

    /** BluetoothDevice.isConnected() exists but, like the L2CAP constructors, is hidden from
     *  normal reflection - same HiddenApiBypass exemption covers it. */
    private fun isAclConnected(device: BluetoothDevice): Boolean =
        runCatching {
            HiddenApiBypass.invoke(BluetoothDevice::class.java, device, "isConnected") as Boolean
        }.getOrDefault(false)

    @SuppressLint("MissingPermission")
    private suspend fun connectAndListen(device: BluetoothDevice) {
        val newSocket = openL2capSocket(device) ?: run {
            Log.w(TAG, "no L2CAP constructor reachable on this device/OS build")
            return
        }
        socket = newSocket
        try {
            newSocket.connect()
            Log.i(TAG, "AAP channel open to ${device.name}")

            val out = newSocket.outputStream
            fun prime() = runCatching {
                out.write(PACKET_HANDSHAKE); out.write(PACKET_SET_FEATURES); out.write(PACKET_SUBSCRIBE_NOTIFICATIONS); out.write(PACKET_STEM_CONFIG_DOUBLE)
                out.flush()
            }
            prime()
            val primer = CoroutineScope(Dispatchers.IO).launch {
                delay(200); prime()
                delay(2800); prime()
            }

            val input = newSocket.inputStream
            val buffer = ByteArray(2048)
            try {
                while (coroutineContext.isActive) {
                    val n = input.read(buffer)
                    if (n <= 0) break
                    val packet = buffer.copyOf(n)
                    Log.d(TAG, "rx ${packet.joinToString(" ") { "%02X".format(it) }}")
                    handlePacket(packet)
                }
            } finally {
                primer.cancel()
            }
        } finally {
            runCatching { newSocket.close() }
            socket = null
        }
    }

    private fun openL2capSocket(device: BluetoothDevice): BluetoothSocket? {
        for (method in listOf("createInsecureL2capSocket", "createL2capSocket")) {
            val result = runCatching {
                HiddenApiBypass.invoke(BluetoothDevice::class.java, device, method, AAP_PSM) as BluetoothSocket
            }
            result.getOrNull()?.let { return it }
        }
        return null
    }

    private fun handlePacket(packet: ByteArray) {
        if (packet.size < 6 || !PACKET_HEADER.indices.all { packet[it] == PACKET_HEADER[it] }) return
        when (packet[4].toInt() and 0xFF) {
            OPCODE_BATTERY -> parseBattery(packet)?.let { _status.value = it }
            OPCODE_EAR -> parseEar(packet)?.let { earCount ->
                val inCase = if (packet.size >= 8) packet.slice(6..7).count { (it.toInt() and 0xFF) == 0x02 } else 0
                _status.value = (_status.value ?: AirPodsStatus()).copy(inEarCount = earCount, inCaseCount = inCase)
            }
            OPCODE_STEM_PRESS -> if (packet.size >= 8) {
                _stemPresses.tryEmit(StemPress(packet[6].toInt() and 0xFF, packet[7].toInt() and 0xFF))
            }
            OPCODE_CONTROL -> if (packet.size >= 8 && (packet[6].toInt() and 0xFF) == CONTROL_LISTENING_MODE) {
                val mode = packet[7].toInt() and 0xFF
                if (mode in 1..4) {
                    _status.value = (_status.value ?: AirPodsStatus()).copy(noiseMode = mode)
                }
            }
        }
    }

    /** count byte, then that many (part, 0x01, level, state, 0x01) quints -
     *  part: 0x04 left, 0x02 right, 0x08 case; state: 0x01 charging, else not. */
    private fun parseBattery(packet: ByteArray): AirPodsStatus? {
        if (packet.size < 7) return null
        val count = packet[6].toInt() and 0xFF
        var left: PodBattery? = null
        var right: PodBattery? = null
        var case: PodBattery? = null
        var i = 7
        repeat(count) {
            if (i + 4 >= packet.size) return@repeat
            val part = packet[i].toInt() and 0xFF
            val level = (packet[i + 2].toInt() and 0xFF).coerceIn(0, 100)
            val charging = (packet[i + 3].toInt() and 0xFF) == 0x01
            val battery = PodBattery(level, charging)
            when (part) {
                0x04 -> left = battery
                0x02 -> right = battery
                0x08 -> case = battery
            }
            i += 5
        }
        val previous = _status.value ?: AirPodsStatus()
        return previous.copy(
            leftBattery = left ?: previous.leftBattery,
            rightBattery = right ?: previous.rightBattery,
            caseBattery = case ?: previous.caseBattery
        )
    }

    /** Two pod-state bytes (primary, secondary): 0x00 in ear, 0x01 out, 0x02 in case. */
    private fun parseEar(packet: ByteArray): Int? {
        if (packet.size < 8) return null
        fun inEar(b: Byte) = (b.toInt() and 0xFF) == 0x00
        return (if (inEar(packet[6])) 1 else 0) + (if (inEar(packet[7])) 1 else 0)
    }
}
