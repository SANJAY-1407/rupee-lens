package com.sanjay.rupee_lens

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import java.util.Calendar
import java.util.TimeZone

data class AlarmScheduleResult(
    val scheduled: Boolean,
    val exact: Boolean,
    val triggerAtMillis: Long,
    val verified: Boolean = false,
    val mode: String = "none",
)

object AlarmScheduler {

    private data class ScheduleOutcome(
        val success: Boolean,
        val exact: Boolean,
        val mode: String,
    )

    fun canScheduleExactAlarms(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        return alarmManager.canScheduleExactAlarms()
    }

    fun isDailyAlarmRegistered(context: Context): Boolean {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmPrefs.ACTION_DAILY_ALARM
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            AlarmPrefs.DAILY_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        return pendingIntent != null
    }

    fun isSnoozeAlarmRegistered(context: Context): Boolean {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmPrefs.ACTION_SNOOZE_ALARM
        }
        val pendingIntent = PendingIntent.getBroadcast(
            context,
            AlarmPrefs.SNOOZE_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE,
        )
        return pendingIntent != null
    }

    private fun computeNextDailyTrigger(hour: Int, minute: Int, forceTomorrow: Boolean): Long {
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
        return calendar.timeInMillis
    }

    /**
     * Schedules the next occurrence of the active user's configured alarm
     * (daily or one-time). Always cancels any previous daily/one-time schedule first.
     */
    fun scheduleNextAlarm(
        context: Context,
        uid: String,
        forceTomorrow: Boolean = false,
    ): AlarmScheduleResult {
        val ownerUid = if (uid.isBlank()) "guest" else uid
        val now = System.currentTimeMillis()
        val exactAllowed = canScheduleExactAlarms(context)
        val repeatMode = AlarmPrefs.getRepeatMode(context, ownerUid)
        val hour = AlarmPrefs.getHour(context, ownerUid)
        val minute = AlarmPrefs.getMinute(context, ownerUid)

        AlarmPrefs.log(
            context,
            "SCHEDULE_REQUEST uid=$ownerUid repeat=$repeatMode time=${"%02d:%02d".format(hour, minute)} " +
                "forceTomorrow=$forceTomorrow exactAllowed=$exactAllowed " +
                "tz=${TimeZone.getDefault().id} now=$now(${AlarmPrefs.formatLocalTime(now)})",
        )

        cancelDailyAlarm(context)
        // A reschedule replaces any previously stored metadata; a new one is
        // written only after AlarmManager confirms the schedule below.
        AlarmPrefs.clearScheduleMeta(context)

        val triggerAtMillis: Long
        if (repeatMode == AlarmPrefs.REPEAT_ONCE) {
            val onceAt = AlarmPrefs.getOnceAtMillis(context, ownerUid)
            if (onceAt <= now) {
                // A one-time alarm in the past can never fire again; disable it
                // so boot/time-change reschedules do not keep it pending.
                AlarmPrefs.setEnabled(context, ownerUid, false)
                AlarmPrefs.log(
                    context,
                    "SCHEDULE_FAILED_ONE_TIME_IN_PAST uid=$ownerUid onceAt=$onceAt now=$now",
                )
                return AlarmScheduleResult(
                    scheduled = false,
                    exact = exactAllowed,
                    triggerAtMillis = 0L,
                    verified = false,
                    mode = "one_time_past",
                )
            }
            triggerAtMillis = onceAt
        } else {
            triggerAtMillis = computeNextDailyTrigger(hour, minute, forceTomorrow)
        }

        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmPrefs.ACTION_DAILY_ALARM
            putExtra(AlarmPrefs.EXTRA_USER_ID, ownerUid)
            putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, triggerAtMillis)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            AlarmPrefs.DAILY_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val outcome = scheduleAlarmCompat(context, triggerAtMillis, pendingIntent)
        val pendingRegistered = isDailyAlarmRegistered(context)
        val verified = outcome.success && pendingRegistered

        if (verified) {
            AlarmPrefs.saveScheduleMeta(
                context = context,
                triggerAtMillis = triggerAtMillis,
                exact = outcome.exact,
                mode = outcome.mode,
                uid = ownerUid,
            )
            logAlarmManagerState(context, triggerAtMillis, outcome, pendingRegistered, verified)
        } else {
            AlarmPrefs.log(
                context,
                "SCHEDULE_FAILED uid=$ownerUid mode=${outcome.mode} pendingRegistered=$pendingRegistered",
            )
        }

        return AlarmScheduleResult(
            scheduled = verified,
            exact = outcome.exact,
            triggerAtMillis = triggerAtMillis,
            verified = verified,
            mode = outcome.mode,
        )
    }

    /**
     * Used by app-start/account sync. If an equivalent and still-valid alarm is
     * already registered with AlarmManager it is preserved (so opening the app at
     * the alarm minute never cancels an imminent occurrence). Otherwise the alarm
     * is rescheduled (for example after a force-stop, config change, timezone
     * change or exact-alarm permission change).
     */
    fun ensureScheduled(context: Context, uid: String): AlarmScheduleResult {
        val ownerUid = if (uid.isBlank()) "guest" else uid
        val exactAllowed = canScheduleExactAlarms(context)
        val now = System.currentTimeMillis()

        if (!AlarmPrefs.isEnabled(context, ownerUid)) {
            val hadPending = isDailyAlarmRegistered(context)
            if (hadPending) cancelDailyAlarm(context)
            AlarmPrefs.log(
                context,
                "ENSURE_DISABLED uid=$ownerUid cancelledStale=$hadPending",
            )
            return AlarmScheduleResult(
                scheduled = false,
                exact = exactAllowed,
                triggerAtMillis = 0L,
                verified = false,
                mode = "disabled",
            )
        }

        val repeatMode = AlarmPrefs.getRepeatMode(context, ownerUid)
        if (repeatMode == AlarmPrefs.REPEAT_ONCE) {
            AlarmPrefs.log(context, "ENSURE_ONE_TIME uid=$ownerUid -> scheduling next occurrence")
            return scheduleNextAlarm(context, ownerUid, forceTomorrow = false)
        }

        val hour = AlarmPrefs.getHour(context, ownerUid)
        val minute = AlarmPrefs.getMinute(context, ownerUid)
        val computedNext = computeNextDailyTrigger(hour, minute, forceTomorrow = false)
        val metaTrigger = AlarmPrefs.getScheduledTriggerAt(context)
        val metaUid = AlarmPrefs.getScheduledUid(context)
        val metaExact = AlarmPrefs.isScheduledExact(context)
        val metaMode = AlarmPrefs.getScheduleMode(context)
        val pendingRegistered = isDailyAlarmRegistered(context)

        val sameOwner = metaUid == ownerUid && pendingRegistered && metaTrigger > 0L

        // If the stored occurrence is already due (within delivery latency), leave
        // it for AlarmManager to deliver instead of pushing it to tomorrow.
        if (sameOwner && metaTrigger <= now) {
            AlarmPrefs.log(
                context,
                "ENSURE_KEEP_OVERDUE uid=$ownerUid scheduledAt=$metaTrigger" +
                    "(${AlarmPrefs.formatLocalTime(metaTrigger)}) now=$now exact=$metaExact mode=$metaMode",
            )
            return AlarmScheduleResult(
                scheduled = true,
                exact = metaExact,
                triggerAtMillis = metaTrigger,
                verified = true,
                mode = metaMode.ifBlank { "existing" },
            )
        }

        val matchesTime = sameOwner && metaTrigger == computedNext
        val modeStillValid = metaExact == exactAllowed
        if (matchesTime && modeStillValid) {
            AlarmPrefs.log(
                context,
                "ENSURE_PRESERVED uid=$ownerUid scheduledAt=$metaTrigger" +
                    "(${AlarmPrefs.formatLocalTime(metaTrigger)}) exact=$metaExact mode=$metaMode",
            )
            return AlarmScheduleResult(
                scheduled = true,
                exact = metaExact,
                triggerAtMillis = metaTrigger,
                verified = true,
                mode = metaMode.ifBlank { if (metaExact) "alarm_clock" else "inexact" },
            )
        }

        val reason = when {
            !pendingRegistered -> "pending_intent_missing"
            metaUid != ownerUid -> "owner_changed(meta=$metaUid,current=$ownerUid)"
            !modeStillValid -> "exact_mode_changed(metaExact=$metaExact,exactAllowed=$exactAllowed)"
            else -> "trigger_changed(meta=$metaTrigger,computed=$computedNext)"
        }
        AlarmPrefs.log(context, "ENSURE_RESCHEDULE uid=$ownerUid reason=$reason")
        return scheduleNextAlarm(context, ownerUid, forceTomorrow = false)
    }

    fun scheduleSnoozeAlarm(
        context: Context,
        minutes: Int,
        uid: String?,
        soundType: String,
        soundUri: String,
        soundName: String,
        vibrationEnabled: Boolean,
    ): AlarmScheduleResult {
        val safeMinutes = if (minutes > 0) minutes else 10
        val triggerAtMillis = System.currentTimeMillis() + (safeMinutes * 60_000L)

        AlarmPrefs.log(
            context,
            "SNOOZE_SCHEDULE_REQUEST uid=${uid ?: "guest"} minutes=$safeMinutes " +
                "trigger=$triggerAtMillis(${AlarmPrefs.formatLocalTime(triggerAtMillis)})",
        )

        AlarmPrefs.saveSnoozeState(
            context = context,
            triggerAtMillis = triggerAtMillis,
            uid = uid,
            soundType = soundType,
            soundUri = soundUri,
            soundName = soundName,
            vibrationEnabled = vibrationEnabled,
            minutes = safeMinutes,
        )

        return scheduleSnoozeAt(
            context = context,
            triggerAtMillis = triggerAtMillis,
            uid = uid,
            soundType = soundType,
            soundUri = soundUri,
            soundName = soundName,
            vibrationEnabled = vibrationEnabled,
            minutes = safeMinutes,
        )
    }

    private fun scheduleSnoozeAt(
        context: Context,
        triggerAtMillis: Long,
        uid: String?,
        soundType: String,
        soundUri: String,
        soundName: String,
        vibrationEnabled: Boolean,
        minutes: Int,
    ): AlarmScheduleResult {
        // Cancel any previous snooze alarm to prevent duplicates
        cancelSnoozeAlarm(context)
        val ownerUid = if (uid.isNullOrBlank()) "guest" else uid
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = AlarmPrefs.ACTION_SNOOZE_ALARM
            putExtra(AlarmPrefs.EXTRA_USER_ID, ownerUid)
            putExtra(AlarmPrefs.EXTRA_IS_SNOOZE, true)
            putExtra(AlarmPrefs.EXTRA_SOUND_TYPE, soundType)
            putExtra(AlarmPrefs.EXTRA_SOUND_URI, soundUri)
            putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
            putExtra(AlarmPrefs.EXTRA_VIBRATION_ENABLED, vibrationEnabled)
            putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, minutes)
            putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, triggerAtMillis)
        }

        val pendingIntent = PendingIntent.getBroadcast(
            context,
            AlarmPrefs.SNOOZE_ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val outcome = scheduleAlarmCompat(context, triggerAtMillis, pendingIntent)
        val pendingRegistered = isSnoozeAlarmRegistered(context)
        val verified = outcome.success && pendingRegistered
        logAlarmManagerState(context, triggerAtMillis, outcome, pendingRegistered, verified)
        if (!verified) {
            AlarmPrefs.log(
                context,
                "SNOOZE_SCHEDULE_FAILED uid=$ownerUid trigger=$triggerAtMillis mode=${outcome.mode}",
            )
        }
        return AlarmScheduleResult(
            scheduled = verified,
            exact = outcome.exact,
            triggerAtMillis = triggerAtMillis,
            verified = verified,
            mode = outcome.mode,
        )
    }

    private fun logAlarmManagerState(
        context: Context,
        triggerAtMillis: Long,
        outcome: ScheduleOutcome,
        pendingRegistered: Boolean,
        verified: Boolean,
    ) {
        val nextClock = try {
            val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                alarmManager.nextAlarmClock?.triggerTime ?: 0L
            } else {
                0L
            }
        } catch (_: Exception) {
            0L
        }
        val prefix = if (verified) "SCHEDULE_CONFIRMED" else "SCHEDULE_VERIFY_FAILED"
        AlarmPrefs.log(
            context,
            "$prefix trigger=$triggerAtMillis(${AlarmPrefs.formatLocalTime(triggerAtMillis)}) " +
                "exact=${outcome.exact} mode=${outcome.mode} success=${outcome.success} " +
                "pendingRegistered=$pendingRegistered nextAlarmClock=$nextClock",
        )
    }

    /**
     * Uses AlarmManager.setAlarmClock (exact, Doze-exempt, shows the system alarm icon)
     * when exact alarm permission is available. Otherwise falls back to an inexact
     * allow-while-idle alarm so the alarm still fires, and reports exact = false so the
     * UI can guide the user to grant exact alarm permission.
     */
    private fun scheduleAlarmCompat(
        context: Context,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent,
    ): ScheduleOutcome {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val showIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val showPendingIntent = PendingIntent.getActivity(
            context,
            AlarmPrefs.SHOW_ALARM_REQUEST_CODE,
            showIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        return try {
            if (canScheduleExactAlarms(context)) {
                val alarmClockInfo = AlarmManager.AlarmClockInfo(triggerAtMillis, showPendingIntent)
                alarmManager.setAlarmClock(alarmClockInfo, pendingIntent)
                ScheduleOutcome(success = true, exact = true, mode = "alarm_clock")
            } else {
                scheduleInexact(context, alarmManager, triggerAtMillis, pendingIntent)
            }
        } catch (e: SecurityException) {
            AlarmPrefs.log(
                context,
                "EXACT_SCHEDULE_SECURITY_EXCEPTION ${e.javaClass.simpleName}: ${e.message} -> inexact fallback",
            )
            scheduleInexact(context, alarmManager, triggerAtMillis, pendingIntent)
        } catch (e: Exception) {
            AlarmPrefs.log(
                context,
                "EXACT_SCHEDULE_EXCEPTION ${e.javaClass.simpleName}: ${e.message} -> inexact fallback",
            )
            scheduleInexact(context, alarmManager, triggerAtMillis, pendingIntent)
        }
    }

    private fun scheduleInexact(
        context: Context,
        alarmManager: AlarmManager,
        triggerAtMillis: Long,
        pendingIntent: PendingIntent,
    ): ScheduleOutcome {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmManager.setAndAllowWhileIdle(
                    AlarmManager.RTC_WAKEUP,
                    triggerAtMillis,
                    pendingIntent,
                )
                ScheduleOutcome(success = true, exact = false, mode = "inexact_allow_while_idle")
            } else {
                alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                ScheduleOutcome(success = true, exact = false, mode = "inexact_set")
            }
        } catch (e: Exception) {
            AlarmPrefs.log(
                context,
                "INEXACT_SCHEDULE_FAILED ${e.javaClass.simpleName}: ${e.message}",
            )
            try {
                // Last resort: plain set (may be delayed by Doze, but still fires).
                alarmManager.set(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                ScheduleOutcome(success = true, exact = false, mode = "inexact_plain_set")
            } catch (e2: Exception) {
                Log.e(AlarmPrefs.LOG_TAG, "Alarm schedule failed completely", e2)
                AlarmPrefs.log(
                    context,
                    "SCHEDULE_FAILED ${e2.javaClass.simpleName}: ${e2.message}",
                )
                ScheduleOutcome(success = false, exact = false, mode = "failed")
            }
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
            AlarmPrefs.log(context, "CANCELLED_DAILY_ALARM")
        }
        AlarmPrefs.clearScheduleMeta(context)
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
            AlarmPrefs.log(context, "CANCELLED_SNOOZE_ALARM")
        }
    }

    fun cancelAllAlarms(context: Context) {
        cancelDailyAlarm(context)
        cancelSnoozeAlarm(context)
        AlarmPrefs.clearSnoozeState(context)
    }

    /**
     * Called after boot, app update, time/timezone changes and exact-alarm permission
     * changes. Rebuilds the next alarm occurrence from persisted preferences.
     */
    fun rescheduleIfEnabled(context: Context) {
        val uid = AlarmPrefs.getActiveUid(context)
        if (uid.isNullOrBlank()) {
            AlarmPrefs.log(context, "RESCHEDULE_NO_ACTIVE_UID -> cancel daily alarm")
            cancelDailyAlarm(context)
            return
        }

        if (AlarmPrefs.isEnabled(context, uid)) {
            val result = scheduleNextAlarm(context, uid, forceTomorrow = false)
            AlarmPrefs.log(
                context,
                "RESCHEDULE_DONE uid=$uid scheduled=${result.scheduled} exact=${result.exact} " +
                    "trigger=${result.triggerAtMillis}(${AlarmPrefs.formatLocalTime(result.triggerAtMillis)})",
            )
        } else {
            cancelDailyAlarm(context)
            AlarmPrefs.log(context, "RESCHEDULE_DISABLED uid=$uid")
        }

        restorePendingSnooze(context, uid)
    }

    private fun restorePendingSnooze(context: Context, activeUid: String) {
        val triggerAt = AlarmPrefs.getSnoozeTriggerAt(context)
        if (triggerAt <= 0L) return

        val snoozeUid = AlarmPrefs.getSnoozeUid(context)
        if (triggerAt <= System.currentTimeMillis() || (snoozeUid.isNotBlank() && snoozeUid != activeUid)) {
            cancelSnoozeAlarm(context)
            AlarmPrefs.clearSnoozeState(context)
            return
        }

        scheduleSnoozeAt(
            context = context,
            triggerAtMillis = triggerAt,
            uid = snoozeUid.ifBlank { activeUid },
            soundType = AlarmPrefs.getSnoozeSoundType(context),
            soundUri = AlarmPrefs.getSnoozeSoundUri(context),
            soundName = AlarmPrefs.getSnoozeSoundName(context),
            vibrationEnabled = AlarmPrefs.isSnoozeVibrationEnabled(context),
            minutes = AlarmPrefs.getSnoozeStoredMinutes(context),
        )
    }
}
