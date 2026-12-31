package com.sanjay.rupee_lens

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.app.NotificationCompat
import java.io.File
import kotlin.math.roundToInt

class AlarmForegroundService : Service() {

    private data class PlaybackSource(
        val uri: Uri?,
        val filePath: String?,
    )

    private var mediaPlayer: MediaPlayer? = null
    private var vibrator: Vibrator? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioManager: AudioManager? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private var isAlarmActive = false
    private var pausedForFocusLoss = false
    private var currentTriggerTimeMillis = 0L
    private var vibrationEnabled = true

    private val mainHandler = Handler(Looper.getMainLooper())

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { change ->
        mainHandler.post {
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    if (pausedForFocusLoss && isAlarmActive) {
                        pausedForFocusLoss = false
                        try {
                            mediaPlayer?.start()
                            AlarmPrefs.log(this, "AUDIO_FOCUS_REGAINED resumed=true")
                        } catch (_: Exception) {
                        }
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    // Pause during transient interruptions (e.g. a phone call) and resume
                    // automatically when focus is given back.
                    try {
                        if (mediaPlayer?.isPlaying == true) {
                            mediaPlayer?.pause()
                            pausedForFocusLoss = true
                            AlarmPrefs.log(this, "AUDIO_FOCUS_TRANSIENT_PAUSE")
                        }
                    } catch (_: Exception) {
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    // Deliberately keep the alarm ringing until the user dismisses it.
                    AlarmPrefs.log(this, "AUDIO_FOCUS_LOSS_PERMANENT ignored_to_keep_ringing=true")
                }
            }
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) {
            AlarmPrefs.log(this, "SERVICE_START_NULL_INTENT")
            return START_NOT_STICKY
        }

        val action = intent.action
        AlarmPrefs.log(
            this,
            "SERVICE_ON_START action=${action ?: "null"} startId=$startId isAlarmActive=$isAlarmActive " +
                "playing=${AlarmPrefs.isPlaying(this)}",
        )

        when (action) {
            AlarmPrefs.ACTION_STOP_SERVICE,
            AlarmPrefs.ACTION_DISMISS_ALARM -> {
                if (action == AlarmPrefs.ACTION_DISMISS_ALARM) {
                    AlarmScheduler.cancelSnoozeAlarm(this)
                    AlarmPrefs.clearSnoozeState(this)
                }
                stopAlarmAndSelf(handledAs = AlarmPrefs.HANDLED_DISMISSED)
                return START_NOT_STICKY
            }

            AlarmPrefs.ACTION_SNOOZE_ALARM -> {
                val uid = AlarmPrefs.getActiveUid(this)
                    ?: intent.getStringExtra(AlarmPrefs.EXTRA_USER_ID)
                    ?: "guest"
                val minutes = intent.getIntExtra(
                    AlarmPrefs.EXTRA_SNOOZE_MINUTES,
                    AlarmPrefs.getSnoozeMinutes(this, uid),
                )
                val soundType = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_TYPE)
                    ?: AlarmPrefs.getSoundType(this, uid)
                val soundUri = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_URI)
                    ?: AlarmPrefs.getSoundUri(this, uid)
                val soundName = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_NAME)
                    ?: AlarmPrefs.getSoundName(this, uid)
                val vibration = intent.getBooleanExtra(
                    AlarmPrefs.EXTRA_VIBRATION_ENABLED,
                    AlarmPrefs.isVibrationEnabled(this, uid),
                )

                AlarmPrefs.log(
                    this,
                    "SERVICE_SNOOZE_ACTION uid=$uid minutes=$minutes soundType=$soundType soundName=$soundName",
                )
                val outcome = AlarmScheduler.scheduleSnoozeAlarm(
                    context = this,
                    minutes = minutes,
                    uid = uid,
                    soundType = soundType,
                    soundUri = soundUri,
                    soundName = soundName,
                    vibrationEnabled = vibration,
                )
                AlarmPrefs.log(
                    this,
                    "SERVICE_SNOOZE_RESULT scheduled=${outcome.scheduled} exact=${outcome.exact} " +
                        "verified=${outcome.verified} trigger=${outcome.triggerAtMillis}" +
                        "(${AlarmPrefs.formatLocalTime(outcome.triggerAtMillis)})",
                )
                stopAlarmAndSelf(handledAs = AlarmPrefs.HANDLED_SNOOZED)
                return START_NOT_STICKY
            }
        }

        // Alarm ringing start
        val uid = intent.getStringExtra(AlarmPrefs.EXTRA_USER_ID)
            ?: AlarmPrefs.getActiveUid(this)
            ?: "guest"
        val soundType = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_TYPE)
            ?: AlarmPrefs.getSoundType(this, uid)
        val soundUri = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_URI)
            ?: AlarmPrefs.getSoundUri(this, uid)
        val soundName = intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_NAME)
            ?: AlarmPrefs.getSoundName(this, uid)
        val snoozeMinutes = intent.getIntExtra(
            AlarmPrefs.EXTRA_SNOOZE_MINUTES,
            AlarmPrefs.getSnoozeMinutes(this, uid),
        )
        val isSnooze = intent.getBooleanExtra(AlarmPrefs.EXTRA_IS_SNOOZE, false)
        val isOneTime = intent.getBooleanExtra(
            AlarmPrefs.EXTRA_IS_ONE_TIME,
            AlarmPrefs.getRepeatMode(this, uid) == AlarmPrefs.REPEAT_ONCE,
        )
        val applyExpenseCheck = intent.getBooleanExtra(
            AlarmPrefs.EXTRA_APPLY_EXPENSE_CHECK,
            !isSnooze && !isOneTime,
        )
        vibrationEnabled = intent.getBooleanExtra(
            AlarmPrefs.EXTRA_VIBRATION_ENABLED,
            AlarmPrefs.isVibrationEnabled(this, uid),
        )
        val triggerTimeMillis = intent.getLongExtra(
            AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS,
            System.currentTimeMillis(),
        )
        currentTriggerTimeMillis = triggerTimeMillis

        AlarmPrefs.log(
            this,
            "SERVICE_RING_START uid=$uid soundType=$soundType soundName=$soundName soundUri=$soundUri " +
                "snoozeMinutes=$snoozeMinutes isSnooze=$isSnooze isOneTime=$isOneTime " +
                "applyExpenseCheck=$applyExpenseCheck vibration=$vibrationEnabled " +
                "trigger=$triggerTimeMillis(${AlarmPrefs.formatLocalTime(triggerTimeMillis)})",
        )

        createNotificationChannel()

        // Prevent duplicate playback if an alarm is already ringing.
        if (isAlarmActive) {
            AlarmPrefs.log(this, "SERVICE_DUPLICATE_START_IGNORED")
            return START_REDELIVER_INTENT
        }

        acquireWakeLock()
        ensureAudibleAlarmVolume()
        requestAlarmAudioFocus()

        // Enter the foreground immediately so Android never hits the 5s FGS timeout,
        // then start looping playback and refresh the notification if a fallback was used.
        var notification = buildAlarmNotification(
            soundType = soundType,
            soundUri = soundUri,
            soundName = soundName,
            snoozeMinutes = snoozeMinutes,
            vibrationEnabled = vibrationEnabled,
            usedFallback = false,
            isSnooze = isSnooze,
            isOneTime = isOneTime,
            applyExpenseCheck = applyExpenseCheck,
            triggerTimeMillis = triggerTimeMillis,
        )
        try {
            startAlarmForeground(notification)
            AlarmPrefs.log(this, "FGS_ENTERED type=mediaPlayback notificationId=${AlarmPrefs.ALARM_NOTIFICATION_ID}")
        } catch (e: Exception) {
            AlarmPrefs.log(
                this,
                "FGS_ENTER_FAILED ${e.javaClass.simpleName}: ${e.message}",
            )
            AlarmFallbackNotifier.show(
                context = this,
                uid = uid,
                soundName = soundName,
                snoozeMinutes = snoozeMinutes,
                vibrationEnabled = vibrationEnabled,
                isSnooze = isSnooze,
                isOneTime = isOneTime,
                applyExpenseCheck = applyExpenseCheck,
                triggerTimeMillis = triggerTimeMillis,
            )
            stopSelf()
            return START_NOT_STICKY
        }
        isAlarmActive = true

        val usedFallback = startLoopingPlayback(soundType, soundUri)
        val displaySoundName = if (usedFallback) "Default Alarm (Fallback)" else soundName
        AlarmPrefs.log(
            this,
            "AUDIO_RESULT usedFallback=$usedFallback displaySoundName=$displaySoundName " +
                "mediaPlayerPlaying=${mediaPlayer?.isPlaying == true}",
        )

        if (usedFallback) {
            notification = buildAlarmNotification(
                soundType = soundType,
                soundUri = soundUri,
                soundName = displaySoundName,
                snoozeMinutes = snoozeMinutes,
                vibrationEnabled = vibrationEnabled,
                usedFallback = true,
                isSnooze = isSnooze,
                isOneTime = isOneTime,
                applyExpenseCheck = applyExpenseCheck,
                triggerTimeMillis = triggerTimeMillis,
            )
            startAlarmForeground(notification)
        }

        if (vibrationEnabled) {
            startVibration()
        }

        AlarmPrefs.setPlayingState(
            context = this,
            playing = true,
            soundName = displaySoundName,
            usedFallback = usedFallback,
            isSnooze = isSnooze,
            isOneTime = isOneTime,
            applyExpenseCheck = applyExpenseCheck,
            triggerTimeMillis = triggerTimeMillis,
            snoozeMinutes = snoozeMinutes,
            vibrationEnabled = vibrationEnabled,
        )
        AlarmPrefs.log(this, "PLAYING_STATE_PERSISTED true")

        // Full-screen intent is the reliable system path; this direct launch works when
        // the app is already in the foreground (background launches are restricted by
        // Android and will simply be ignored by the OS).
        try {
            startActivity(
                buildFullScreenLaunchIntent(
                    soundName = displaySoundName,
                    snoozeMinutes = snoozeMinutes,
                    vibrationEnabled = vibrationEnabled,
                    usedFallback = usedFallback,
                    isSnooze = isSnooze,
                    isOneTime = isOneTime,
                    applyExpenseCheck = applyExpenseCheck,
                    triggerTimeMillis = triggerTimeMillis,
                ),
            )
            AlarmPrefs.log(this, "ALARM_UI_DIRECT_LAUNCH requested")
        } catch (e: Exception) {
            // Relies on the full-screen intent notification when OS restricts background starts.
            AlarmPrefs.log(
                this,
                "ALARM_UI_DIRECT_LAUNCH_BLOCKED ${e.javaClass.simpleName}: ${e.message}",
            )
        }

        return START_REDELIVER_INTENT
    }

    private fun startAlarmForeground(notification: Notification) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                AlarmPrefs.ALARM_NOTIFICATION_ID,
                notification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK,
            )
        } else {
            startForeground(AlarmPrefs.ALARM_NOTIFICATION_ID, notification)
        }
    }

    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val existing = manager.getNotificationChannel(AlarmPrefs.CHANNEL_ID)
            if (existing == null) {
                val channel = NotificationChannel(
                    AlarmPrefs.CHANNEL_ID,
                    "RupeeLens Alarm",
                    NotificationManager.IMPORTANCE_HIGH,
                ).apply {
                    description = "Full-screen alarm notifications"
                    lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                    setBypassDnd(true)
                    // The foreground service plays looping audio and controls vibration
                    // itself, so the channel must stay silent and non-vibrating (this also
                    // guarantees the Vibration OFF setting is respected).
                    setSound(null, null)
                    enableVibration(false)
                    setShowBadge(false)
                }
                manager.createNotificationChannel(channel)
                AlarmPrefs.log(this, "NOTIFICATION_CHANNEL_CREATED id=${AlarmPrefs.CHANNEL_ID}")
            }
        }
    }

    private fun buildFullScreenLaunchIntent(
        soundName: String,
        snoozeMinutes: Int,
        vibrationEnabled: Boolean,
        usedFallback: Boolean,
        isSnooze: Boolean,
        isOneTime: Boolean,
        applyExpenseCheck: Boolean,
        triggerTimeMillis: Long,
    ): Intent = Intent(this, MainActivity::class.java).apply {
        flags = Intent.FLAG_ACTIVITY_NEW_TASK or
            Intent.FLAG_ACTIVITY_SINGLE_TOP or
            Intent.FLAG_ACTIVITY_CLEAR_TOP
        putExtra(AlarmPrefs.EXTRA_LAUNCH_ALARM, true)
        putExtra(AlarmPrefs.EXTRA_USER_ID, AlarmPrefs.getActiveUid(this@AlarmForegroundService))
        putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
        putExtra(AlarmPrefs.EXTRA_USED_FALLBACK, usedFallback)
        putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
        putExtra(AlarmPrefs.EXTRA_VIBRATION_ENABLED, vibrationEnabled)
        putExtra(AlarmPrefs.EXTRA_IS_SNOOZE, isSnooze)
        putExtra(AlarmPrefs.EXTRA_IS_ONE_TIME, isOneTime)
        putExtra(AlarmPrefs.EXTRA_APPLY_EXPENSE_CHECK, applyExpenseCheck)
        putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, triggerTimeMillis)
    }

    private fun buildAlarmNotification(
        soundType: String,
        soundUri: String,
        soundName: String,
        snoozeMinutes: Int,
        vibrationEnabled: Boolean,
        usedFallback: Boolean,
        isSnooze: Boolean,
        isOneTime: Boolean,
        applyExpenseCheck: Boolean,
        triggerTimeMillis: Long,
    ): Notification {
        val fullScreenIntent = buildFullScreenLaunchIntent(
            soundName = soundName,
            snoozeMinutes = snoozeMinutes,
            vibrationEnabled = vibrationEnabled,
            usedFallback = usedFallback,
            isSnooze = isSnooze,
            isOneTime = isOneTime,
            applyExpenseCheck = applyExpenseCheck,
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
            putExtra(AlarmPrefs.EXTRA_USER_ID, AlarmPrefs.getActiveUid(this@AlarmForegroundService))
            putExtra(AlarmPrefs.EXTRA_SOUND_TYPE, soundType)
            putExtra(AlarmPrefs.EXTRA_SOUND_URI, soundUri)
            putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
            putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
            putExtra(AlarmPrefs.EXTRA_VIBRATION_ENABLED, vibrationEnabled)
        }
        val snoozePendingIntent = PendingIntent.getService(
            this,
            AlarmPrefs.SNOOZE_ACTION_REQUEST_CODE,
            snoozeIntent,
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

        return NotificationCompat.Builder(this, AlarmPrefs.CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_alarm)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setAutoCancel(false)
            .setOnlyAlertOnce(true)
            // Do NOT mark the notification as silent: Android 16+ (notification
            // silent flag) suppresses the full-screen intent for silent
            // notifications, which prevented the alarm UI from appearing over the
            // lock screen. The channel itself has no sound or vibration, so the
            // foreground service's MediaPlayer/Vibrator remain the only alert source.
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setContentIntent(fullScreenPendingIntent)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .addAction(0, "Snooze ${snoozeMinutes}m", snoozePendingIntent)
            .addAction(0, "Dismiss", dismissPendingIntent)
            .build()
    }

    private fun alarmAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_ALARM)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()

    private fun ensureAudibleAlarmVolume() {
        try {
            val manager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            val max = manager.getStreamMaxVolume(AudioManager.STREAM_ALARM)
            val current = manager.getStreamVolume(AudioManager.STREAM_ALARM)
            AlarmPrefs.log(
                this,
                "ALARM_VOLUME current=$current max=$max ringerMode=${manager.ringerMode}",
            )
            if (current == 0 && max > 0) {
                val target = maxOf(1, (max * 0.5f).roundToInt())
                try {
                    manager.setStreamVolume(AudioManager.STREAM_ALARM, target, 0)
                    AlarmPrefs.log(this, "ALARM_VOLUME_RAISED_FROM_ZERO $current->$target")
                } catch (e: SecurityException) {
                    AlarmPrefs.log(
                        this,
                        "ALARM_VOLUME_RAISE_DENIED ${e.javaClass.simpleName}: ${e.message}",
                    )
                }
            }
        } catch (e: Exception) {
            AlarmPrefs.log(
                this,
                "ALARM_VOLUME_CHECK_FAILED ${e.javaClass.simpleName}: ${e.message}",
            )
        }
    }

    private fun requestAlarmAudioFocus() {
        try {
            val manager = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            audioManager = manager
            val result = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val request = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(alarmAudioAttributes())
                    .setAcceptsDelayedFocusGain(false)
                    .setWillPauseWhenDucked(false)
                    .setOnAudioFocusChangeListener(audioFocusListener)
                    .build()
                audioFocusRequest = request
                manager.requestAudioFocus(request)
            } else {
                @Suppress("DEPRECATION")
                manager.requestAudioFocus(
                    audioFocusListener,
                    AudioManager.STREAM_ALARM,
                    AudioManager.AUDIOFOCUS_GAIN_TRANSIENT,
                )
            }
            AlarmPrefs.log(this, "AUDIO_FOCUS_RESULT=$result")
        } catch (e: Exception) {
            // Keep ringing even if audio focus cannot be requested.
            AlarmPrefs.log(
                this,
                "AUDIO_FOCUS_ERROR ${e.javaClass.simpleName}: ${e.message}",
            )
        }
    }

    private fun abandonAlarmAudioFocus() {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                audioFocusRequest?.let { audioManager?.abandonAudioFocusRequest(it) }
            } else {
                @Suppress("DEPRECATION")
                audioManager?.abandonAudioFocus(audioFocusListener)
            }
        } catch (_: Exception) {
        } finally {
            audioFocusRequest = null
            audioManager = null
        }
    }

    /**
     * Returns true when the selected sound was unavailable/failed and a fallback
     * default alarm sound is being used.
     */
    private fun startLoopingPlayback(soundType: String, soundUriString: String): Boolean {
        stopMediaPlayer()

        val attributes = alarmAudioAttributes()
        val isDefaultSelection = soundType == "default" || soundUriString.isBlank()
        val primary = resolvePrimarySource(soundType, soundUriString)

        AlarmPrefs.log(
            this,
            "AUDIO_RESOLVE type=$soundType nameUri=$soundUriString " +
                "defaultSelection=$isDefaultSelection resolved=${primary != null} " +
                "file=${primary?.filePath ?: "-"} uri=${primary?.uri ?: "-"}",
        )

        if (primary != null && tryPlaySource(primary, attributes, "primary")) {
            return false
        }

        // Fallback chain if the selected audio is missing, unreadable or fails to prepare
        val fallbackUris = listOfNotNull(
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE),
            RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
        ).filter { it != primary?.uri }.distinct()

        for (fallback in fallbackUris) {
            if (tryPlaySource(PlaybackSource(uri = fallback, filePath = null), attributes, "fallback")) {
                return !isDefaultSelection
            }
        }
        AlarmPrefs.log(this, "AUDIO_ALL_SOURCES_FAILED")
        return true
    }

    private fun resolvePrimarySource(soundType: String, soundUriString: String): PlaybackSource? {
        if (soundType == "default" || soundUriString.isBlank()) {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            return uri?.let { PlaybackSource(uri = it, filePath = null) }
        }
        return if (soundType == "file") {
            val file = File(soundUriString)
            when {
                !file.exists() -> {
                    AlarmPrefs.log(this, "AUDIO_FILE_MISSING path=$soundUriString")
                    null
                }
                !file.canRead() -> {
                    AlarmPrefs.log(this, "AUDIO_FILE_UNREADABLE path=$soundUriString")
                    null
                }
                file.length() <= 0L -> {
                    AlarmPrefs.log(this, "AUDIO_FILE_EMPTY path=$soundUriString")
                    null
                }
                else -> PlaybackSource(uri = null, filePath = file.absolutePath)
            }
        } else {
            try {
                val parsed = Uri.parse(soundUriString)
                if (parsed.toString().isBlank()) null else PlaybackSource(uri = parsed, filePath = null)
            } catch (_: Exception) {
                null
            }
        }
    }

    private fun tryPlaySource(
        source: PlaybackSource,
        attributes: AudioAttributes,
        label: String,
    ): Boolean {
        val player = MediaPlayer()
        val targetDescription = source.filePath ?: source.uri?.toString() ?: "null"
        return try {
            player.setAudioAttributes(attributes)
            player.setWakeMode(applicationContext, PowerManager.PARTIAL_WAKE_LOCK)
            if (source.filePath != null) {
                player.setDataSource(source.filePath)
            } else {
                val uri = source.uri ?: throw IllegalArgumentException("Missing audio URI")
                player.setDataSource(this, uri)
            }
            player.isLooping = true
            player.setVolume(1f, 1f)
            player.setOnErrorListener { _, what, extra ->
                AlarmPrefs.log(
                    this,
                    "AUDIO_PLAYER_ERROR label=$label target=$targetDescription what=$what extra=$extra",
                )
                true
            }
            player.prepare()
            player.start()
            mediaPlayer = player
            AlarmPrefs.log(
                this,
                "AUDIO_PLAYING label=$label target=$targetDescription isPlaying=${player.isPlaying}",
            )
            true
        } catch (e: Exception) {
            AlarmPrefs.log(
                this,
                "AUDIO_PLAY_FAILED label=$label target=$targetDescription " +
                    "${e.javaClass.simpleName}: ${e.message}",
            )
            try {
                player.release()
            } catch (_: Exception) {
            }
            false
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

    private fun startVibration() {
        try {
            val deviceVibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                val manager = getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as VibratorManager
                manager.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
            }
            if (!deviceVibrator.hasVibrator()) {
                AlarmPrefs.log(this, "VIBRATION_SKIPPED noVibrator")
                return
            }
            vibrator = deviceVibrator
            val pattern = longArrayOf(0, 700, 500, 700, 900)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                deviceVibrator.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                deviceVibrator.vibrate(pattern, 0)
            }
            AlarmPrefs.log(this, "VIBRATION_STARTED")
        } catch (e: Exception) {
            AlarmPrefs.log(
                this,
                "VIBRATION_FAILED ${e.javaClass.simpleName}: ${e.message}",
            )
        }
    }

    private fun acquireWakeLock() {
        try {
            if (wakeLock == null) {
                val powerManager = getSystemService(Context.POWER_SERVICE) as PowerManager
                wakeLock = powerManager.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK,
                    "RupeeLens::AlarmWakeLock",
                ).apply {
                    setReferenceCounted(false)
                }
            }
            // No timeout: the alarm must keep ringing until the user dismisses or snoozes it.
            // Released in cleanupResources() / onDestroy().
            if (wakeLock?.isHeld != true) {
                wakeLock?.acquire()
            }
            AlarmPrefs.log(this, "WAKELOCK_ACQUIRED held=${wakeLock?.isHeld == true}")
        } catch (e: Exception) {
            AlarmPrefs.log(
                this,
                "WAKELOCK_FAILED ${e.javaClass.simpleName}: ${e.message}",
            )
        }
    }

    private fun releaseWakeLock() {
        try {
            if (wakeLock?.isHeld == true) {
                wakeLock?.release()
            }
        } catch (_: Exception) {
        } finally {
            wakeLock = null
        }
    }

    private fun cleanupResources() {
        stopMediaPlayer()
        try {
            vibrator?.cancel()
        } catch (_: Exception) {
        }
        vibrator = null
        releaseWakeLock()
        abandonAlarmAudioFocus()
        pausedForFocusLoss = false
    }

    private fun sendAlarmFinishedBroadcast() {
        try {
            val finishedIntent = Intent(AlarmPrefs.ACTION_ALARM_FINISHED).apply {
                setPackage(packageName)
            }
            sendBroadcast(finishedIntent)
            AlarmPrefs.log(this, "ALARM_FINISHED_BROADCAST_SENT")
        } catch (_: Exception) {
        }
    }

    private fun stopForegroundCompat() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            stopForeground(STOP_FOREGROUND_REMOVE)
        } else {
            @Suppress("DEPRECATION")
            stopForeground(true)
        }
    }

    private fun stopAlarmAndSelf(handledAs: String?) {
        val wasActive = isAlarmActive
        // Clear before stopSelf() so onDestroy() does not overwrite the handled
        // state (for example "snoozed") with the external-teardown reason.
        isAlarmActive = false
        val triggerTime = currentTriggerTimeMillis
        AlarmRuntime.pendingStopReason = null
        cleanupResources()

        if (wasActive) {
            AlarmPrefs.markOccurrenceHandled(
                context = this,
                triggerTimeMillis = triggerTime,
                handledAs = handledAs ?: AlarmPrefs.HANDLED_DISMISSED,
            )
        }
        AlarmPrefs.setPlayingState(this, playing = false)
        AlarmPrefs.log(
            this,
            "SERVICE_STOP handledAs=${handledAs ?: "-"} wasActive=$wasActive trigger=$triggerTime",
        )
        if (wasActive || handledAs != null) {
            sendAlarmFinishedBroadcast()
        }
        stopForegroundCompat()
        stopSelf()
    }

    override fun onDestroy() {
        val wasActive = isAlarmActive
        isAlarmActive = false
        val triggerTime = currentTriggerTimeMillis
        val stopReason = AlarmRuntime.pendingStopReason ?: AlarmPrefs.HANDLED_DISMISSED
        AlarmRuntime.pendingStopReason = null
        cleanupResources()

        AlarmPrefs.log(
            this,
            "SERVICE_DESTROYED wasActive=$wasActive stopReason=$stopReason trigger=$triggerTime",
        )
        if (wasActive) {
            // Service was torn down externally (e.g. MainActivity stopService on Dismiss/Snooze)
            AlarmPrefs.markOccurrenceHandled(
                context = this,
                triggerTimeMillis = triggerTime,
                handledAs = stopReason,
            )
            AlarmPrefs.setPlayingState(this, playing = false)
            sendAlarmFinishedBroadcast()
        }
        super.onDestroy()
    }
}
