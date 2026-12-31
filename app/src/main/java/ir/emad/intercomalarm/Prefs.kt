package ir.emad.intercomalarm

import android.content.Context

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("intercom", Context.MODE_PRIVATE)
    fun getSensitivity(c: Context) = sp(c).getInt("sens", 60)
    fun setSensitivity(c: Context, v: Int) = sp(c).edit().putInt("sens", v).apply()
    fun getAlarmSec(c: Context) = sp(c).getInt("alarmSec", 60)
    fun setAlarmSec(c: Context, v: Int) = sp(c).edit().putInt("alarmSec", v).apply()
    fun getVibrate(c: Context) = sp(c).getBoolean("vibrate", true)
    fun setVibrate(c: Context, v: Boolean) = sp(c).edit().putBoolean("vibrate", v).apply()

    fun getMicSource(c: Context): MicSource =
        try { MicSource.valueOf(sp(c).getString("micSource", "AUTO") ?: "AUTO") }
        catch (_: Exception) { MicSource.AUTO }
    fun setMicSource(c: Context, v: MicSource) = sp(c).edit().putString("micSource", v.name).apply()

    fun getAlarmOutput(c: Context): AlarmOutput =
        try { AlarmOutput.valueOf(sp(c).getString("alarmOutput", "SPEAKER") ?: "SPEAKER") }
        catch (_: Exception) { AlarmOutput.SPEAKER }
    fun setAlarmOutput(c: Context, v: AlarmOutput) =
        sp(c).edit().putString("alarmOutput", v.name).apply()

    fun getProfile(c: Context): RingProfile? = RingProfile.decode(sp(c).getString("profileV2", null))
    fun setProfile(c: Context, p: RingProfile) =
        sp(c).edit().putString("profileV2", p.encode()).remove("freq").apply()
    fun clearCalibration(c: Context) =
        sp(c).edit().remove("profileV2").remove("freq").apply()

    /**
     * v1.0 stored a single learned frequency ("freq") which could be ambient
     * room sound (e.g. ~499 Hz). That calibration is invalid in v1.1: drop it
     * so the user re-learns with the spectral profile. Returns true if an old
     * calibration was discarded.
     */
    fun migrateOldCalibration(c: Context): Boolean {
        val s = sp(c)
        if (s.contains("freq") && getProfile(c) == null) {
            s.edit().remove("freq").apply()
            return true
        }
        return false
    }
}
