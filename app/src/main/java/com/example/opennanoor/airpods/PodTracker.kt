package com.example.opennanoor.airpods

import kotlin.math.abs

/**
 * Picks out YOUR AirPods from every Apple advert in range and filters their signal.
 *
 * Adverts carry a rotating private address, so there is no permanent id to match. Instead:
 *  1. Only adverts of the same model as your paired AirPods count (a stranger's other model,
 *     phones, watches etc. are dropped before they can touch the reading).
 *  2. The tracker locks onto ONE address - automatically when a matching source is very close
 *     (< about 1 m), or when the user presses LOCK with the AirPods held against the phone - and
 *     from then on ignores every other address, however strong.
 *  3. When the locked address rotates (it goes silent and a new one of the same model appears at
 *     a similar strength straight afterwards) the lock follows it.
 *  4. The locked source's readings go through a Kalman filter, and a reading far from the
 *     estimate is distrusted rather than believed.
 */
class PodTracker(private val pairedName: () -> String?, private val fingerprint: () -> PodFingerprint?) {
    data class Snapshot(val recent: List<Int>, val filteredDbm: Double?, val locked: Boolean, val seq: Int = 0)

    private class Source(var last: Long) { val readings = ArrayDeque<Int>() }

    private val sources = HashMap<String, Source>()
    private var lockedAddr: String? = null
    private var x = Double.NaN // Kalman estimate (dBm)
    private var p = 0.0

    fun reset() { sources.clear(); lockedAddr = null; x = Double.NaN; merged.clear() }

    private val merged = ArrayDeque<Int>()
    private var seq = 0

    private fun matches(s: AirPodsState): Boolean {
        if (s.model == AirPodsModel.UNKNOWN) return false
        val name = pairedName()?.lowercase() ?: return true
        return when {
            "pro 3" in name -> s.model == AirPodsModel.AIRPODS_PRO_3
            "pro 2" in name -> s.model == AirPodsModel.AIRPODS_PRO_2 || s.model == AirPodsModel.AIRPODS_PRO_2_USBC
            else -> s.model.family == when {
                "max" in name -> "max"
                "pro" in name -> "pro"
                else -> "base"
            }
        }
    }

    /**
     * Do the advert's battery levels fit the user's own AirPods? Adverts only carry 10 % steps
     * and the left/right order can be flipped, so compare the pair order-free and allow one step.
     * Unknown readings (a bud still in the case, say) match anything.
     */
    private fun batteryFits(s: AirPodsState, fp: PodFingerprint): Boolean {
        fun near(a: Int?, b: Int?) = a == null || b == null || abs(a - b) <= 10
        val mine = listOf(fp.left, fp.right)
        val theirs = listOf(s.left.percent, s.right.percent)
        val straight = near(mine[0], theirs[0]) && near(mine[1], theirs[1])
        val swapped = near(mine[0], theirs[1]) && near(mine[1], theirs[0])
        return (straight || swapped) && near(fp.case, s.case.percent)
    }

    fun ingest(s: AirPodsState): Snapshot {
        if (!matches(s)) return snapshot()
        val fp = fingerprint()
        if (fp != null && !batteryFits(s, fp)) return snapshot() // somebody else's AirPods
        val now = s.seenAtMillis
        val isNew = s.address !in sources
        val src = sources.getOrPut(s.address) { Source(now) }
        val prevLast = src.last
        src.last = now
        src.readings.addLast(s.rssi)
        while (src.readings.size > 14) src.readings.removeFirst()
        sources.entries.removeAll { it.key != lockedAddr && now - it.value.last > FORGET_MS }

        val locked = lockedAddr
        // Rotation: the locked address went quiet and a new one appeared at a similar strength.
        if (locked != null && s.address != locked && isNew) {
            val ls = sources[locked]
            val quietFor = if (ls == null) Long.MAX_VALUE else now - ls.last
            if (quietFor in ROTATE_MIN_MS..ROTATE_MAX_MS && abs(s.rssi - x) <= 12) {
                sources.remove(locked)
                lockedAddr = s.address
            }
        }
        // With the user's battery fingerprint every advert that gets here is (probably) theirs -
        // the case and each bud broadcast separately - so ALL of them feed one filter. That is
        // two to three times the readings of following a single source.
        if (fp != null) {
            seq++
            merged.addLast(s.rssi)
            while (merged.size > 20) merged.removeFirst()
            if (lockedAddr != FP_MODE) {
                lockedAddr = FP_MODE
                x = s.rssi.toDouble(); p = R; farStreak = 0
            } else {
                kalman(s.rssi.toDouble())
            }
            return snapshot()
        } else if (lockedAddr == null) {
            // No fingerprint yet: only trust a source clearly right beside the phone.
            val best = sources.entries
                .filter { it.value.readings.size >= 3 && now - it.value.last < RECENT_MS }
                .maxByOrNull { it.value.readings.average() }
            if (best != null && best.value.readings.average() > AUTO_LOCK_DBM) lock(best.key)
        }
        if (s.address == lockedAddr) { seq++; kalman(s.rssi.toDouble()) }
        return snapshot()
    }

    /**
     * LOCK button: lock the strongest matching source heard in the last few seconds.
     * Returns its average strength (the "held against the phone" reading), or null if nothing
     * suitable is in range.
     */
    fun lockNow(nowMillis: Long): Double? {
        val best = sources.entries
            .filter { it.value.readings.isNotEmpty() && nowMillis - it.value.last < RECENT_MS }
            .maxByOrNull { it.value.readings.takeLast(4).average() } ?: return null
        val avg = best.value.readings.takeLast(4).average()
        if (avg < MANUAL_LOCK_DBM) return null
        lock(best.key)
        return avg
    }

    private fun lock(addr: String) {
        lockedAddr = addr
        val r = sources[addr]!!.readings
        x = r.average()
        p = R
        farStreak = 0
    }

    private var farStreak = 0
    private var lastFar = Double.NaN

    private fun kalman(z: Double) {
        if (x.isNaN()) { x = z; p = R; return }
        if (abs(z - x) > OUTLIER_DB) {
            // One far-off reading is probably a fade or reflection. But two in a row that agree
            // with each other mean the AirPods really did move: jump to the new level.
            if (farStreak >= 1 && abs(z - lastFar) <= 8) {
                x = (z + lastFar) / 2
                p = R
                farStreak = 0
                return
            }
            farStreak++
            lastFar = z
            p += Q
            val k = p / (p + R * 4)
            x += k * (z - x)
            p *= (1 - k)
            return
        }
        farStreak = 0
        p += Q
        val k = p / (p + R)
        x += k * (z - x)
        p *= (1 - k)
    }

    private fun snapshot(): Snapshot {
        val l = lockedAddr
        return if (l == FP_MODE) Snapshot(merged.toList(), x.takeIf { !it.isNaN() }, true, seq)
        else if (l != null) Snapshot(sources[l]?.readings?.toList().orEmpty(), x.takeIf { !it.isNaN() }, true, seq)
        else Snapshot(emptyList(), null, false)
    }

    private companion object {
        const val FP_MODE = "*fingerprint"
        const val Q = 3.0          // how fast the true signal can drift between readings (dBm^2)
        const val OUTLIER_DB = 10.0
        const val R = 36.0         // measurement noise: ~6 dBm standard deviation
        const val AUTO_LOCK_DBM = -52.0
        const val MANUAL_LOCK_DBM = -75.0
        const val RECENT_MS = 10_000L
        const val FORGET_MS = 30_000L
        const val ROTATE_MIN_MS = 2_000L
        const val ROTATE_MAX_MS = 15_000L
    }
}
