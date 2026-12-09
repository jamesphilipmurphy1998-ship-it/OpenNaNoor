package com.example.opennanoor.airpods

import android.content.Context

object Prefs {
    private const val FILE = "prefs"
    private const val KEY_POPUP = "popup_enabled"
    private const val KEY_SAFE_VOLUME = "safe_volume_enabled"
    private const val KEY_AUTO_TRANSPARENCY = "auto_transparency"
    private const val KEY_AUTO_DISCONNECT = "auto_disconnect"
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

    /** Background service is needed if either feature is on. */
    fun serviceWanted(ctx: Context) = popupEnabled(ctx) || safeVolumeEnabled(ctx)

    /** Volume to put back if the app died while the loud beep had raised it (-1 = none pending). */
    fun beepRestoreVolume(ctx: Context) = p(ctx).getInt(KEY_BEEP_RESTORE, -1)
    fun setBeepRestoreVolume(ctx: Context, v: Int) = p(ctx).edit().putInt(KEY_BEEP_RESTORE, v).commit()
}
