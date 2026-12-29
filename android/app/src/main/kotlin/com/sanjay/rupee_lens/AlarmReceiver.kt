package com.sanjay.rupee_lens

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return

        when (action) {
            AlarmPrefs.ACTION_DAILY_ALARM -> {
                val activeUid = AlarmPrefs.getActiveUid(context)
                val targetUid = intent.getStringExtra(AlarmPrefs.EXTRA_USER_ID)?.takeIf { it.isNotBlank() }

                // Account safety: never fire an alarm scheduled for a different user
                if (activeUid == null || (targetUid != null && targetUid != activeUid)) {
                    return
                }

                if (!AlarmPrefs.isEnabled(context, activeUid)) {
                    return
                }

                // Always reschedule tomorrow's alarm immediately so daily recurrence never drops
                AlarmScheduler.scheduleDailyAlarm(
                    context = context,
                    hour = AlarmPrefs.getHour(context, activeUid),
                    minute = AlarmPrefs.getMinute(context, activeUid),
                    uid = activeUid,
                    forceTomorrow = true,
                )

                // Expense-based check: skip alarm if user already logged at least one expense today
                if (AlarmPrefs.hasExpenseToday(context, activeUid)) {
                    return
                }

                startAlarmService(
                    context = context,
                    uid = activeUid,
                    soundType = AlarmPrefs.getSoundType(context, activeUid),
                    soundUri = AlarmPrefs.getSoundUri(context, activeUid),
                    soundName = AlarmPrefs.getSoundName(context, activeUid),
                    snoozeMinutes = AlarmPrefs.getSnoozeMinutes(context, activeUid),
                    isTest = false,
                    isSnooze = false,
                )
            }

            AlarmPrefs.ACTION_SNOOZE_ALARM -> {
                val activeUid = AlarmPrefs.getActiveUid(context)
                val targetUid = intent.getStringExtra(AlarmPrefs.EXTRA_USER_ID)?.takeIf { it.isNotBlank() }

                if (activeUid == null || (targetUid != null && targetUid != activeUid)) {
                    return
                }

                // Even on snooze, if the user logged today's expense in the meantime, skip alarming
                if (AlarmPrefs.hasExpenseToday(context, activeUid)) {
                    return
                }

                val soundType = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_TYPE)
                    ?: AlarmPrefs.getSoundType(context, activeUid)
                val soundUri = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_URI)
                    ?: AlarmPrefs.getSoundUri(context, activeUid)
                val soundName = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_NAME)
                    ?: AlarmPrefs.getSoundName(context, activeUid)
                val snoozeMinutes = intent.getIntExtra(
                    AlarmPrefs.EXTRA_SNOOZE_MINUTES,
                    AlarmPrefs.getSnoozeMinutes(context, activeUid),
                )

                startAlarmService(
                    context = context,
                    uid = activeUid,
                    soundType = soundType,
                    soundUri = soundUri,
                    soundName = soundName,
                    snoozeMinutes = snoozeMinutes,
                    isTest = false,
                    isSnooze = true,
                )
            }

            AlarmPrefs.ACTION_DISMISS_ALARM -> {
                AlarmScheduler.cancelSnoozeAlarm(context)
                val stopIntent = Intent(context, AlarmForegroundService::class.java).apply {
                    this.action = AlarmPrefs.ACTION_STOP_SERVICE
                }
                context.stopService(stopIntent)
                AlarmPrefs.setPlayingState(context, playing = false)
            }
        }
    }

    private fun startAlarmService(
        context: Context,
        uid: String,
        soundType: String,
        soundUri: String,
        soundName: String,
        snoozeMinutes: Int,
        isTest: Boolean,
        isSnooze: Boolean,
    ) {
        val serviceIntent = Intent(context, AlarmForegroundService::class.java).apply {
            putExtra(AlarmPrefs.EXTRA_USER_ID, uid)
            putExtra(AlarmPrefs.EXTRA_SOUND_TYPE, soundType)
            putExtra(AlarmPrefs.EXTRA_SOUND_URI, soundUri)
            putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
            putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
            putExtra(AlarmPrefs.EXTRA_IS_TEST, isTest)
            putExtra(AlarmPrefs.EXTRA_IS_SNOOZE, isSnooze)
            putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, System.currentTimeMillis())
        }
        ContextCompat.startForegroundService(context, serviceIntent)
    }
}
