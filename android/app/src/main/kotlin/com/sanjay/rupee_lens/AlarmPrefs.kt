package com.sanjay.rupee_lens

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * Process-wide, short-lived state shared between MainActivity and the alarm
 * service. Used to record why a service instance was torn down so that
 * onDestroy() does not overwrite the snoozed state with "dismissed".
 */
object AlarmRuntime {
    @Volatile
    var pendingStopReason: String? = null
}

object AlarmPrefs {
    const val PREFS_NAME = "rupeelens_alarm_prefs"
    const val LOG_TAG = "RupeeLensAlarm"
    const val CHANNEL_ID = "rupeelens_daily_alarm_channel_v2"
    const val FALLBACK_CHANNEL_ID = "rupeelens_alarm_fallback_channel"
    const val ALARM_NOTIFICATION_ID = 9001
    const val FALLBACK_NOTIFICATION_ID = 9002

    const val DAILY_ALARM_REQUEST_CODE = 7001
    const val SNOOZE_ALARM_REQUEST_CODE = 7002
    const val FULL_SCREEN_REQUEST_CODE = 7003
    const val DISMISS_ACTION_REQUEST_CODE = 7004
    const val SNOOZE_ACTION_REQUEST_CODE = 7005
    const val SHOW_ALARM_REQUEST_CODE = 7006
    const val DISMISS_NOTIFICATION_REQUEST_CODE = 7007

    const val ACTION_DAILY_ALARM = "com.sanjay.rupee_lens.ACTION_DAILY_ALARM"
    const val ACTION_SNOOZE_ALARM = "com.sanjay.rupee_lens.ACTION_SNOOZE_ALARM"
    const val ACTION_DISMISS_ALARM = "com.sanjay.rupee_lens.ACTION_DISMISS_ALARM"
    const val ACTION_STOP_SERVICE = "com.sanjay.rupee_lens.ACTION_STOP_SERVICE"
    const val ACTION_ALARM_FINISHED = "com.sanjay.rupee_lens.ACTION_ALARM_FINISHED"

    const val REPEAT_DAILY = "daily"
    const val REPEAT_ONCE = "once"

    const val HANDLED_DISMISSED = "dismissed"
    const val HANDLED_SNOOZED = "snoozed"
    const val HANDLED_SKIPPED_EXPENSE = "skipped_expense"

    const val EXTRA_LAUNCH_ALARM = "launch_alarm"
    const val EXTRA_IS_SNOOZE = "is_snooze"
    const val EXTRA_IS_ONE_TIME = "is_one_time"
    const val EXTRA_APPLY_EXPENSE_CHECK = "apply_expense_check"
    const val EXTRA_SOUND_TYPE = "sound_type"
    const val EXTRA_SOUND_URI = "sound_uri"
    const val EXTRA_SOUND_NAME = "sound_name"
    const val EXTRA_USED_FALLBACK = "used_fallback"
    const val EXTRA_SNOOZE_MINUTES = "snooze_minutes"
    const val EXTRA_VIBRATION_ENABLED = "vibration_enabled"
    const val EXTRA_TRIGGER_TIME_MILLIS = "trigger_time_millis"
    const val EXTRA_USER_ID = "user_id"

    const val KEY_ACTIVE_UID = "active_uid"
    const val KEY_IS_PLAYING = "alarm_is_playing"
    const val KEY_CURRENT_SOUND_NAME = "alarm_current_sound_name"
    const val KEY_CURRENT_SOUND_FALLBACK = "alarm_current_sound_fallback"
    const val KEY_CURRENT_TRIGGER_TIME = "alarm_current_trigger_time"
    const val KEY_CURRENT_SNOOZE_MINUTES = "alarm_current_snooze_minutes"
    const val KEY_CURRENT_IS_SNOOZE = "alarm_current_is_snooze"
    const val KEY_CURRENT_IS_ONE_TIME = "alarm_current_is_one_time"
    const val KEY_CURRENT_APPLY_EXPENSE_CHECK = "alarm_current_apply_expense_check"
    const val KEY_CURRENT_VIBRATION_ENABLED = "alarm_current_vibration_enabled"
    const val KEY_LAST_HANDLED_TRIGGER = "alarm_last_handled_trigger"
    const val KEY_LAST_HANDLED_ACTION = "alarm_last_handled_action"

    // Metadata describing what was last handed to AlarmManager.
    const val KEY_SCHEDULE_TRIGGER_AT = "schedule_trigger_at"
    const val KEY_SCHEDULE_EXACT = "schedule_exact"
    const val KEY_SCHEDULE_MODE = "schedule_mode"
    const val KEY_SCHEDULE_UID = "schedule_uid"
    const val KEY_SCHEDULE_SET_AT = "schedule_set_at"

    // Rolling diagnostic log that survives process death and is readable from
    // the app (see getAlarmDiagnostics in MainActivity) and logcat.
    const val KEY_DIAGNOSTIC_LOG = "alarm_diagnostic_log"
    const val MAX_DIAGNOSTIC_ENTRIES = 150

    // Pending snooze state, persisted so it can be restored after a reboot.
    const val KEY_SNOOZE_TRIGGER = "snooze_trigger_at"
    const val KEY_SNOOZE_UID = "snooze_uid"
    const val KEY_SNOOZE_SOUND_TYPE = "snooze_sound_type"
    const val KEY_SNOOZE_SOUND_URI = "snooze_sound_uri"
    const val KEY_SNOOZE_SOUND_NAME = "snooze_sound_name"
    const val KEY_SNOOZE_VIBRATION = "snooze_vibration_enabled"
    const val KEY_SNOOZE_MINUTES = "snooze_minutes_value"

    fun prefs(context: Context): SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    fun todayKey(): String {
        val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        formatter.timeZone = TimeZone.getDefault()
        return formatter.format(Date())
    }

    fun formatLocalTime(millis: Long): String {
        if (millis <= 0L) return "-"
        val formatter = SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS z", Locale.US)
        formatter.timeZone = TimeZone.getDefault()
        return formatter.format(Date(millis))
    }

    /**
     * Writes a structured diagnostic line to logcat (tag: RupeeLensAlarm) and
     * to a rolling native log that is independent of the Flutter engine.
     */
    @Synchronized
    fun log(context: Context, message: String) {
        Log.i(LOG_TAG, message)
        try {
            val prefs = prefs(context)
            val stamp = SimpleDateFormat("MM-dd HH:mm:ss.SSS", Locale.US).format(Date())
            val existing = prefs.getString(KEY_DIAGNOSTIC_LOG, "") ?: ""
            val lines = buildList {
                if (existing.isNotBlank()) {
                    addAll(existing.split('\n').filter { it.isNotBlank() })
                }
                add("$stamp $message")
            }
            val trimmed = if (lines.size > MAX_DIAGNOSTIC_ENTRIES) {
                lines.takeLast(MAX_DIAGNOSTIC_ENTRIES)
            } else {
                lines
            }
            prefs.edit().putString(KEY_DIAGNOSTIC_LOG, trimmed.joinToString("\n")).apply()
        } catch (_: Exception) {
            // Logging must never crash the alarm flow.
        }
    }

    fun getDiagnosticLog(context: Context): String =
        prefs(context).getString(KEY_DIAGNOSTIC_LOG, "") ?: ""

    fun clearDiagnosticLog(context: Context) {
        prefs(context).edit().remove(KEY_DIAGNOSTIC_LOG).apply()
    }

    private fun uidSuffix(uid: String?): String =
        if (uid.isNullOrBlank() || uid == "guest") "guest" else uid

    fun isEnabled(context: Context, uid: String? = getActiveUid(context)): Boolean =
        prefs(context).getBoolean("enabled_${uidSuffix(uid)}", false)

    fun setEnabled(context: Context, uid: String?, enabled: Boolean): Boolean =
        prefs(context).edit()
            .putBoolean("enabled_${uidSuffix(uid)}", enabled)
            .commit()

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

    fun getRepeatMode(context: Context, uid: String? = getActiveUid(context)): String =
        prefs(context).getString("repeat_mode_${uidSuffix(uid)}", REPEAT_DAILY) ?: REPEAT_DAILY

    fun getOnceAtMillis(context: Context, uid: String? = getActiveUid(context)): Long =
        prefs(context).getLong("once_at_millis_${uidSuffix(uid)}", 0L)

    fun isVibrationEnabled(context: Context, uid: String? = getActiveUid(context)): Boolean =
        prefs(context).getBoolean("vibration_enabled_${uidSuffix(uid)}", true)

    fun getActiveUid(context: Context): String? =
        prefs(context).getString(KEY_ACTIVE_UID, null)?.takeIf { it.isNotBlank() }

    fun setActiveUid(context: Context, uid: String?) {
        prefs(context).edit().apply {
            if (uid.isNullOrBlank()) {
                remove(KEY_ACTIVE_UID)
            } else {
                putString(KEY_ACTIVE_UID, uid)
            }
            commit()
        }
    }

    /**
     * Persists the alarm configuration synchronously (commit) so a process kill
     * right after saving cannot lose the config while AlarmManager already holds
     * the schedule. Returns false if the write did not reach disk.
     */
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
        repeatMode: String,
        onceAtMillis: Long,
        vibrationEnabled: Boolean,
    ): Boolean {
        val suffix = uidSuffix(uid)
        return prefs(context).edit().apply {
            // Keep the native active user in sync with the saved settings. This
            // also lets the guest (signed-out) profile own an alarm keyed "guest".
            putString(KEY_ACTIVE_UID, suffix)
            putBoolean("enabled_$suffix", enabled)
            putInt("hour_$suffix", hour)
            putInt("minute_$suffix", minute)
            putString("sound_type_$suffix", soundType)
            putString("sound_uri_$suffix", soundUri)
            putString("sound_name_$suffix", soundName)
            putInt("snooze_minutes_$suffix", snoozeMinutes)
            putString("repeat_mode_$suffix", repeatMode)
            putLong("once_at_millis_$suffix", onceAtMillis)
            putBoolean("vibration_enabled_$suffix", vibrationEnabled)
        }.commit()
    }

    fun saveExpenseDates(context: Context, uid: String?, dates: Set<String>): Boolean {
        val suffix = uidSuffix(uid)
        return prefs(context).edit()
            .putStringSet("expense_dates_$suffix", HashSet(dates))
            .commit()
    }

    fun getExpenseDates(context: Context, uid: String? = getActiveUid(context)): Set<String> =
        prefs(context).getStringSet("expense_dates_${uidSuffix(uid)}", emptySet()) ?: emptySet()

    fun hasExpenseToday(context: Context, uid: String? = getActiveUid(context)): Boolean =
        getExpenseDates(context, uid).contains(todayKey())

    fun saveScheduleMeta(
        context: Context,
        triggerAtMillis: Long,
        exact: Boolean,
        mode: String,
        uid: String,
    ): Boolean = prefs(context).edit()
        .putLong(KEY_SCHEDULE_TRIGGER_AT, triggerAtMillis)
        .putBoolean(KEY_SCHEDULE_EXACT, exact)
        .putString(KEY_SCHEDULE_MODE, mode)
        .putString(KEY_SCHEDULE_UID, uid)
        .putLong(KEY_SCHEDULE_SET_AT, System.currentTimeMillis())
        .commit()

    fun clearScheduleMeta(context: Context) {
        prefs(context).edit()
            .remove(KEY_SCHEDULE_TRIGGER_AT)
            .remove(KEY_SCHEDULE_EXACT)
            .remove(KEY_SCHEDULE_MODE)
            .remove(KEY_SCHEDULE_UID)
            .remove(KEY_SCHEDULE_SET_AT)
            .apply()
    }

    fun getScheduledTriggerAt(context: Context): Long =
        prefs(context).getLong(KEY_SCHEDULE_TRIGGER_AT, 0L)

    fun isScheduledExact(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SCHEDULE_EXACT, false)

    fun getScheduleMode(context: Context): String =
        prefs(context).getString(KEY_SCHEDULE_MODE, "") ?: ""

    fun getScheduledUid(context: Context): String =
        prefs(context).getString(KEY_SCHEDULE_UID, "") ?: ""

    fun getScheduledSetAt(context: Context): Long =
        prefs(context).getLong(KEY_SCHEDULE_SET_AT, 0L)

    fun saveSnoozeState(
        context: Context,
        triggerAtMillis: Long,
        uid: String?,
        soundType: String,
        soundUri: String,
        soundName: String,
        vibrationEnabled: Boolean,
        minutes: Int,
    ): Boolean = prefs(context).edit().apply {
        putLong(KEY_SNOOZE_TRIGGER, triggerAtMillis)
        putString(KEY_SNOOZE_UID, uid ?: "")
        putString(KEY_SNOOZE_SOUND_TYPE, soundType)
        putString(KEY_SNOOZE_SOUND_URI, soundUri)
        putString(KEY_SNOOZE_SOUND_NAME, soundName)
        putBoolean(KEY_SNOOZE_VIBRATION, vibrationEnabled)
        putInt(KEY_SNOOZE_MINUTES, minutes)
    }.commit()

    fun clearSnoozeState(context: Context) {
        prefs(context).edit().apply {
            remove(KEY_SNOOZE_TRIGGER)
            remove(KEY_SNOOZE_UID)
            remove(KEY_SNOOZE_SOUND_TYPE)
            remove(KEY_SNOOZE_SOUND_URI)
            remove(KEY_SNOOZE_SOUND_NAME)
            remove(KEY_SNOOZE_VIBRATION)
            remove(KEY_SNOOZE_MINUTES)
            apply()
        }
    }

    fun getSnoozeTriggerAt(context: Context): Long =
        prefs(context).getLong(KEY_SNOOZE_TRIGGER, 0L)

    fun getSnoozeUid(context: Context): String =
        prefs(context).getString(KEY_SNOOZE_UID, "") ?: ""

    fun getSnoozeSoundType(context: Context): String =
        prefs(context).getString(KEY_SNOOZE_SOUND_TYPE, "default") ?: "default"

    fun getSnoozeSoundUri(context: Context): String =
        prefs(context).getString(KEY_SNOOZE_SOUND_URI, "") ?: ""

    fun getSnoozeSoundName(context: Context): String =
        prefs(context).getString(KEY_SNOOZE_SOUND_NAME, "Default Alarm") ?: "Default Alarm"

    fun isSnoozeVibrationEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_SNOOZE_VIBRATION, true)

    fun getSnoozeStoredMinutes(context: Context): Int =
        prefs(context).getInt(KEY_SNOOZE_MINUTES, 10)

    fun setPlayingState(
        context: Context,
        playing: Boolean,
        soundName: String = "",
        usedFallback: Boolean = false,
        isSnooze: Boolean = false,
        isOneTime: Boolean = false,
        applyExpenseCheck: Boolean = false,
        triggerTimeMillis: Long = 0L,
        snoozeMinutes: Int = 10,
        vibrationEnabled: Boolean = true,
    ) {
        prefs(context).edit().apply {
            putBoolean(KEY_IS_PLAYING, playing)
            putString(KEY_CURRENT_SOUND_NAME, soundName)
            putBoolean(KEY_CURRENT_SOUND_FALLBACK, usedFallback)
            putBoolean(KEY_CURRENT_IS_SNOOZE, isSnooze)
            putBoolean(KEY_CURRENT_IS_ONE_TIME, isOneTime)
            putBoolean(KEY_CURRENT_APPLY_EXPENSE_CHECK, applyExpenseCheck)
            putLong(KEY_CURRENT_TRIGGER_TIME, triggerTimeMillis)
            putInt(KEY_CURRENT_SNOOZE_MINUTES, snoozeMinutes)
            putBoolean(KEY_CURRENT_VIBRATION_ENABLED, vibrationEnabled)
            apply()
        }
    }

    fun markOccurrenceHandled(context: Context, triggerTimeMillis: Long, handledAs: String) {
        prefs(context).edit().apply {
            putLong(KEY_LAST_HANDLED_TRIGGER, triggerTimeMillis)
            putString(KEY_LAST_HANDLED_ACTION, handledAs)
            apply()
        }
    }

    fun isPlaying(context: Context): Boolean =
        prefs(context).getBoolean(KEY_IS_PLAYING, false)
}
