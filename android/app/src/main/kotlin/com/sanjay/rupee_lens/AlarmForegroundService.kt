package com.sanjay.rupee_lens

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import java.io.File

class AlarmForegroundService : Service() {

    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var isAlarmActive = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action

        if (action == AlarmPrefs.ACTION_STOP_SERVICE || action == AlarmPrefs.ACTION_DISMISS_ALARM) {
            stopAlarmAndSelf()
            return START_NOT_STICKY
        }

        if (action == AlarmPrefs.ACTION_SNOOZE_ALARM) {
            val uid = AlarmPrefs.getActiveUid(this)
            val minutes = intent.getIntExtra(
                AlarmPrefs.EXTRA_SNOOZE_MINUTES,
                AlarmPrefs.getSnoozeMinutes(this, uid),
            )
            AlarmScheduler.scheduleSnoozeAlarm(
                context = this,
                minutes = minutes,
                uid = uid,
                soundType = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_TYPE)
                    ?: AlarmPrefs.getSoundType(this, uid),
                soundUri = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_URI)
                    ?: AlarmPrefs.getSoundUri(this, uid),
                soundName = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_NAME)
                    ?: AlarmPrefs.getSoundName(this, uid),
            )
            stopAlarmAndSelf()
            return START_NOT_STICKY
        }

        val soundType = intent?.getStringExtra(AlarmPrefs.EXTRA_SOUND_TYPE)
            ?: AlarmPrefs.getSoundType(this)
        val soundUri = intent?.getStringExtra(AlarmPrefs.EXTRA_SOUND_URI)
            ?: AlarmPrefs.getSoundUri(this)
        val soundName = intent?.getStringExtra(AlarmPrefs.EXTRA_SOUND_NAME)
            ?: AlarmPrefs.getSoundName(this)
        val snoozeMinutes = intent?.getIntExtra(
            AlarmPrefs.EXTRA_SNOOZE_MINUTES,
            AlarmPrefs.getSnoozeMinutes(this),
        ) ?: 10
        val isTest = intent?.getBooleanExtra(AlarmPrefs.EXTRA_IS_TEST, false) ?: false
        val triggerTimeMillis = intent?.getLongExtra(
            AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS,
            System.currentTimeMillis(),
        ) ?: System.currentTimeMillis()

        // Ensure notification channel exists before calling startForeground
        createNotificationChannel()

        // Prevent duplicate playback if already ringing
        if (isAlarmActive && mediaPlayer?.isPlaying == true) {
            return START_NOT_STICKY
        }

        acquireWakeLock()

        val notification = buildAlarmNotification(
            soundType = soundType,
            soundUri = soundUri,
            soundName = soundName,
            snoozeMinutes = snoozeMinutes,
            isTest = isTest,
            triggerTimeMillis = triggerTimeMillis,
        )

        startForeground(AlarmPrefs.ALARM_NOTIFICATION_ID, notification)

        val usedFallback = startLoopingPlayback(soundType, soundUri)
        val displaySoundName = if (usedFallback) "Default Alarm (Fallback)" else soundName

        startVibration()
        isAlarmActive = true

        AlarmPrefs.setPlayingState(
            context = this,
            playing = true,
            soundName = displaySoundName,
            usedFallback = usedFallback,
            isTest = isTest,
            triggerTimeMillis = triggerTimeMillis,
            snoozeMinutes = snoozeMinutes,
        )

        // Try opening the full-screen alarm screen immediately (fullScreenIntent also handles lock screen)
        try {
            val fullScreenIntent = buildFullScreenLaunchIntent(
                soundName = displaySoundName,
                snoozeMinutes = snoozeMinutes,
                isTest = isTest,
                triggerTimeMillis = triggerTimeMillis,
            )
            startActivity(fullScreenIntent)
        } catch (_: Exception) {
            // Relies on full-screen intent notification when OS restricts background starts
        }

        return START_NOT_STICKY
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(AlarmPrefs.CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    AlarmPrefs.CHANNEL_ID,
                    "RupeeLens Daily Alarm",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Full-screen daily expense alarm notifications"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setBypassDnd(true)
                    // Silence the channel itself because AlarmForegroundService plays the looping audio
                    setSound(null, null)
                    enableVibration(true)
                }
                manager.createNotificationChannel(channel)
            }
        }
    }

    private fun buildFullScreenLaunchIntent(
        soundName: String,
        snoozeMinutes: Int,
        isTest: Boolean,
        triggerTimeMillis: Long,
    ): Intent = Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_SINGLE_TOP or
            Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(AlarmPrefs.EXTRA_LAUNCH_ALARM, true)
        putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
        putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
        putExtra(AlarmPrefs.EXTRA_IS_TEST, isTest)
        putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, triggerTimeMillis)
    }

    private fun buildAlarmNotification(
        soundType: String,
        soundUri: String,
        soundName: String,
        snoozeMinutes: Int,
        isTest: Boolean,
        triggerTimeMillis: Long,
    ): Notification {
        val fullScreenIntent = buildFullScreenLaunchIntent(
            soundName = soundName,
            snoozeMinutes = snoozeMinutes,
            isTest = isTest,
            triggerTimeMillis = triggerTimeMillis,
        )
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this,
            AlarmPrefs.FULL_SCREEN_REQUEST_CODE,
            fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val dismissIntent = Intent(this, AlarmForegroundService::class.java).apply {
            action = AlarmPrefs.ACTION_DISMISS_ALARM
        }
        val dismissPendingIntent = PendingIntent.getService(
            this,
            AlarmPrefs.DISMISS_ACTION_REQUEST_CODE,
            dismissIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val snoozeIntent = Intent(this, AlarmForegroundService::class.java).apply {
            action = AlarmPrefs.ACTION_SNOOZE_ALARM
            putExtra(AlarmPrefs.EXTRA_SOUND_TYPE, soundType)
            putExtra(AlarmPrefs.EXTRA_SOUND_URI, soundUri)
            putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
            putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
        }
        val snoozePendingIntent = PendingIntent.getService(
            this,
            AlarmPrefs.SNOOZE_ACTION_REQUEST_CODE,
            snoozeIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        val title = if (isTest) "RupeeLens Test Alarm" else "Daily Expense Alarm"
        val body = "You haven't added today's expense yet!"

        return NotificationCompat.Builder(this, AlarmPrefs.CHANNEL_ID)
            .setSmallIcon(R.mipmap.ic_launcher)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setSilent(true)
            .setContentIntent(fullScreenPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .addAction(0, "Snooze ${snoozeMinutes}m", snoozePendingIntent)
            .addAction(0, "Dismiss", dismissPendingIntent)
            .build()
    }

    private fun startLoopingPlayback(soundType: String, soundUriString: String): Boolean {
        stopMediaPlayer()

        val candidateUri = resolveUri(soundType, soundUriString)
        if (candidateUri != null && tryPlayUri(candidateUri)) {
            return false
        }

        // Fallback chain if custom audio is missing or inaccessible
        val fallbackUris = listOfNotNull(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
        )
        for (fallback in fallbackUris) {
            if (tryPlayUri(fallback)) {
                return candidateUri != null
            }
        }
        return candidateUri != null
    }

    private fun resolveUri(soundType: String, soundUriString: String): Uri? {
        if (soundUriString.isBlank() || soundType == "default") {
            return RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
        }
        return if (soundType == "file") {
            val file = File(soundUriString)
            if (file.exists() && file.canRead()) Uri.fromFile(file) else null
        } else {
            try {
                Uri.parse(soundUriString)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun tryPlayUri(uri: Uri): Boolean {
        return try {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                setDataSource(this@AlarmForegroundService, uri)
                isLooping = true
                prepare()
                start()
            }
            mediaPlayer = player
            true
        } catch (_: Exception) {
            stopMediaPlayer()
            false
        }
    }

    private fun startVibration() {
        try {
            vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                manager.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            val pattern = longArrayOf(0, 600, 400, 600, 800)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vibrator?.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vibrator?.vibrate(pattern, 0)
            }
        } catch (_: Exception) {
            // Vibration unavailable or denied
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "RupeeLens::DailyAlarmWakeLock",
                ).apply {
                    setReferenceCounted(false)
                }
            }
            if (wakeLock?.isHeld != true) {
                wakeLock?.acquire(10 * 60 * 1000L) // Safety cap: 10 minutes
            }
        } catch (_: Exception) {
            // Ignore wake lock failures
        }
    }

    private fun stopMediaPlayer() {
        try {
            mediaPlayer?.let {
                if (it.isPlaying) {
                    it.stop()
                }
                it.reset()
                it.release()
            }
        } catch (_: Exception) {
            // Ignore release errors
        } finally {
            mediaPlayer = null
        }
    }

    private fun stopAlarmAndSelf() {
        isAlarmActive = false
        stopMediaPlayer()
        try {
            vibrator?.cancel()
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        AlarmPrefs.setPlayingState(this, playing = false)
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        stopMediaPlayer()
        try {
            vibrator?.cancel()
        } catch (_: Exception) {
        }
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        }
        isAlarmActive = false
        AlarmPrefs.setPlayingState(this, playing = false)
        super.onDestroy()
    }
}
