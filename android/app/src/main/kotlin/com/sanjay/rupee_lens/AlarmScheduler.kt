package com.sanjay.rupee_lens

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import java.util.Calendar

object AlarmScheduler {

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return alarmManager.canScheduleExactAlarms()
    }

    fun scheduleDailyAlarm(
        context: Context,
        hour: Int,
        minute: Int,
        uid: String?,
        forceTomorrow: Boolean = false,
    ): Long {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        // Cancel existing daily alarm first to avoid duplicates
        cancelDailyAlarm(context)

        val now = Calendar.getInstance()
        val calendar = Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (forceTomorrow || !after(now)) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }

        val triggerAtMillis = calendar.timeInMillis

        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmPrefs.ACTION_DAILY_ALARM
            putExtra(AlarmPrefs.EXTRA_USER_ID, uid ?: "")
            putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, triggerAtMillis)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            AlarmPrefs.DAILY_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        scheduleAlarmCompat(context, alarmManager, triggerAtMillis, pendingIntent)
        return triggerAtMillis
    }

    fun scheduleSnoozeAlarm(
        context: Context,
        minutes: Int,
        uid: String?,
        soundType: String,
        soundUri: String,
        soundName: String,
    ): Long {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

        // Cancel any previous snooze alarm to prevent duplicates
        cancelSnoozeAlarm(context)

        val safeMinutes = if (minutes > 0) minutes else 10
        val triggerAtMillis = System.currentTimeMillis() + (safeMinutes * 60_000L)

        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmPrefs.ACTION_SNOOZE_ALARM
            putExtra(AlarmPrefs.EXTRA_USER_ID, uid ?: "")
            putExtra(AlarmPrefs.EXTRA_IS_SNOOZE, true)
            putExtra(AlarmPrefs.EXTRA_SOUND_TYPE, soundType)
            putExtra(AlarmPrefs.EXTRA_SOUND_URI, soundUri)
            putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
            putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, safeMinutes)
            putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, triggerAtMillis)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            AlarmPrefs.SNOOZE_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        scheduleAlarmCompat(context, alarmManager, triggerAtMillis, pendingIntent)
        return triggerAtMillis
    }

    private fun scheduleAlarmCompat(
        context: Context,
        alarmManager: AlarmManager,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent,
    ) {
        val showIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val showPendingIntent = PendingIntent.getActivity(
            context,
            AlarmPrefs.FULL_SCREEN_REQUEST_CODE,
            showIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        try {
            if (canScheduleExactAlarms(context)) {
                val alarmClockInfo = AlarmManager.AlarmClockInfo(triggerAtMillis, showPendingIntent)
                alarmManager.setAlarmClock(alarmClockInfo, pendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent,
                )
            }
        } catch (_: SecurityException) {
            alarmManager.setAndAllowWhileIdle(
                AlarmManager.RTC_WAKEUP,
                triggerAtMillis,
                pendingIntent,
            )
        }
    }

    fun cancelDailyAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmPrefs.ACTION_DAILY_ALARM
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            AlarmPrefs.DAILY_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    fun cancelSnoozeAlarm(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmPrefs.ACTION_SNOOZE_ALARM
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            AlarmPrefs.SNOOZE_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        if (pendingIntent != null) {
            alarmManager.cancel(pendingIntent)
            pendingIntent.cancel()
        }
    }

    fun cancelAllAlarms(context: Context) {
        cancelDailyAlarm(context)
        cancelSnoozeAlarm(context)
    }

    fun rescheduleIfEnabled(context: Context) {
        val uid = AlarmPrefs.getActiveUid(context) ?: return
        if (AlarmPrefs.isEnabled(context, uid)) {
            val hour = AlarmPrefs.getHour(context, uid)
            val minute = AlarmPrefs.getMinute(context, uid)
            scheduleDailyAlarm(context, hour, minute, uid, forceTomorrow = false)
        }
    }
}
