package com.sanjay.rupee_lens

import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.view.WindowManager
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File

class MainActivity : FlutterActivity() {

    private val channelName = "com.sanjay.rupee_lens/alarm"
    private var alarmChannel: MethodChannel? = null
    private var previewPlayer: MediaPlayer? = null
    private var pendingAlarmPayload: Map<String, Any>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleAlarmIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleAlarmIntent(intent)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        alarmChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
        alarmChannel?.setMethodCallHandler { call, result ->
            try {
                when (call.method) {
                    "saveAndScheduleAlarm" -> {
                        val uid = call.argument<String>("uid")
                        val enabled = call.argument<Boolean>("enabled") ?: false
                        val hour = call.argument<Int>("hour") ?: 20
                        val minute = call.argument<Int>("minute") ?: 0
                        val soundType = call.argument<String>("soundType") ?: "default"
                        val soundUri = call.argument<String>("soundUri") ?: ""
                        val soundName = call.argument<String>("soundName") ?: "Default Alarm"
                        val snoozeMinutes = call.argument<Int>("snoozeMinutes") ?: 10

                        AlarmPrefs.saveConfig(
                            context = this,
                            uid = uid,
                            enabled = enabled,
                            hour = hour,
                            minute = minute,
                            soundType = soundType,
                            soundUri = soundUri,
                            soundName = soundName,
                            snoozeMinutes = snoozeMinutes,
                        )

                        val triggerAtMillis = if (enabled) {
                            AlarmScheduler.scheduleDailyAlarm(
                                context = this,
                                hour = hour,
                                minute = minute,
                                uid = uid,
                                forceTomorrow = false,
                            )
                        } else {
                            AlarmScheduler.cancelAllAlarms(this)
                            0L
                        }

                        result.success(
                            mapOf(
                                "scheduled" to enabled,
                                "exact" to AlarmScheduler.canScheduleExactAlarms(this),
                                "triggerAtMillis" to triggerAtMillis,
                            ),
                        )
                    }

                    "cancelAlarm" -> {
                        AlarmScheduler.cancelAllAlarms(this)
                        stopPreviewPlayer()
                        result.success(true)
                    }

                    "updateExpenseDates" -> {
                        val uid = call.argument<String>("uid")
                        val dates = call.argument<List<String>>("dates") ?: emptyList()
                        AlarmPrefs.setActiveUid(this, uid)
                        AlarmPrefs.saveExpenseDates(this, uid, dates.toSet())
                        result.success(true)
                    }

                    "clearActiveUser" -> {
                        AlarmScheduler.cancelAllAlarms(this)
                        stopAlarmService()
                        stopPreviewPlayer()
                        AlarmPrefs.setActiveUid(this, null)
                        result.success(true)
                    }

                    "getSystemRingtones" -> {
                        result.success(querySystemRingtones())
                    }

                    "previewSound" -> {
                        val soundType = call.argument<String>("soundType") ?: "default"
                        val soundUri = call.argument<String>("soundUri") ?: ""
                        val started = startPreviewPlayer(soundType, soundUri)
                        if (started) {
                            result.success(true)
                        } else {
                            result.error("AUDIO_PREVIEW_FAILED", "Could not play the selected audio.", null)
                        }
                    }

                    "stopPreview" -> {
                        stopPreviewPlayer()
                        result.success(true)
                    }

                    "triggerTestAlarm" -> {
                        stopPreviewPlayer()
                        val uid = call.argument<String>("uid") ?: AlarmPrefs.getActiveUid(this)
                        val soundType = call.argument<String>("soundType")
                            ?: AlarmPrefs.getSoundType(this, uid)
                        val soundUri = call.argument<String>("soundUri")
                            ?: AlarmPrefs.getSoundUri(this, uid)
                        val soundName = call.argument<String>("soundName")
                            ?: AlarmPrefs.getSoundName(this, uid)
                        val snoozeMinutes = call.argument<Int>("snoozeMinutes")
                            ?: AlarmPrefs.getSnoozeMinutes(this, uid)

                        val serviceIntent = Intent(this, AlarmForegroundService::class.java).apply {
                            putExtra(AlarmPrefs.EXTRA_USER_ID, uid ?: "")
                            putExtra(AlarmPrefs.EXTRA_SOUND_TYPE, soundType)
                            putExtra(AlarmPrefs.EXTRA_SOUND_URI, soundUri)
                            putExtra(AlarmPrefs.EXTRA_SOUND_NAME, soundName)
                            putExtra(AlarmPrefs.EXTRA_SNOOZE_MINUTES, snoozeMinutes)
                            putExtra(AlarmPrefs.EXTRA_IS_TEST, true)
                            putExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, System.currentTimeMillis())
                        }
                        ContextCompat.startForegroundService(this, serviceIntent)
                        result.success(true)
                    }

                    "dismissAlarm" -> {
                        AlarmScheduler.cancelSnoozeAlarm(this)
                        stopAlarmService()
                        clearLockScreenFlags()
                        result.success(true)
                    }

                    "snoozeAlarm" -> {
                        val minutes = call.argument<Int>("minutes") ?: 10
                        val uid = AlarmPrefs.getActiveUid(this)
                        val soundType = call.argument<String>("soundType")
                            ?: AlarmPrefs.getSoundType(this, uid)
                        val soundUri = call.argument<String>("soundUri")
                            ?: AlarmPrefs.getSoundUri(this, uid)
                        val soundName = call.argument<String>("soundName")
                            ?: AlarmPrefs.getSoundName(this, uid)

                        stopAlarmService()
                        val triggerAtMillis = AlarmScheduler.scheduleSnoozeAlarm(
                            context = this,
                            minutes = minutes,
                            uid = uid,
                            soundType = soundType,
                            soundUri = soundUri,
                            soundName = soundName,
                        )
                        clearLockScreenFlags()
                        result.success(triggerAtMillis)
                    }

                    "consumePendingAlarm" -> {
                        val payload = pendingAlarmPayload
                        pendingAlarmPayload = null
                        if (payload != null) {
                            result.success(payload)
                        } else if (AlarmPrefs.isPlaying(this)) {
                            val prefs = AlarmPrefs.prefs(this)
                            result.success(
                                mapOf(
                                    "soundName" to (prefs.getString(AlarmPrefs.KEY_CURRENT_SOUND_NAME, "Default Alarm") ?: "Default Alarm"),
                                    "usedFallback" to prefs.getBoolean(AlarmPrefs.KEY_CURRENT_SOUND_FALLBACK, false),
                                    "isTest" to prefs.getBoolean(AlarmPrefs.KEY_CURRENT_IS_TEST, false),
                                    "snoozeMinutes" to prefs.getInt(AlarmPrefs.KEY_CURRENT_SNOOZE_MINUTES, 10),
                                    "triggerTimeMillis" to prefs.getLong(AlarmPrefs.KEY_CURRENT_TRIGGER_TIME, System.currentTimeMillis()),
                                ),
                            )
                        } else {
                            result.success(null)
                        }
                    }

                    "getAlarmState" -> {
                        val prefs = AlarmPrefs.prefs(this)
                        result.success(
                            mapOf(
                                "isPlaying" to prefs.getBoolean(AlarmPrefs.KEY_IS_PLAYING, false),
                                "soundName" to (prefs.getString(AlarmPrefs.KEY_CURRENT_SOUND_NAME, "Default Alarm") ?: "Default Alarm"),
                                "usedFallback" to prefs.getBoolean(AlarmPrefs.KEY_CURRENT_SOUND_FALLBACK, false),
                                "isTest" to prefs.getBoolean(AlarmPrefs.KEY_CURRENT_IS_TEST, false),
                                "snoozeMinutes" to prefs.getInt(AlarmPrefs.KEY_CURRENT_SNOOZE_MINUTES, 10),
                                "triggerTimeMillis" to prefs.getLong(AlarmPrefs.KEY_CURRENT_TRIGGER_TIME, 0L),
                            ),
                        )
                    }

                    "canScheduleExactAlarms" -> {
                        result.success(AlarmScheduler.canScheduleExactAlarms(this))
                    }

                    "openExactAlarmSettings" -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                data = Uri.parse("package:$packageName")
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            startActivity(intent)
                        }
                        result.success(true)
                    }

                    "canUseFullScreenIntent" -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                            result.success(nm.canUseFullScreenIntent())
                        } else {
                            result.success(true)
                        }
                    }

                    "openFullScreenIntentSettings" -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                                data = Uri.parse("package:$packageName")
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            startActivity(intent)
                        }
                        result.success(true)
                    }

                    "openAppNotificationSettings" -> {
                        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                            putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK
                        }
                        startActivity(intent)
                        result.success(true)
                    }

                    else -> result.notImplemented()
                }
            } catch (e: Exception) {
                result.error("ALARM_NATIVE_ERROR", e.message ?: "Unexpected native alarm error", null)
            }
        }
    }

    private fun handleAlarmIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(AlarmPrefs.EXTRA_LAUNCH_ALARM, false) != true) return

        enableLockScreenFlags()

        val prefs = AlarmPrefs.prefs(this)
        val payload = mapOf<String, Any>(
            "soundName" to (intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_NAME)
                ?: prefs.getString(AlarmPrefs.KEY_CURRENT_SOUND_NAME, "Default Alarm")
                ?: "Default Alarm"),
            "usedFallback" to prefs.getBoolean(AlarmPrefs.KEY_CURRENT_SOUND_FALLBACK, false),
            "isTest" to intent.getBooleanExtra(
                AlarmPrefs.EXTRA_IS_TEST,
                prefs.getBoolean(AlarmPrefs.KEY_CURRENT_IS_TEST, false),
            ),
            "snoozeMinutes" to intent.getIntExtra(
                AlarmPrefs.EXTRA_SNOOZE_MINUTES,
                prefs.getInt(AlarmPrefs.KEY_CURRENT_SNOOZE_MINUTES, 10),
            ),
            "triggerTimeMillis" to intent.getLongExtra(
                AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS,
                System.currentTimeMillis(),
            ),
        )

        // Prevent re-triggering on configuration change
        intent.removeExtra(AlarmPrefs.EXTRA_LAUNCH_ALARM)

        if (alarmChannel != null) {
            alarmChannel?.invokeMethod("onAlarmTriggered", payload)
        } else {
            pendingAlarmPayload = payload
        }
    }

    private fun enableLockScreenFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            keyguardManager.requestDismissKeyguard(this, null)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun clearLockScreenFlags() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(false)
            setTurnScreenOn(false)
        } else {
            @Suppress("DEPRECATION")
            window.clearFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON,
            )
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    private fun stopAlarmService() {
        val stopIntent = Intent(this, AlarmForegroundService::class.java).apply {
            action = AlarmPrefs.ACTION_STOP_SERVICE
        }
        stopService(stopIntent)
        AlarmPrefs.setPlayingState(this, playing = false)
    }

    private fun querySystemRingtones(): List<Map<String, String>> {
        val results = mutableListOf<Map<String, String>>()
        val seenUris = mutableSetOf<String>()

        val types = listOf(
            RingtoneManager.TYPE_ALARM to "Alarm",
            RingtoneManager.TYPE_RINGTONE to "Ringtone",
            RingtoneManager.TYPE_NOTIFICATION to "Notification",
        )

        for ((type, category) in types) {
            val manager = RingtoneManager(this)
            manager.setType(type)
            val cursor = try {
                manager.cursor
            } catch (_: Exception) {
                null
            } ?: continue

            try {
                while (cursor.moveToNext()) {
                    val title = cursor.getString(RingtoneManager.TITLE_COLUMN_INDEX) ?: continue
                    val uri = manager.getRingtoneUri(cursor.position)?.toString() ?: continue
                    if (seenUris.add(uri)) {
                        results.add(
                            mapOf(
                                "title" to title,
                                "uri" to uri,
                                "category" to category,
                            ),
                        )
                    }
                }
            } catch (_: Exception) {
                // Skip unreadable cursor rows
            }
        }

        return results
    }

    private fun startPreviewPlayer(soundType: String, soundUriString: String): Boolean {
        stopPreviewPlayer()

        val uri = when {
            soundUriString.isBlank() || soundType == "default" ->
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            soundType == "file" -> {
                val file = File(soundUriString)
                if (file.exists() && file.canRead()) Uri.fromFile(file) else null
            }
            else -> try {
                Uri.parse(soundUriString)
            } catch (_: Exception) {
                null
            }
        } ?: return false

        return try {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build(),
                )
                setDataSource(this@MainActivity, uri)
                isLooping = false
                setOnCompletionListener {
                    stopPreviewPlayer()
                    runOnUiThread {
                        alarmChannel?.invokeMethod("onPreviewCompleted", null)
                    }
                }
                prepare()
                start()
            }
            previewPlayer = player
            true
        } catch (_: Exception) {
            stopPreviewPlayer()
            false
        }
    }

    private fun stopPreviewPlayer() {
        try {
            previewPlayer?.let {
                if (it.isPlaying) {
                    it.stop()
                }
                it.reset()
                it.release()
            }
        } catch (_: Exception) {
        } finally {
            previewPlayer = null
        }
    }

    override fun onDestroy() {
        stopPreviewPlayer()
        super.onDestroy()
    }
}
