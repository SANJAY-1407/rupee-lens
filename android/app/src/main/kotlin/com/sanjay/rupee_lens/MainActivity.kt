package com.sanjay.rupee_lens

import android.app.AlarmManager
import android.app.AppOpsManager
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.os.Process
import android.provider.Settings
import android.util.Log
import android.view.WindowManager
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.MethodChannel
import java.io.File
import java.util.TimeZone

class MainActivity : FlutterActivity() {

    private companion object {
        // AppOpsManager.OPSTR_USE_FULL_SCREEN_INTENT is not exposed in all
        // compile SDKs; the platform op string is stable.
        const val FULL_SCREEN_INTENT_APP_OP = "android:use_full_screen_intent"
    }

    private val channelName = "com.sanjay.rupee_lens/alarm"
    private var alarmChannel: MethodChannel? = null
    private var previewPlayer: MediaPlayer? = null
    private var pendingAlarmPayload: Map<String, Any>? = null

    private val alarmFinishedReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action != AlarmPrefs.ACTION_ALARM_FINISHED) return
            AlarmPrefs.log(this@MainActivity, "UI_ALARM_FINISHED_BROADCAST_RECEIVED")
            pendingAlarmPayload = null
            clearLockScreenFlags()
            alarmChannel?.invokeMethod("onAlarmFinished", null)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AlarmPrefs.log(this, "MAIN_ACTIVITY_ON_CREATE hasAlarmIntent=${intent?.getBooleanExtra(AlarmPrefs.EXTRA_LAUNCH_ALARM, false) == true}")
        handleAlarmIntent(intent)
        try {
            ContextCompat.registerReceiver(
                this,
                alarmFinishedReceiver,
                IntentFilter(AlarmPrefs.ACTION_ALARM_FINISHED),
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
        } catch (_: Exception) {
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        AlarmPrefs.log(this, "MAIN_ACTIVITY_ON_NEW_INTENT")
        handleAlarmIntent(intent)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)

        alarmChannel = MethodChannel(flutterEngine.dartExecutor.binaryMessenger, channelName)
        alarmChannel?.setMethodCallHandler { call, result ->
            try {
                when (call.method) {
                    "saveAndScheduleAlarm" -> {
                        val uidArg = call.argument<String>("uid")?.takeIf { it.isNotBlank() }
                        val effectiveUid = uidArg
                            ?: AlarmPrefs.getActiveUid(this)
                            ?: "guest"
                        val enabled = call.argument<Boolean>("enabled") ?: false
                        val hour = call.argument<Int>("hour") ?: 20
                        val minute = call.argument<Int>("minute") ?: 0
                        val soundType = call.argument<String>("soundType") ?: "default"
                        val soundUri = call.argument<String>("soundUri") ?: ""
                        val soundName = call.argument<String>("soundName") ?: "Default Alarm"
                        val snoozeMinutes = call.argument<Int>("snoozeMinutes") ?: 10
                        val repeatMode = call.argument<String>("repeatMode") ?: AlarmPrefs.REPEAT_DAILY
                        val onceAtMillis = call.argument<Number>("onceAtMillis")?.toLong() ?: 0L
                        val vibrationEnabled = call.argument<Boolean>("vibrationEnabled") ?: true
                        val preserveExisting = call.argument<Boolean>("preserveExisting") ?: false

                        val saved = AlarmPrefs.saveConfig(
                            context = this,
                            uid = effectiveUid,
                            enabled = enabled,
                            hour = hour,
                            minute = minute,
                            soundType = soundType,
                            soundUri = soundUri,
                            soundName = soundName,
                            snoozeMinutes = snoozeMinutes,
                            repeatMode = repeatMode,
                            onceAtMillis = onceAtMillis,
                            vibrationEnabled = vibrationEnabled,
                        )
                        AlarmPrefs.log(
                            this,
                            "SAVE_CONFIG uid=$effectiveUid enabled=$enabled time=${"%02d:%02d".format(hour, minute)} " +
                                "repeat=$repeatMode onceAt=$onceAtMillis soundType=$soundType soundName=$soundName " +
                                "soundUri=$soundUri snooze=$snoozeMinutes vibration=$vibrationEnabled " +
                                "committed=$saved preserveExisting=$preserveExisting",
                        )

                        if (!saved) {
                            result.success(
                                mapOf(
                                    "saved" to false,
                                    "scheduled" to false,
                                    "verified" to false,
                                    "exact" to false,
                                    "triggerAtMillis" to 0L,
                                    "mode" to "persist_failed",
                                ),
                            )
                        } else if (!enabled) {
                            if (preserveExisting) {
                                AlarmScheduler.cancelDailyAlarm(this)
                            } else {
                                AlarmScheduler.cancelAllAlarms(this)
                            }
                            AlarmPrefs.log(
                                this,
                                "SAVE_RESULT uid=$effectiveUid disabled cancelled=" +
                                    "true preserveExisting=$preserveExisting",
                            )
                            result.success(
                                mapOf(
                                    "saved" to true,
                                    "scheduled" to false,
                                    "verified" to false,
                                    "exact" to AlarmScheduler.canScheduleExactAlarms(this),
                                    "triggerAtMillis" to 0L,
                                    "mode" to "disabled",
                                ),
                            )
                        } else {
                            val outcome = if (preserveExisting) {
                                AlarmScheduler.ensureScheduled(this, effectiveUid)
                            } else {
                                AlarmScheduler.scheduleNextAlarm(
                                    context = this,
                                    uid = effectiveUid,
                                    forceTomorrow = false,
                                )
                            }
                            val confirmed = outcome.scheduled && outcome.verified
                            AlarmPrefs.log(
                                this,
                                "SAVE_RESULT uid=$effectiveUid confirmed=$confirmed exact=${outcome.exact} " +
                                    "trigger=${outcome.triggerAtMillis}" +
                                    "(${AlarmPrefs.formatLocalTime(outcome.triggerAtMillis)}) mode=${outcome.mode}",
                            )
                            result.success(
                                mapOf(
                                    "saved" to true,
                                    "scheduled" to confirmed,
                                    "verified" to outcome.verified,
                                    "exact" to outcome.exact,
                                    "triggerAtMillis" to outcome.triggerAtMillis,
                                    "mode" to outcome.mode,
                                ),
                            )
                        }
                    }

                    "cancelAlarm" -> {
                        AlarmPrefs.log(this, "CANCEL_ALARM_REQUEST")
                        AlarmScheduler.cancelAllAlarms(this)
                        stopPreviewPlayer()
                        result.success(true)
                    }

                    "updateExpenseDates" -> {
                        val uid = call.argument<String>("uid")?.takeIf { it.isNotBlank() }
                        val dates = call.argument<List<String>>("dates") ?: emptyList()
                        if (uid == null) {
                            AlarmPrefs.log(this, "EXPENSE_DATES_UPDATE_SKIPPED no_uid")
                            result.success(false)
                        } else {
                            AlarmPrefs.setActiveUid(this, uid)
                            val saved = AlarmPrefs.saveExpenseDates(this, uid, dates.toSet())
                            val today = AlarmPrefs.todayKey()
                            AlarmPrefs.log(
                                this,
                                "EXPENSE_DATES_UPDATE uid=$uid count=${dates.size} today=$today " +
                                    "hasExpenseToday=${dates.contains(today)} committed=$saved",
                            )
                            result.success(saved)
                        }
                    }

                    "clearActiveUser" -> {
                        AlarmPrefs.log(this, "CLEAR_ACTIVE_USER_REQUEST")
                        pendingAlarmPayload = null
                        AlarmScheduler.cancelAllAlarms(this)
                        stopAlarmService(reason = AlarmPrefs.HANDLED_DISMISSED)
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
                            AlarmPrefs.log(this, "AUDIO_PREVIEW_FAILED type=$soundType uri=$soundUri")
                            result.error(
                                "AUDIO_PREVIEW_FAILED",
                                "Could not play the selected audio.",
                                null,
                            )
                        }
                    }

                    "stopPreview" -> {
                        stopPreviewPlayer()
                        result.success(true)
                    }

                    "dismissAlarm" -> {
                        AlarmPrefs.log(this, "IN_APP_DISMISS_REQUEST")
                        pendingAlarmPayload = null
                        AlarmScheduler.cancelSnoozeAlarm(this)
                        AlarmPrefs.clearSnoozeState(this)
                        stopAlarmService(reason = AlarmPrefs.HANDLED_DISMISSED)
                        clearLockScreenFlags()
                        result.success(true)
                    }

                    "snoozeAlarm" -> {
                        val minutes = call.argument<Int>("minutes") ?: 10
                        val uid = call.argument<String>("uid")?.takeIf { it.isNotBlank() }
                            ?: AlarmPrefs.getActiveUid(this)
                            ?: "guest"
                        val soundType = call.argument<String>("soundType")
                            ?: AlarmPrefs.getSoundType(this, uid)
                        val soundUri = call.argument<String>("soundUri")
                            ?: AlarmPrefs.getSoundUri(this, uid)
                        val soundName = call.argument<String>("soundName")
                            ?: AlarmPrefs.getSoundName(this, uid)
                        val vibrationEnabled = call.argument<Boolean>("vibrationEnabled")
                            ?: AlarmPrefs.isVibrationEnabled(this, uid)

                        AlarmPrefs.log(
                            this,
                            "IN_APP_SNOOZE_REQUEST uid=$uid minutes=$minutes soundName=$soundName",
                        )
                        val outcome = AlarmScheduler.scheduleSnoozeAlarm(
                            context = this,
                            minutes = minutes,
                            uid = uid,
                            soundType = soundType,
                            soundUri = soundUri,
                            soundName = soundName,
                            vibrationEnabled = vibrationEnabled,
                        )
                        AlarmPrefs.log(
                            this,
                            "IN_APP_SNOOZE_RESULT scheduled=${outcome.scheduled} exact=${outcome.exact} " +
                                "verified=${outcome.verified} trigger=${outcome.triggerAtMillis}" +
                                "(${AlarmPrefs.formatLocalTime(outcome.triggerAtMillis)})",
                        )
                        pendingAlarmPayload = null
                        stopAlarmService(reason = AlarmPrefs.HANDLED_SNOOZED)
                        clearLockScreenFlags()
                        result.success(if (outcome.scheduled) outcome.triggerAtMillis else 0L)
                    }

                    "consumePendingAlarm" -> {
                        val payload = pendingAlarmPayload
                        pendingAlarmPayload = null
                        val response = when {
                            payload != null -> payload
                            AlarmPrefs.isPlaying(this) -> readCurrentAlarmPayload(this)
                            else -> null
                        }
                        AlarmPrefs.log(
                            this,
                            "CONSUME_PENDING_ALARM hasPayload=${payload != null} response=${response != null}",
                        )
                        result.success(response)
                    }

                    "getAlarmState" -> {
                        val prefs = AlarmPrefs.prefs(this)
                        result.success(
                            mapOf(
                                "isPlaying" to prefs.getBoolean(AlarmPrefs.KEY_IS_PLAYING, false),
                                "soundName" to (prefs.getString(
                                    AlarmPrefs.KEY_CURRENT_SOUND_NAME,
                                    "Default Alarm",
                                ) ?: "Default Alarm"),
                                "usedFallback" to prefs.getBoolean(
                                    AlarmPrefs.KEY_CURRENT_SOUND_FALLBACK,
                                    false,
                                ),
                                "isSnooze" to prefs.getBoolean(
                                    AlarmPrefs.KEY_CURRENT_IS_SNOOZE,
                                    false,
                                ),
                                "isOneTime" to prefs.getBoolean(
                                    AlarmPrefs.KEY_CURRENT_IS_ONE_TIME,
                                    false,
                                ),
                                "applyExpenseCheck" to prefs.getBoolean(
                                    AlarmPrefs.KEY_CURRENT_APPLY_EXPENSE_CHECK,
                                    false,
                                ),
                                "snoozeMinutes" to prefs.getInt(
                                    AlarmPrefs.KEY_CURRENT_SNOOZE_MINUTES,
                                    10,
                                ),
                                "triggerTimeMillis" to prefs.getLong(
                                    AlarmPrefs.KEY_CURRENT_TRIGGER_TIME,
                                    0L,
                                ),
                            ),
                        )
                    }

                    "getAlarmDiagnostics" -> {
                        result.success(buildDiagnostics())
                    }

                    "clearDiagnosticLog" -> {
                        AlarmPrefs.clearDiagnosticLog(this)
                        result.success(true)
                    }

                    "canScheduleExactAlarms" -> {
                        result.success(AlarmScheduler.canScheduleExactAlarms(this))
                    }

                    "openExactAlarmSettings" -> {
                        AlarmPrefs.log(this, "OPEN_EXACT_ALARM_SETTINGS")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            try {
                                val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                                    data = Uri.parse("package:$packageName")
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                startActivity(intent)
                            } catch (_: Exception) {
                                openAppDetailsSettings()
                            }
                        }
                        result.success(true)
                    }

                    "canUseFullScreenIntent" -> {
                        result.success(canUseFullScreenIntentEffective())
                    }

                    "openFullScreenIntentSettings" -> {
                        AlarmPrefs.log(this, "OPEN_FULL_SCREEN_INTENT_SETTINGS")
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            try {
                                val intent = Intent(Settings.ACTION_MANAGE_APP_USE_FULL_SCREEN_INTENT).apply {
                                    data = Uri.parse("package:$packageName")
                                    flags = Intent.FLAG_ACTIVITY_NEW_TASK
                                }
                                startActivity(intent)
                            } catch (_: Exception) {
                                openAppDetailsSettings()
                            }
                        } else {
                            openAppDetailsSettings()
                        }
                        result.success(true)
                    }

                    "openAppNotificationSettings" -> {
                        AlarmPrefs.log(this, "OPEN_APP_NOTIFICATION_SETTINGS")
                        try {
                            val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
                                putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                                flags = Intent.FLAG_ACTIVITY_NEW_TASK
                            }
                            startActivity(intent)
                        } catch (_: Exception) {
                            openAppDetailsSettings()
                        }
                        result.success(true)
                    }

                    "areNotificationsEnabled" -> {
                        result.success(NotificationManagerCompat.from(this).areNotificationsEnabled())
                    }

                    "isIgnoringBatteryOptimizations" -> {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
                            result.success(pm.isIgnoringBatteryOptimizations(packageName))
                        } else {
                            result.success(true)
                        }
                    }

                    "openBatteryOptimizationSettings" -> {
                        // Opens this app's system settings page where Battery usage /
                        // background activity can be set to Unrestricted.
                        AlarmPrefs.log(this, "OPEN_BATTERY_OPTIMIZATION_SETTINGS")
                        openAppDetailsSettings()
                        result.success(true)
                    }

                    else -> result.notImplemented()
                }
            } catch (e: Exception) {
                Log.e(AlarmPrefs.LOG_TAG, "MethodChannel error for ${call.method}", e)
                AlarmPrefs.log(
                    this,
                    "METHOD_CHANNEL_ERROR method=${call.method} ${e.javaClass.simpleName}: ${e.message}",
                )
                result.error("ALARM_NATIVE_ERROR", e.message ?: "Unexpected native alarm error", null)
            }
        }
    }

    private fun buildDiagnostics(): Map<String, Any> {
        val prefs = AlarmPrefs.prefs(this)
        val uid = AlarmPrefs.getActiveUid(this)
        val keyUid = uid ?: "guest"
        val alarmManager = getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val nextAlarmClock = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                alarmManager.nextAlarmClock?.triggerTime ?: 0L
            } else {
                0L
            }
        } catch (_: Exception) {
            0L
        }
        val canFullScreen = canUseFullScreenIntentEffective()
        val ignoringBattery = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            pm.isIgnoringBatteryOptimizations(packageName)
        } else {
            true
        }
        val notificationsEnabled = try {
            NotificationManagerCompat.from(this).areNotificationsEnabled()
        } catch (_: Exception) {
            false
        }
        val now = System.currentTimeMillis()
        return mapOf(
            "activeUid" to (uid ?: ""),
            "isPlaying" to AlarmPrefs.isPlaying(this),
            "enabled" to AlarmPrefs.isEnabled(this, keyUid),
            "hour" to AlarmPrefs.getHour(this, keyUid),
            "minute" to AlarmPrefs.getMinute(this, keyUid),
            "repeatMode" to AlarmPrefs.getRepeatMode(this, keyUid),
            "onceAtMillis" to AlarmPrefs.getOnceAtMillis(this, keyUid),
            "soundType" to AlarmPrefs.getSoundType(this, keyUid),
            "soundUri" to AlarmPrefs.getSoundUri(this, keyUid),
            "soundName" to AlarmPrefs.getSoundName(this, keyUid),
            "snoozeMinutes" to AlarmPrefs.getSnoozeMinutes(this, keyUid),
            "vibrationEnabled" to AlarmPrefs.isVibrationEnabled(this, keyUid),
            "todayKey" to AlarmPrefs.todayKey(),
            "hasExpenseToday" to AlarmPrefs.hasExpenseToday(this, keyUid),
            "expenseDatesCount" to AlarmPrefs.getExpenseDates(this, keyUid).size,
            "timezone" to TimeZone.getDefault().id,
            "nowMillis" to now,
            "scheduledTriggerAt" to AlarmPrefs.getScheduledTriggerAt(this),
            "scheduledExact" to AlarmPrefs.isScheduledExact(this),
            "scheduledMode" to AlarmPrefs.getScheduleMode(this),
            "scheduledUid" to AlarmPrefs.getScheduledUid(this),
            "scheduledSetAt" to AlarmPrefs.getScheduledSetAt(this),
            "dailyPendingIntentExists" to AlarmScheduler.isDailyAlarmRegistered(this),
            "snoozePendingIntentExists" to AlarmScheduler.isSnoozeAlarmRegistered(this),
            "snoozeTriggerAt" to AlarmPrefs.getSnoozeTriggerAt(this),
            "nextAlarmClockTrigger" to nextAlarmClock,
            "canScheduleExactAlarms" to AlarmScheduler.canScheduleExactAlarms(this),
            "canUseFullScreenIntent" to canFullScreen,
            "fullScreenIntentAppOpMode" to fullScreenIntentAppOpModeName(),
            "notificationsEnabled" to notificationsEnabled,
            "ignoringBatteryOptimizations" to ignoringBattery,
            "lastHandledTrigger" to prefs.getLong(AlarmPrefs.KEY_LAST_HANDLED_TRIGGER, 0L),
            "lastHandledAction" to (prefs.getString(AlarmPrefs.KEY_LAST_HANDLED_ACTION, "") ?: ""),
            "playingSoundName" to (prefs.getString(AlarmPrefs.KEY_CURRENT_SOUND_NAME, "") ?: ""),
            "playingUsedFallback" to prefs.getBoolean(AlarmPrefs.KEY_CURRENT_SOUND_FALLBACK, false),
            "diagnosticLog" to AlarmPrefs.getDiagnosticLog(this),
        )
    }

    private fun readCurrentAlarmPayload(context: Context): Map<String, Any> {
        val prefs = AlarmPrefs.prefs(context)
        return mapOf(
            "soundName" to (prefs.getString(
                AlarmPrefs.KEY_CURRENT_SOUND_NAME,
                "Default Alarm",
            ) ?: "Default Alarm"),
            "usedFallback" to prefs.getBoolean(AlarmPrefs.KEY_CURRENT_SOUND_FALLBACK, false),
            "snoozeMinutes" to prefs.getInt(AlarmPrefs.KEY_CURRENT_SNOOZE_MINUTES, 10),
            "triggerTimeMillis" to prefs.getLong(
                AlarmPrefs.KEY_CURRENT_TRIGGER_TIME,
                System.currentTimeMillis(),
            ),
            "isSnooze" to prefs.getBoolean(AlarmPrefs.KEY_CURRENT_IS_SNOOZE, false),
            "isOneTime" to prefs.getBoolean(AlarmPrefs.KEY_CURRENT_IS_ONE_TIME, false),
            "applyExpenseCheck" to prefs.getBoolean(
                AlarmPrefs.KEY_CURRENT_APPLY_EXPENSE_CHECK,
                false,
            ),
        )
    }

    private fun handleAlarmIntent(intent: Intent?) {
        if (intent?.getBooleanExtra(AlarmPrefs.EXTRA_LAUNCH_ALARM, false) != true) return

        AlarmPrefs.log(
            this,
            "ALARM_UI_INTENT soundName=${intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_NAME) ?: "-"} " +
                "trigger=${intent.getLongExtra(AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS, 0L)} " +
                "isPlaying=${AlarmPrefs.isPlaying(this)}",
        )
        enableLockScreenFlags()

        val prefs = AlarmPrefs.prefs(this)
        val payload = mapOf<String, Any>(
            "soundName" to (intent.getStringExtra(AlarmPrefs.EXTRA_SOUND_NAME)
                ?: prefs.getString(AlarmPrefs.KEY_CURRENT_SOUND_NAME, "Default Alarm")
                ?: "Default Alarm"),
            "usedFallback" to intent.getBooleanExtra(
                AlarmPrefs.EXTRA_USED_FALLBACK,
                prefs.getBoolean(AlarmPrefs.KEY_CURRENT_SOUND_FALLBACK, false),
            ),
            "snoozeMinutes" to intent.getIntExtra(
                AlarmPrefs.EXTRA_SNOOZE_MINUTES,
                prefs.getInt(AlarmPrefs.KEY_CURRENT_SNOOZE_MINUTES, 10),
            ),
            "triggerTimeMillis" to intent.getLongExtra(
                AlarmPrefs.EXTRA_TRIGGER_TIME_MILLIS,
                System.currentTimeMillis(),
            ),
            "isSnooze" to intent.getBooleanExtra(
                AlarmPrefs.EXTRA_IS_SNOOZE,
                prefs.getBoolean(AlarmPrefs.KEY_CURRENT_IS_SNOOZE, false),
            ),
            "isOneTime" to intent.getBooleanExtra(
                AlarmPrefs.EXTRA_IS_ONE_TIME,
                prefs.getBoolean(AlarmPrefs.KEY_CURRENT_IS_ONE_TIME, false),
            ),
            "applyExpenseCheck" to intent.getBooleanExtra(
                AlarmPrefs.EXTRA_APPLY_EXPENSE_CHECK,
                prefs.getBoolean(AlarmPrefs.KEY_CURRENT_APPLY_EXPENSE_CHECK, false),
            ),
        )

        // Prevent re-triggering on configuration change
        intent.removeExtra(AlarmPrefs.EXTRA_LAUNCH_ALARM)

        // Keep the payload so Flutter can consume it even if the Dart handler is not
        // attached yet (cold start), and also notify immediately when possible.
        pendingAlarmPayload = payload
        alarmChannel?.invokeMethod("onAlarmTriggered", payload)
    }

    private fun getFullScreenIntentAppOpMode(): Int {
        return try {
            val appOps = getSystemService(Context.APP_OPS_SERVICE) as AppOpsManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                appOps.unsafeCheckOpNoThrow(
                    FULL_SCREEN_INTENT_APP_OP,
                    Process.myUid(),
                    packageName,
                )
            } else {
                @Suppress("DEPRECATION")
                appOps.checkOpNoThrow(
                    FULL_SCREEN_INTENT_APP_OP,
                    Process.myUid(),
                    packageName,
                )
            }
        } catch (_: Exception) {
            AppOpsManager.MODE_ERRORED
        }
    }

    private fun fullScreenIntentAppOpModeName(): String {
        return when (getFullScreenIntentAppOpMode()) {
            AppOpsManager.MODE_ALLOWED -> "allowed"
            AppOpsManager.MODE_IGNORED -> "ignored"
            AppOpsManager.MODE_ERRORED -> "errored"
            AppOpsManager.MODE_DEFAULT -> "default"
            AppOpsManager.MODE_FOREGROUND -> "foreground"
            else -> "unknown"
        }
    }

    /**
     * NotificationManager.canUseFullScreenIntent() alone can return true while the
     * underlying USE_FULL_SCREEN_INTENT app-op is still MODE_DEFAULT, and in that
     * state Android 14+ rejects the full-screen intent when the notification is
     * actually posted (observed on Android 16/17 when the installer did not
     * pre-grant full-screen notifications). Require the explicit app-op grant so
     * the UI never claims lock-screen take-over works when it will be blocked.
     */
    private fun canUseFullScreenIntentEffective(): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.UPSIDE_DOWN_CAKE) return true
        val nmAllowed = try {
            (getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .canUseFullScreenIntent()
        } catch (_: Exception) {
            false
        }
        if (!nmAllowed) return false
        return getFullScreenIntentAppOpMode() == AppOpsManager.MODE_ALLOWED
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

    private fun stopAlarmService(reason: String) {
        val wasPlaying = AlarmPrefs.isPlaying(this)
        AlarmPrefs.log(this, "STOP_ALARM_SERVICE reason=$reason wasPlaying=$wasPlaying")
        // Only hand a reason to the service when it is actually active; it consumes
        // this in onDestroy() to distinguish Dismiss from Snooze.
        AlarmRuntime.pendingStopReason = if (wasPlaying) reason else null
        val stopIntent = Intent(this, AlarmForegroundService::class.java).apply {
            action = AlarmPrefs.ACTION_STOP_SERVICE
        }
        stopService(stopIntent)
        AlarmPrefs.setPlayingState(this, playing = false)
        try {
            NotificationManagerCompat.from(this)
                .cancel(AlarmPrefs.FALLBACK_NOTIFICATION_ID)
        } catch (_: Exception) {
        }
    }

    private fun openAppDetailsSettings() {
        try {
            val intent = Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.parse("package:$packageName"),
            ).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK
            }
            startActivity(intent)
        } catch (_: Exception) {
        }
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

        var filePath: String? = null
        val uri: Uri? = when {
            soundUriString.isBlank() || soundType == "default" ->
                RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                    ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
            soundType == "file" -> {
                val file = File(soundUriString)
                if (file.exists() && file.canRead()) {
                    filePath = file.absolutePath
                    Uri.fromFile(file)
                } else {
                    null
                }
            }
            else -> try {
                Uri.parse(soundUriString)
            } catch (_: Exception) {
                null
            }
        }
        if (uri == null && filePath == null) return false
        val dataUri: Uri = uri ?: Uri.fromFile(File(filePath!!))

        return try {
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build(),
                )
                if (filePath != null) {
                    setDataSource(filePath)
                } else {
                    setDataSource(this@MainActivity, dataUri)
                }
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
            AlarmPrefs.log(this, "AUDIO_PREVIEW_STARTED type=$soundType target=${filePath ?: dataUri.toString()}")
            true
        } catch (e: Exception) {
            AlarmPrefs.log(
                this,
                "AUDIO_PREVIEW_FAILED type=$soundType target=${filePath ?: dataUri.toString()} " +
                    "${e.javaClass.simpleName}: ${e.message}",
            )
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
        AlarmPrefs.log(this, "MAIN_ACTIVITY_ON_DESTROY")
        try {
            unregisterReceiver(alarmFinishedReceiver)
        } catch (_: Exception) {
        }
        stopPreviewPlayer()
        super.onDestroy()
    }
}
