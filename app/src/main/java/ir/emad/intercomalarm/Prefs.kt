package ir.emad.intercomalarm

import android.content.Context

object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("intercom", Context.MODE_PRIVATE)
    fun getSensitivity(c: Context) = sp(c).getInt("sens", 60)
    fun setSensitivity(c: Context, v: Int) = sp(c).edit().putInt("sens", v).apply()
    fun getRingFreq(c: Context) = sp(c).getFloat("freq", 0f).toDouble()
    fun setRingFreq(c: Context, v: Double) = sp(c).edit().putFloat("freq", v.toFloat()).apply()
    fun getAlarmSec(c: Context) = sp(c).getInt("alarmSec", 60)
    fun setAlarmSec(c: Context, v: Int) = sp(c).edit().putInt("alarmSec", v).apply()
    fun getVibrate(c: Context) = sp(c).getBoolean("vibrate", true)
    fun setVibrate(c: Context, v: Boolean) = sp(c).edit().putBoolean("vibrate", v).apply()
}
