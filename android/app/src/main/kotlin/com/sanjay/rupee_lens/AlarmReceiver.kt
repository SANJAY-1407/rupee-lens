package com.sanjay.rupee_lens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val uidExtra = intent.getStringExtra(AlarmPrefs.EXTRA_USER_ID)
        val triggerExtra = intent.getLongExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, 0L)
        AlarmPrefs.log(
            context,
            "RECEIVER action=$action uidExtra=${uidExtra ?: "-"} triggerExtra=$triggerExtra" +
                "(${AlarmPrefs.formatLocalTime(triggerExtra)}) isPlaying=${AlarmPrefs.isPlaying(context)}",
        )

        when (action) {
            AlarmPrefs.ACTION_DAILY_ALARM -> handleDailyAlarm(context, intent)
            AlarmPrefs.ACTION_SNOOZE_ALARM -> handleSnoozeAlarm(context, intent)
            AlarmPrefs.ACTION_DISMISS_ALARM -> {
                AlarmPrefs.log(context, "RECEIVER_DISMISS_ACTION")
                AlarmScheduler.cancelSnoozeAlarm(context)
                AlarmPrefs.clearSnoozeState(context)
                val stopIntent = Intent(context, AlarmForegroundService::class.java).apply {
                    this.action = AlarmPrefs.ACTION_STOP_SERVICE
                }
                context.stopService(stopIntent)
                AlarmPrefs.setPlayingState(context, playing = false)
                AlarmPrefs.markOccurrenceHandled(
                    context,
                    AlarmPrefs.getScheduledTriggerAt(context),
                    AlarmPrefs.HANDLED_DISMISSED,
                )
                try {
                    NotificationManagerCompat.from(context)
                        .cancel(AlarmPrefs.FALLBACK_NOTIFICATION_ID)
                } catch (_: Exception) {
                }
            }
        }
    }

    /**
     * Resolves the account that owns this alarm. Returns null when the broadcast
     * targets a different account than the active one (account safety).
     */
    private fun resolveTargetUid(
        context: Context,
        intent: Intent,
        event: String,
    ): String? {
        val activeUid = AlarmPrefs.getActiveUid(context)
        val targetUid = intent.getStringExtra(AlarmPrefs.EXTRA_USER_ID)?.takeIf { it.isNotBlank() }

        if (targetUid != null && activeUid != null && targetUid != activeUid) {
            AlarmPrefs.log(
                context,
                "$event DROPPED_ACCOUNT_MISMATCH target=$targetUid active=$activeUid",
            )
            return null
        }

        val uid = targetUid ?: activeUid
        if (uid == null) {
            AlarmPrefs.log(context, "$event DROPPED_NO_ACTIVE_UID")
            return null
        }

        if (activeUid == null) {
            // Self-heal if the active-user marker was lost while the alarm stayed
            // registered; the alarm is only fired if that UID's config is enabled.
            AlarmPrefs.setActiveUid(context, uid)
            AlarmPrefs.log(context, "$event RESTORED_ACTIVE_UID uid=$uid")
        }
        return uid
    }

    private fun handleDailyAlarm(context: Context, intent: Intent) {
        val uid = resolveTargetUid(context, intent, "DAILY") ?: return
        val now = System.currentTimeMillis()
        val enabled = AlarmPrefs.isEnabled(context, uid)
        val repeatMode = AlarmPrefs.getRepeatMode(context, uid)
        val expenseDates = AlarmPrefs.getExpenseDates(context, uid)
        val today = AlarmPrefs.todayKey()
        AlarmPrefs.log(
            context,
            "DAILY_DECISION uid=$uid enabled=$enabled repeat=$repeatMode today=$today " +
                "expenseDates=${expenseDates.size} hasExpenseToday=${expenseDates.contains(today)} " +
                "now=$now(${AlarmPrefs.formatLocalTime(now)})",
        )

        if (!enabled) {
            AlarmPrefs.log(context, "DAILY_DROPPED_DISABLED uid=$uid")
            return
        }

        val isOneTime = repeatMode == AlarmPrefs.REPEAT_ONCE
        val triggerTimeMillis = intent.getLongExtra(
            AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS,
            now,
        )

        if (isOneTime) {
            // One-time alarm: mark completed before ringing so it can never re-fire
            // or reschedule itself. It ignores the expense condition.
            AlarmPrefs.setEnabled(context, uid, false)
            AlarmScheduler.cancelDailyAlarm(context)
            AlarmPrefs.log(context, "ONE_TIME_CONSUMED uid=$uid trigger=$triggerTimeMillis")
        } else {
            // Daily alarm: always reschedule the next future occurrence immediately
            // so the daily chain never breaks, even if today's alarm is skipped.
            // forceTomorrow=true guarantees we never re-schedule the occurrence that
            // is being handled right now (even if delivery is a few ms early).
            val next = AlarmScheduler.scheduleNextAlarm(
                context = context,
                uid = uid,
                forceTomorrow = true,
            )
            AlarmPrefs.log(
                context,
                "DAILY_RESCHEDULED uid=$uid scheduled=${next.scheduled} exact=${next.exact} " +
                    "next=${next.triggerAtMillis}(${AlarmPrefs.formatLocalTime(next.triggerAtMillis)})",
            )

            // RupeeLens expense condition (daily reminder only):
            // skip today's alarm if the active user already logged an expense today.
            if (AlarmPrefs.hasExpenseToday(context, uid)) {
                AlarmPrefs.markOccurrenceHandled(
                    context,
                    triggerTimeMillis,
                    AlarmPrefs.HANDLED_SKIPPED_EXPENSE,
                )
                AlarmPrefs.log(
                    context,
                    "DAILY_SKIPPED_TODAY_EXPENSE uid=$uid today=$today " +
                        "next=${next.triggerAtMillis}(${AlarmPrefs.formatLocalTime(next.triggerAtMillis)})",
                )
                // Let a foreground UI refresh its "next alarm" summary immediately;
                // native rescheduling changed the schedule without ringing the service.
                try {
                    val finishedIntent = Intent(AlarmPrefs.ACTION_ALARM_FINISHED).apply {
                        setPackage(context.packageName)
                    }
                    context.sendBroadcast(finishedIntent)
                    AlarmPrefs.log(context, "ALARM_FINISHED_BROADCAST_SENT reason=skipped_expense")
                } catch (_: Exception) {
                }
                return
            }
        }

        startAlarmService(
            context = context,
            uid = uid,
            soundType = AlarmPrefs.getSoundType(context, uid),
            soundUri = AlarmPrefs.getSoundUri(context, uid),
            soundName = AlarmPrefs.getSoundName(context, uid),
            snoozeMinutes = AlarmPrefs.getSnoozeMinutes(context, uid),
            vibrationEnabled = AlarmPrefs.isVibrationEnabled(context, uid),
            isSnooze = false,
            isOneTime = isOneTime,
            applyExpenseCheck = !isOneTime,
            triggerTimeMillis = triggerTimeMillis,
        )
    }

    private fun handleSnoozeAlarm(context: Context, intent: Intent) {
        val uid = resolveTargetUid(context, intent, "SNOOZE") ?: return

        // The snooze occurrence has fired; clear persisted snooze state.
        AlarmPrefs.clearSnoozeState(context)

        val soundType = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_TYPE)
            ?: AlarmPrefs.getSoundType(context, uid)
        val soundUri = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_URI)
            ?: AlarmPrefs.getSoundUri(context, uid)
        val soundName = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_NAME)
            ?: AlarmPrefs.getSoundName(context, uid)
        val snoozeMinutes = intent.getIntExtra(
            AlarmPrefs.EXTRA_SNOOZE_MINUTES,
            AlarmPrefs.getSnoozeMinutes(context, uid),
        )
        val vibrationEnabled = intent.getBooleanExtra(
            AlarmPrefs.EXTRA_VIBRATION_ENABLED,
            AlarmPrefs.isVibrationEnabled(context, uid),
        )
        val triggerTimeMillis = intent.getLongExtra(
            AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS,
            System.currentTimeMillis(),
        )

        AlarmPrefs.log(
            context,
            "SNOOZE_DECISION uid=$uid soundType=$soundType soundName=$soundName " +
                "trigger=$triggerTimeMillis(${AlarmPrefs.formatLocalTime(triggerTimeMillis)})",
        )

        // Snoozed alarms always ring (the user explicitly asked to be reminded again)
        // and never re-trigger the daily expense skip.
        startAlarmService(
            context = context,
            uid = uid,
            soundType = soundType,
            soundUri = soundUri,
            soundName = soundName,
            snoozeMinutes = snoozeMinutes,
            vibrationEnabled = vibrationEnabled,
            isSnooze = true,
            isOneTime = false,
            applyExpenseCheck = false,
            triggerTimeMillis = triggerTimeMillis,
        )
    }

    private fun startAlarmService(
        context: Context,
        uid: String,
        soundType: String,
        soundUri: String,
        soundName: String,
        snoozeMinutes: Int,
        vibrationEnabled: Boolean,
        isSnooze: Boolean,
        isOneTime: Boolean,
        applyExpenseCheck: Boolean,
        triggerTimeMillis: Long,
    ) {
        val serviceIntent = Intent(context, AlarmForegroundService::class.java).apply {
            putExtra(AlarmPrefs.EXTRA_USER_ID, uid)
            putExtra(AlarmPrefs.EXTRA_SOUND_TYPE, soundType)
            putExtra(AlarmPrefs.EXTRA_SOUND_URI, soundUri)
            putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
            putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
            putExtra(AlarmPrefs.EXTRA_VIBRATION_ENABLED, vibrationEnabled)
            putExtra(AlarmPrefs.EXTRA_IS_SNOOZE, isSnooze)
            putExtra(AlarmPrefs.EXTRA_IS_ONE_TIME, isOneTime)
            putExtra(AlarmPrefs.EXTRA_APPLY_EXPENSE_CHECK, applyExpenseCheck)
            putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, triggerTimeMillis)
        }

        AlarmPrefs.log(
            context,
            "FGS_START_REQUEST uid=$uid soundType=$soundType soundName=$soundName " +
                "isSnooze=$isSnooze isOneTime=$isOneTime applyExpenseCheck=$applyExpenseCheck " +
                "vibration=$vibrationEnabled soundUri=$soundUri",
        )

        try {
            ContextCompat.startForegroundService(context, serviceIntent)
            AlarmPrefs.log(context, "FGS_START_REQUEST_ACCEPTED")
        } catch (e: Exception) {
            // Background foreground-service start can be blocked (for example when the
            // alarm is delivered as an inexact alarm without exact-alarm exemption).
            // Fall back to a high-priority full-screen notification so the user is still
            // alerted instead of silently dropping the alarm.
            Log.e(AlarmPrefs.LOG_TAG, "Unable to start alarm foreground service", e)
            AlarmPrefs.log(
                context,
                "FGS_START_BLOCKED ${e.javaClass.simpleName}: ${e.message}",
            )
            AlarmFallbackNotifier.show(
                context = context,
                uid = uid,
                soundName = soundName,
                snoozeMinutes = snoozeMinutes,
                vibrationEnabled = vibrationEnabled,
                isSnooze = isSnooze,
                isOneTime = isOneTime,
                applyExpenseCheck = applyExpenseCheck,
                triggerTimeMillis = triggerTimeMillis,
            )
        }
    }
}
