package com.sanjay.rupee_lens

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * High-priority full-screen notification used only when Android blocks the
 * foreground service from starting in the background (for example, an inexact
 * alarm delivered while the app is backgrounded without exact-alarm permission).
 */
object AlarmFallbackNotifier {

    fun show(
        context: Context,
        uid: String,
        soundName: String,
        snoozeMinutes: Int,
        vibrationEnabled: Boolean,
        isSnooze: Boolean,
        isOneTime: Boolean,
        applyExpenseCheck: Boolean,
        triggerTimeMillis: Long,
    ): Boolean {
        return try {
            val notificationManager =
                context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                if (notificationManager.getNotificationChannel(AlarmPrefs.FALLBACK_CHANNEL_ID) == null) {
                    val alarmUri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                        ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                    val attributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                    val channel = NotificationChannel(
                        AlarmPrefs.FALLBACK_CHANNEL_ID,
                        "RupeeLens Alarm Alert",
                        NotificationManager.IMPORTANCE_HIGH,
                    ).apply {
                        description = "Full-screen alarm alert used when the alarm service cannot start in the background"
                        lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                        if (alarmUri != null) {
                            setSound(alarmUri, attributes)
                        }
                        enableVibration(vibrationEnabled)
                    }
                    notificationManager.createNotificationChannel(channel)
                }
            }

            val launchIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP
                putExtra(AlarmPrefs.EXTRA_LAUNCH_ALARM, true)
                putExtra(AlarmPrefs.EXTRA_USER_ID, uid)
                putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
                putExtra(AlarmPrefs.EXTRA_USED_FALLBACK, false)
                putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
                putExtra(AlarmPrefs.EXTRA_VIBRATION_ENABLED, vibrationEnabled)
                putExtra(AlarmPrefs.EXTRA_IS_SNOOZE, isSnooze)
                putExtra(AlarmPrefs.EXTRA_IS_ONE_TIME, isOneTime)
                putExtra(AlarmPrefs.EXTRA_APPLY_EXPENSE_CHECK, applyExpenseCheck)
                putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, triggerTimeMillis)
            }
            val launchPendingIntent = PendingIntent.getActivity(
                context,
                AlarmPrefs.FULL_SCREEN_REQUEST_CODE,
                launchIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val dismissIntent = Intent(context, AlarmReceiver::class.java).apply {
                action = AlarmPrefs.ACTION_DISMISS_ALARM
                putExtra(AlarmPrefs.EXTRA_USER_ID, uid)
            }
            val dismissPendingIntent = PendingIntent.getBroadcast(
                context,
                AlarmPrefs.DISMISS_NOTIFICATION_REQUEST_CODE,
                dismissIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )

            val title = when {
                isSnooze -> "RupeeLens Alarm (Snoozed)"
                isOneTime -> "RupeeLens One-time Alarm"
                else -> "Daily Expense Alarm"
            }
            val body = if (applyExpenseCheck) {
                "You haven't added today's expense yet!"
            } else {
                "Your alarm is ringing. Tap to open RupeeLens."
            }

            val notification = NotificationCompat.Builder(context, AlarmPrefs.FALLBACK_CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_stat_alarm)
                .setContentTitle(title)
                .setContentText(body)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setCategory(NotificationCompat.CATEGORY_ALARM)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setAutoCancel(true)
                .setContentIntent(launchPendingIntent)
                .setFullScreenIntent(launchPendingIntent, true)
                .addAction(0, "Dismiss", dismissPendingIntent)
                .build()

            notificationManager.notify(AlarmPrefs.FALLBACK_NOTIFICATION_ID, notification)

            val notificationsEnabled =
                NotificationManagerCompat.from(context).areNotificationsEnabled()
            val fullScreenAllowed = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                notificationManager.canUseFullScreenIntent()
            } else {
                true
            }
            AlarmPrefs.log(
                context,
                "FALLBACK_NOTIFICATION_POSTED notificationsEnabled=$notificationsEnabled " +
                    "fullScreenAllowed=$fullScreenAllowed channelSound=defaultAlarm",
            )
            true
        } catch (e: Exception) {
            Log.e(AlarmPrefs.LOG_TAG, "Unable to show fallback alarm notification", e)
            AlarmPrefs.log(
                context,
                "FALLBACK_NOTIFICATION_FAILED ${e.javaClass.simpleName}: ${e.message}",
            )
            false
        }
    }
}
