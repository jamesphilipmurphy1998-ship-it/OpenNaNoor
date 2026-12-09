package com.example.opennanoor.airpods

import android.content.Context

/** Battery levels (%) last seen on the user's own AirPods over their private link; -1 = unknown. */
data class PodFingerprint(val left: Int?, val right: Int?, val case: Int?)

object Prefs {
    private const val FILE = "prefs"
    private const val KEY_POPUP = "popup_enabled"
    private const val KEY_SAFE_VOLUME = "safe_volume_enabled"
    private const val KEY_AUTO_TRANSPARENCY = "auto_transparency"
    private const val KEY_AUTO_DISCONNECT = "auto_disconnect"
    private const val KEY_FINDER_REF = "finder_ref_1m_v2"
    private const val KEY_BEEP_RESTORE = "beep_restore_volume"

    private fun p(ctx: Context) = ctx.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    fun popupEnabled(ctx: Context) = p(ctx).getBoolean(KEY_POPUP, false)
    fun setPopupEnabled(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_POPUP, v).apply()

    /** On by default: cap media volume to 25% whenever the AirPods connect. */
    fun safeVolumeEnabled(ctx: Context) = p(ctx).getBoolean(KEY_SAFE_VOLUME, true)
    fun setSafeVolumeEnabled(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_SAFE_VOLUME, v).apply()

    /** On by default: a bud out switches to Transparency, back in restores the previous mode. */
    fun autoTransparency(ctx: Context) = p(ctx).getBoolean(KEY_AUTO_TRANSPARENCY, true)
    fun setAutoTransparency(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_AUTO_TRANSPARENCY, v).apply()

    /** On by default: both buds out for 5 s disconnects the AirPods so audio falls back to the phone. */
    fun autoDisconnect(ctx: Context) = p(ctx).getBoolean(KEY_AUTO_DISCONNECT, true)
    fun setAutoDisconnect(ctx: Context, v: Boolean) = p(ctx).edit().putBoolean(KEY_AUTO_DISCONNECT, v).apply()

    /** Signal strength (dBm) at 1 m, learned when the user locks onto their AirPods. */
    fun finderRef1m(ctx: Context) = p(ctx).getInt(KEY_FINDER_REF, -68)
    fun setFinderRef1m(ctx: Context, v: Int) = p(ctx).edit().putInt(KEY_FINDER_REF, v.coerceIn(-78, -58)).apply()

    /**
     * The batteries of the user's own AirPods, kept up to date whenever they are connected. An
     * advert whose battery levels match is (very probably) theirs, which lets the finder pick
     * out their AirPods from strangers' without any manual step - even when they are lost.
     */
    fun podFingerprint(ctx: Context): PodFingerprint? {
        val pr = p(ctx)
        fun get(k: String) = pr.getInt(k, -1).takeIf { it >= 0 }
        val f = PodFingerprint(get("fp_left"), get("fp_right"), get("fp_case"))
        return f.takeIf { it.left != null || it.right != null }
    }

    fun updatePodFingerprint(ctx: Context, left: Int?, right: Int?, case: Int?) {
        val e = p(ctx).edit()
        left?.let { e.putInt("fp_left", it) }
        right?.let { e.putInt("fp_right", it) }
        case?.let { e.putInt("fp_case", it) }
        e.apply()
    }

    /** Background service is needed if either feature is on. */
    fun serviceWanted(ctx: Context) = popupEnabled(ctx) || safeVolumeEnabled(ctx)

    /** Volume to put back if the app died while the loud beep had raised it (-1 = none pending). */
    fun beepRestoreVolume(ctx: Context) = p(ctx).getInt(KEY_BEEP_RESTORE, -1)
    fun setBeepRestoreVolume(ctx: Context, v: Int) = p(ctx).edit().putInt(KEY_BEEP_RESTORE, v).commit()
}
