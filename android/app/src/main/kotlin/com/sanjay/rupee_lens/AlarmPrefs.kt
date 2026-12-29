package com.sanjay.rupee_lens

import android.content.Context
import android.content.SharedPreferences
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

object AlarmPrefs {
    const val PREFS_NAME = "rupeelens_alarm_prefs"
    const val CHANNEL_ID = "rupeelens_daily_alarm_channel"
    const val ALARM_NOTIFICATION_ID = 9001

    const val DAILY_ALARM_REQUEST_CODE = 7001
    const val SNOOZE_ALARM_REQUEST_CODE = 7002
    const val FULL_SCREEN_REQUEST_CODE = 7003
    const val DISMISS_ACTION_REQUEST_CODE = 7004
    const val SNOOZE_ACTION_REQUEST_CODE = 7005

    const val ACTION_DAILY_ALARM = "com.sanjay.rupee_lens.ACTION_DAILY_ALARM"
    const val ACTION_SNOOZE_ALARM = "com.sanjay.rupee_lens.ACTION_SNOOZE_ALARM"
    const val ACTION_DISMISS_ALARM = "com.sanjay.rupee_lens.ACTION_DISMISS_ALARM"
    const val ACTION_STOP_SERVICE = "com.sanjay.rupee_lens.ACTION_STOP_SERVICE"
    const val ACTION_TRIGGER_TEST = "com.sanjay.rupee_lens.ACTION_TRIGGER_TEST"

    const val EXTRA_LAUNCH_ALARM = "launch_alarm"
    const val EXTRA_IS_TEST = "is_test"
    const val EXTRA_IS_SNOOZE = "is_snooze"
    const val EXTRA_SOUND_TYPE = "sound_type"
    const val EXTRA_SOUND_URI = "sound_uri"
    const val EXTRA_SOUND_NAME = "sound_name"
    const val EXTRA_SNOOZE_MINUTES = "snooze_minutes"
    const val EXTRA_TRIGGER_TIME_MILLIS = "trigger_time_millis"
    const val EXTRA_USER_ID = "user_id"

    const val KEY_ACTIVE_UID = "active_uid"
    const val KEY_IS_PLAYING = "alarm_is_playing"
    const val KEY_CURRENT_SOUND_NAME = "alarm_current_sound_name"
    const val KEY_CURRENT_SOUND_FALLBACK = "alarm_current_sound_fallback"
    const val KEY_CURRENT_IS_TEST = "alarm_current_is_test"
    const val KEY_CURRENT_TRIGGER_TIME = "alarm_current_trigger_time"
    const val KEY_CURRENT_SNOOZE_MINUTES = "alarm_current_snooze_minutes"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun todayKey(): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        return formatter.format(Date())
    }

    private fun uidSuffix(uid: String?): String =
        if (uid.isNullOrBlank()) "guest" else uid

    fun isEnabled(context: Context, uid: String? = getActiveUid(context)): Boolean =
        prefs(context).getBoolean("enabled_${uidSuffix(uid)}", false)

    fun getHour(context: Context, uid: String? = getActiveUid(context)): Int =
        prefs(context).getInt("hour_${uidSuffix(uid)}", 20)

    fun getMinute(context: Context, uid: String? = getActiveUid(context)): Int =
        prefs(context).getInt("minute_${uidSuffix(uid)}", 0)

    fun getSoundType(context: Context, uid: String? = getActiveUid(context)): String =
        prefs(context).getString("sound_type_${uidSuffix(uid)}", "default") ?: "default"

    fun getSoundUri(context: Context, uid: String? = getActiveUid(context)): String =
        prefs(context).getString("sound_uri_${uidSuffix(uid)}", "") ?: ""

    fun getSoundName(context: Context, uid: String? = getActiveUid(context)): String =
        prefs(context).getString("sound_name_${uidSuffix(uid)}", "Default Alarm") ?: "Default Alarm"

    fun getSnoozeMinutes(context: Context, uid: String? = getActiveUid(context)): Int =
        prefs(context).getInt("snooze_minutes_${uidSuffix(uid)}", 10)

    fun getActiveUid(context: Context): String? =
        prefs(context).getString(KEY_ACTIVE_UID, null)

    fun setActiveUid(context: Context, uid: String?) {
        prefs(context).edit().apply {
            if (uid.isNullOrBlank()) {
                remove(KEY_ACTIVE_UID)
            } else {
                putString(KEY_ACTIVE_UID, uid)
            }
            apply()
        }
    }

    fun saveConfig(
        context: Context,
        uid: String?,
        enabled: Boolean,
        hour: Int,
        minute: Int,
        soundType: String,
        soundUri: String,
        soundName: String,
        snoozeMinutes: Int,
    ) {
        val suffix = uidSuffix(uid)
        prefs(context).edit().apply {
            if (!uid.isNullOrBlank()) {
                putString(KEY_ACTIVE_UID, uid)
            }
            putBoolean("enabled_$suffix", enabled)
            putInt("hour_$suffix", hour)
            putInt("minute_$suffix", minute)
            putString("sound_type_$suffix", soundType)
            putString("sound_uri_$suffix", soundUri)
            putString("sound_name_$suffix", soundName)
            putInt("snooze_minutes_$suffix", snoozeMinutes)
            apply()
        }
    }

    fun saveExpenseDates(context: Context, uid: String?, dates: Set<String>) {
        val suffix = uidSuffix(uid)
        prefs(context).edit()
            .putStringSet("expense_dates_$suffix", HashSet(dates))
            .apply()
    }

    fun hasExpenseToday(context: Context, uid: String? = getActiveUid(context)): Boolean {
        val suffix = uidSuffix(uid)
        val dates = prefs(context).getStringSet("expense_dates_$suffix", emptySet()) ?: emptySet()
        return dates.contains(todayKey())
    }

    fun setPlayingState(
        context: Context,
        playing: Boolean,
        soundName: String = "",
        usedFallback: Boolean = false,
        isTest: Boolean = false,
        triggerTimeMillis: Long = 0L,
        snoozeMinutes: Int = 10,
    ) {
        prefs(context).edit().apply {
            putBoolean(KEY_IS_PLAYING, playing)
            putString(KEY_CURRENT_SOUND_NAME, soundName)
            putBoolean(KEY_CURRENT_SOUND_FALLBACK, usedFallback)
            putBoolean(KEY_CURRENT_IS_TEST, isTest)
            putLong(KEY_CURRENT_TRIGGER_TIME, triggerTimeMillis)
            putInt(KEY_CURRENT_SNOOZE_MINUTES, snoozeMinutes)
            apply()
        }
    }

    fun isPlaying(context: Context): Boolean =
        prefs(context).getBoolean(KEY_IS_PLAYING, false)
}
