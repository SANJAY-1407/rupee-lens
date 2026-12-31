 import 'dart:async';
import 'dart:io';

import 'package:file_picker/file_picker.dart';
import 'package:firebase_auth/firebase_auth.dart';
import 'package:flutter/foundation.dart' show kIsWeb, defaultTargetPlatform, TargetPlatform;
import 'package:flutter/material.dart';
import 'package:flutter/services.dart';
import 'package:path_provider/path_provider.dart';
import 'package:shared_preferences/shared_preferences.dart';

import 'expense_service.dart';

enum AlarmSoundType {
  defaultSound('default'),
  ringtone('ringtone'),
  file('file');

  final String value;
  const AlarmSoundType(this.value);

  static AlarmSoundType fromValue(String? raw) {
    switch (raw) {
      case 'ringtone':
        return AlarmSoundType.ringtone;
      case 'file':
        return AlarmSoundType.file;
      default:
        return AlarmSoundType.defaultSound;
    }
  }
}

enum AlarmRepeatMode {
  daily('daily'),
  once('once');

  final String value;
  const AlarmRepeatMode(this.value);

  static AlarmRepeatMode fromValue(String? raw) {
    return raw == 'once' ? AlarmRepeatMode.once : AlarmRepeatMode.daily;
  }
}

const Object _unsetOnceDateTime = Object();

class AlarmSettingsData {
  final bool enabled;
  final int hour;
  final int minute;
  final AlarmSoundType soundType;
  final String soundUri;
  final String soundName;
  final int snoozeMinutes;
  final AlarmRepeatMode repeatMode;
  final DateTime? onceDateTime;
  final bool vibrationEnabled;

  const AlarmSettingsData({
    required this.enabled,
    required this.hour,
    required this.minute,
    required this.soundType,
    required this.soundUri,
    required this.soundName,
    required this.snoozeMinutes,
    required this.repeatMode,
    required this.onceDateTime,
    required this.vibrationEnabled,
  });

  AlarmSettingsData copyWith({
    bool? enabled,
    int? hour,
    int? minute,
    AlarmSoundType? soundType,
    String? soundUri,
    String? soundName,
    int? snoozeMinutes,
    AlarmRepeatMode? repeatMode,
    Object? onceDateTime = _unsetOnceDateTime,
    bool? vibrationEnabled,
  }) {
    return AlarmSettingsData(
      enabled: enabled ?? this.enabled,
      hour: hour ?? this.hour,
      minute: minute ?? this.minute,
      soundType: soundType ?? this.soundType,
      soundUri: soundUri ?? this.soundUri,
      soundName: soundName ?? this.soundName,
      snoozeMinutes: snoozeMinutes ?? this.snoozeMinutes,
      repeatMode: repeatMode ?? this.repeatMode,
      onceDateTime: identical(onceDateTime, _unsetOnceDateTime)
          ? this.onceDateTime
          : onceDateTime as DateTime?,
      vibrationEnabled: vibrationEnabled ?? this.vibrationEnabled,
    );
  }

  static const defaults = AlarmSettingsData(
    enabled: false,
    hour: 20,
    minute: 0,
    soundType: AlarmSoundType.defaultSound,
    soundUri: '',
    soundName: 'Default Alarm',
    snoozeMinutes: 10,
    repeatMode: AlarmRepeatMode.daily,
    onceDateTime: null,
    vibrationEnabled: true,
  );
}

class SystemRingtone {
  final String title;
  final String uri;
  final String category;

  const SystemRingtone({
    required this.title,
    required this.uri,
    required this.category,
  });
}

class AlarmTriggerPayload {
  final String soundName;
  final bool usedFallback;
  final bool isSnooze;
  final bool isOneTime;
  final bool applyExpenseCheck;
  final int snoozeMinutes;
  final DateTime triggerTime;

  const AlarmTriggerPayload({
    required this.soundName,
    required this.usedFallback,
    required this.isSnooze,
    required this.isOneTime,
    required this.applyExpenseCheck,
    required this.snoozeMinutes,
    required this.triggerTime,
  });

  factory AlarmTriggerPayload.fromMap(Map<dynamic, dynamic> map) {
    final millis = (map['triggerTimeMillis'] as num?)?.toInt();
    return AlarmTriggerPayload(
      soundName: (map['soundName'] as String?)?.isNotEmpty == true
          ? map['soundName'] as String
          : 'Default Alarm',
      usedFallback: map['usedFallback'] == true,
      isSnooze: map['isSnooze'] == true,
      isOneTime: map['isOneTime'] == true,
      applyExpenseCheck: map['applyExpenseCheck'] == true,
      snoozeMinutes: (map['snoozeMinutes'] as num?)?.toInt() ?? 10,
      triggerTime: millis != null && millis > 0
          ? DateTime.fromMillisecondsSinceEpoch(millis)
          : DateTime.now(),
    );
  }
}

class AlarmScheduleResult {
  final bool scheduled;
  final bool exact;
  final DateTime? triggerTime;

  const AlarmScheduleResult({
    required this.scheduled,
    required this.exact,
    this.triggerTime,
  });
}

class AlarmService {
  static const MethodChannel _channel = MethodChannel('com.sanjay.rupee_lens/alarm');

  static bool get _isAndroid =>
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;

  static final ValueNotifier<bool> isPreviewPlaying = ValueNotifier(false);

  /// Bumped whenever the native alarm starts ringing or finishes (dismissed,
  /// snoozed or stopped externally). The settings card listens to this so its
  /// compact summary never stays stuck on a stale "Ringing now" state.
  static final ValueNotifier<int> alarmEvents = ValueNotifier<int>(0);

  static bool _isInitialized = false;
  static void Function(AlarmTriggerPayload payload)? _onAlarmTriggered;
  static void Function()? _onAlarmFinished;

  static String get _uidSuffix {
    final uid = FirebaseAuth.instance.currentUser?.uid;
    return (uid == null || uid.isEmpty) ? 'guest' : uid;
  }

  static String? get _currentUid => FirebaseAuth.instance.currentUser?.uid;

  /// Account key used by the native alarm store ("guest" or the Firebase UID).
  static String get currentAccountKey => _uidSuffix;

  static const String _legacyMigrationKey = 'alarm_legacy_migrated_to';

  static String _key(String base) => '${base}_$_uidSuffix';

  static String formatDateKey(DateTime date) {
    final local = date.toLocal();
    final y = local.year.toString().padLeft(4, '0');
    final m = local.month.toString().padLeft(2, '0');
    final d = local.day.toString().padLeft(2, '0');
    return '$y-$m-$d';
  }

  static Future<void> initialize({
    void Function(AlarmTriggerPayload payload)? onAlarmTriggered,
    void Function()? onAlarmFinished,
  }) async {
    if (onAlarmTriggered != null) {
      _onAlarmTriggered = onAlarmTriggered;
    }
    if (onAlarmFinished != null) {
      _onAlarmFinished = onAlarmFinished;
    }

    if (!_isAndroid || _isInitialized) return;
    _isInitialized = true;

    _channel.setMethodCallHandler((call) async {
      switch (call.method) {
        case 'onPreviewCompleted':
          isPreviewPlaying.value = false;
          break;
        case 'onAlarmTriggered':
          final args = call.arguments;
          if (args is Map) {
            final payload = AlarmTriggerPayload.fromMap(args);
            _handleIncomingTrigger(payload);
          }
          break;
        case 'onAlarmFinished':
          alarmEvents.value++;
          _onAlarmFinished?.call();
          break;
      }
    });
  }

  static void _handleIncomingTrigger(AlarmTriggerPayload payload) {
    // The expense condition is evaluated authoritatively on the native side using
    // the active account's persisted expense dates, so it works even when the
    // Flutter engine (and Hive) is not running. Do not re-check a potentially
    // stale local Hive box here.
    alarmEvents.value++;
    _onAlarmTriggered?.call(payload);
  }

  static Future<AlarmTriggerPayload?> consumePendingAlarm() async {
    if (!_isAndroid) return null;
    try {
      final result = await _channel.invokeMethod<dynamic>('consumePendingAlarm');
      if (result is Map) {
        return AlarmTriggerPayload.fromMap(result);
      }
    } catch (_) {
      // Ignore if native side has no pending alarm
    }
    return null;
  }

  static Future<AlarmSettingsData> loadSettings() async {
    final prefs = await SharedPreferences.getInstance();

    // Legacy (pre-account-scoping) global reminder keys may only be migrated
    // once into the account that is active immediately after the upgrade. After
    // that, accounts without their own scoped keys start disabled so one
    // account's reminder can never be inherited by another account on the
    // same device.
    final hasScopedEnabled = prefs.containsKey(_key('alarm_enabled'));
    final legacyAlreadyMigrated =
        prefs.getString(_legacyMigrationKey) != null;
    final allowLegacy = !hasScopedEnabled && !legacyAlreadyMigrated;

    var enabled = hasScopedEnabled
        ? (prefs.getBool(_key('alarm_enabled')) ?? false)
        : (allowLegacy ? (prefs.getBool('daily_reminder_enabled') ?? false) : false);

    final hour = prefs.getInt(_key('alarm_hour')) ??
        (allowLegacy ? prefs.getInt('daily_reminder_hour') : null) ??
        20;
    final minute = prefs.getInt(_key('alarm_minute')) ??
        (allowLegacy ? prefs.getInt('daily_reminder_minute') : null) ??
        0;

    final soundType = AlarmSoundType.fromValue(
      prefs.getString(_key('alarm_sound_type')),
    );
    final soundUri = prefs.getString(_key('alarm_sound_uri')) ?? '';
    final soundName =
        prefs.getString(_key('alarm_sound_name')) ?? 'Default Alarm';
    final snoozeMinutes = prefs.getInt(_key('alarm_snooze_minutes')) ?? 10;
    final repeatMode = AlarmRepeatMode.fromValue(
      prefs.getString(_key('alarm_repeat_mode')),
    );
    final onceMillis = prefs.getInt(_key('alarm_once_millis')) ?? 0;
    final onceDateTime =
        onceMillis > 0 ? DateTime.fromMillisecondsSinceEpoch(onceMillis) : null;
    final vibrationEnabled =
        prefs.getBool(_key('alarm_vibration_enabled')) ?? true;

    if (allowLegacy) {
      // Persist the migrated values under this account's scoped keys and mark
      // legacy migration complete so other accounts start clean.
      await prefs.setBool(_key('alarm_enabled'), enabled);
      await prefs.setInt(_key('alarm_hour'), hour);
      await prefs.setInt(_key('alarm_minute'), minute);
      await prefs.setString(_legacyMigrationKey, _uidSuffix);
    }

    // A one-time alarm whose date/time has passed has already fired (or was missed
    // while the device was off). Never show it as still enabled/scheduled.
    if (enabled && repeatMode == AlarmRepeatMode.once) {
      if (onceDateTime == null || !onceDateTime.isAfter(DateTime.now())) {
        enabled = false;
        await prefs.setBool(_key('alarm_enabled'), false);
        if (!_isAndroid) {
          await prefs.setBool('daily_reminder_enabled', false);
        }
      }
    }

    return AlarmSettingsData(
      enabled: enabled,
      hour: hour,
      minute: minute,
      soundType: soundType,
      soundUri: soundUri,
      soundName: soundName,
      snoozeMinutes: snoozeMinutes,
      repeatMode: repeatMode,
      onceDateTime: onceDateTime,
      vibrationEnabled: vibrationEnabled,
    );
  }

  static Map<String, dynamic> _nativeSettingsArgs(
    AlarmSettingsData settings, {
    String? uid,
    bool preserveExisting = false,
  }) {
    return {
      // Always pass an explicit owner so native code never falls back to a stale
      // active UID from a previously signed-in account.
      'uid': uid ?? _currentUid ?? 'guest',
      'enabled': settings.enabled,
      'hour': settings.hour,
      'minute': settings.minute,
      'soundType': settings.soundType.value,
      'soundUri': settings.soundUri,
      'soundName': settings.soundName,
      'snoozeMinutes': settings.snoozeMinutes,
      'repeatMode': settings.repeatMode.value,
      'onceAtMillis': settings.onceDateTime?.millisecondsSinceEpoch ?? 0,
      'vibrationEnabled': settings.vibrationEnabled,
      'preserveExisting': preserveExisting,
    };
  }

  static Future<AlarmScheduleResult> saveAndSchedule(
    AlarmSettingsData settings, {
    bool preserveExisting = false,
  }) async {
    final prefs = await SharedPreferences.getInstance();

    await prefs.setBool(_key('alarm_enabled'), settings.enabled);
    await prefs.setInt(_key('alarm_hour'), settings.hour);
    await prefs.setInt(_key('alarm_minute'), settings.minute);
    await prefs.setString(_key('alarm_sound_type'), settings.soundType.value);
    await prefs.setString(_key('alarm_sound_uri'), settings.soundUri);
    await prefs.setString(_key('alarm_sound_name'), settings.soundName);
    await prefs.setInt(_key('alarm_snooze_minutes'), settings.snoozeMinutes);
    await prefs.setString(_key('alarm_repeat_mode'), settings.repeatMode.value);
    await prefs.setInt(
      _key('alarm_once_millis'),
      settings.onceDateTime?.millisecondsSinceEpoch ?? 0,
    );
    await prefs.setBool(
      _key('alarm_vibration_enabled'),
      settings.vibrationEnabled,
    );

    // Only the non-Android local-notification fallback still reads the legacy
    // global reminder keys. On Android they must never be written, otherwise the
    // last saved account's reminder could leak into another account on upgrade.
    if (!_isAndroid) {
      await prefs.setBool('daily_reminder_enabled', settings.enabled);
      await prefs.setInt('daily_reminder_hour', settings.hour);
      await prefs.setInt('daily_reminder_minute', settings.minute);
      return AlarmScheduleResult(scheduled: settings.enabled, exact: false);
    }

    await syncExpenseDatesFromLocal();

    final result = await _channel.invokeMapMethod<String, dynamic>(
      'saveAndScheduleAlarm',
      _nativeSettingsArgs(settings, preserveExisting: preserveExisting),
    );

    final millis = (result?['triggerAtMillis'] as num?)?.toInt() ?? 0;
    // A schedule only counts as successful when native AlarmManager confirmed it.
    final verified = result?['verified'] == true;
    final scheduled = result?['saved'] == true &&
        result?['scheduled'] == true &&
        verified;
    if (settings.enabled && !scheduled) {
      // Never leave Dart prefs claiming the alarm is ON when native scheduling
      // was not confirmed; otherwise the next screen/launch would show a
      // misleading "enabled" state that will never ring.
      await prefs.setBool(_key('alarm_enabled'), false);
    }
    return AlarmScheduleResult(
      scheduled: scheduled,
      exact: scheduled && result?['exact'] == true,
      triggerTime: millis > 0 ? DateTime.fromMillisecondsSinceEpoch(millis) : null,
    );
  }

  static Future<void> syncForCurrentUser() async {
    if (!_isAndroid) return;
    final uid = _currentUid;
    final settings = await loadSettings();

    if (uid == null || uid.isEmpty) {
      // Guest profile: keep its own alarm working instead of cancelling it on
      // every app launch. Native ensure mode preserves an already-valid alarm.
      try {
        final result = await _channel.invokeMapMethod<String, dynamic>(
          'saveAndScheduleAlarm',
          _nativeSettingsArgs(settings, uid: 'guest', preserveExisting: true),
        );
        await _reconcileNativeResult(settings, result);
      } catch (_) {
        // Native side unavailable; do not crash startup.
      }
      return;
    }

    await syncExpenseDatesFromLocal();

    // preserveExisting=true makes native keep an equivalent, still-pending alarm
    // (so opening the app near the alarm time cannot cancel an imminent ring) and
    // only reschedule when the stored schedule is missing, stale or needs exact
    // mode. Disabled sync only cancels the daily alarm and preserves pending snoozes.
    try {
      final result = await _channel.invokeMapMethod<String, dynamic>(
        'saveAndScheduleAlarm',
        _nativeSettingsArgs(settings, uid: uid, preserveExisting: true),
      );
      await _reconcileNativeResult(settings, result);
    } catch (_) {
      // Native side unavailable; do not crash startup.
    }
  }

  /// Keeps Dart preferences honest when native scheduling refuses a saved
  /// configuration (for example a one-time alarm that already fired and was
  /// consumed natively while the app was terminated). Without this the card
  /// would keep showing "Enabled" for an alarm that can never fire again.
  static Future<void> _reconcileNativeResult(
    AlarmSettingsData settings,
    Map<String, dynamic>? result,
  ) async {
    if (!settings.enabled || result == null) return;
    final verified = result['verified'] == true;
    final scheduled = result['scheduled'] == true;
    final mode = result['mode']?.toString() ?? '';
    if (verified && scheduled) return;
    if (mode == 'one_time_past' || mode == 'failed' || mode == 'persist_failed') {
      final prefs = await SharedPreferences.getInstance();
      await prefs.setBool(_key('alarm_enabled'), false);
    }
  }

  static Future<void> syncExpenseDatesFromLocal() async {
    if (!_isAndroid) return;
    final uid = _currentUid;
    if (uid == null || uid.isEmpty) return;

    try {
      final dates = ExpenseService.getExpenses()
          .map((e) => formatDateKey(e.date))
          .toSet()
          .toList();

      await _channel.invokeMethod('updateExpenseDates', {
        'uid': uid,
        'dates': dates,
      });
    } catch (_) {
      // Avoid crashing expense operations if channel isn't ready
    }
  }

  static Future<void> clearActiveUser() async {
    if (!_isAndroid) return;
    isPreviewPlaying.value = false;
    try {
      await _channel.invokeMethod('clearActiveUser');
    } catch (_) {
      // Ignore during shutdown/sign-out
    }
  }

  static Future<void> cancelAlarm() async {
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('cancelAlarm');
    } catch (_) {
      // Ignore cancel errors
    }
  }

  static Future<List<SystemRingtone>> getSystemRingtones() async {
    if (!_isAndroid) return [];
    try {
      final raw = await _channel.invokeListMethod<dynamic>('getSystemRingtones');
      if (raw == null) return [];
      return raw.whereType<Map>().map((item) {
        return SystemRingtone(
          title: (item['title'] as String?) ?? 'Ringtone',
          uri: (item['uri'] as String?) ?? '',
          category: (item['category'] as String?) ?? 'Ringtone',
        );
      }).where((r) => r.uri.isNotEmpty).toList();
    } catch (_) {
      return [];
    }
  }

  /// Picks an audio file via the existing `file_picker` plugin and copies it
  /// into app-internal persistent storage so scoped storage / cache clears
  /// do not break future alarm playback.
  static Future<({String path, String name})?> pickAndPersistAudioFile() async {
    final result = await FilePicker.platform.pickFiles(
      type: FileType.audio,
      allowMultiple: false,
      withData: false,
    );

    if (result == null || result.files.isEmpty) {
      return null;
    }

    final picked = result.files.single;
    final sourcePath = picked.path;
    if (sourcePath == null || sourcePath.isEmpty) {
      throw Exception('Selected audio file is not accessible.');
    }

    final sourceFile = File(sourcePath);
    if (!await sourceFile.exists()) {
      throw Exception('Selected audio file could not be found.');
    }

    final supportDir = await getApplicationSupportDirectory();
    final alarmDir = Directory('${supportDir.path}/alarm_sounds');
    if (!await alarmDir.exists()) {
      await alarmDir.create(recursive: true);
    }

    final originalName = picked.name.isNotEmpty
        ? picked.name
        : sourcePath.split(RegExp(r'[/\\]')).last;
    final sanitizedName = originalName.replaceAll(RegExp(r'[^a-zA-Z0-9._-]'), '_');
    final targetPath = '${alarmDir.path}/${_uidSuffix}_$sanitizedName';

    await sourceFile.copy(targetPath);

    return (
      path: targetPath,
      name: originalName,
    );
  }

  static Future<bool> isSoundAvailable(AlarmSettingsData settings) async {
    if (settings.soundType != AlarmSoundType.file) return true;
    if (settings.soundUri.isEmpty) return false;
    try {
      return await File(settings.soundUri).exists();
    } catch (_) {
      return false;
    }
  }

  static Future<void> previewSound({
    required AlarmSoundType soundType,
    required String soundUri,
  }) async {
    if (!_isAndroid) return;
    await stopPreview();
    await _channel.invokeMethod('previewSound', {
      'soundType': soundType.value,
      'soundUri': soundUri,
    });
    isPreviewPlaying.value = true;
  }

  static Future<void> stopPreview() async {
    isPreviewPlaying.value = false;
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('stopPreview');
    } catch (_) {
      // Ignore stop preview errors
    }
  }

  static Future<void> dismissAlarm() async {
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('dismissAlarm');
    } catch (_) {
      // Ignore dismiss errors
    }
  }

  static Future<DateTime?> snoozeAlarm({required int minutes}) async {
    if (!_isAndroid) return null;
    final settings = await loadSettings();
    final millis = await _channel.invokeMethod<num>('snoozeAlarm', {
      'uid': _currentUid,
      'minutes': minutes,
      'soundType': settings.soundType.value,
      'soundUri': settings.soundUri,
      'soundName': settings.soundName,
      'vibrationEnabled': settings.vibrationEnabled,
    });
    if (millis != null && millis > 0) {
      return DateTime.fromMillisecondsSinceEpoch(millis.toInt());
    }
    return null;
  }

  static Future<bool> canScheduleExactAlarms() async {
    if (!_isAndroid) return true;
    try {
      return await _channel.invokeMethod<bool>('canScheduleExactAlarms') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> openExactAlarmSettings() async {
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('openExactAlarmSettings');
    } catch (_) {}
  }

  static Future<bool> canUseFullScreenIntent() async {
    if (!_isAndroid) return true;
    try {
      return await _channel.invokeMethod<bool>('canUseFullScreenIntent') ?? false;
    } catch (_) {
      return false;
    }
  }

  static Future<void> openFullScreenIntentSettings() async {
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('openFullScreenIntentSettings');
    } catch (_) {}
  }

  static Future<Map<String, dynamic>?> getAlarmDiagnostics() async {
    if (!_isAndroid) return null;
    try {
      return await _channel.invokeMapMethod<String, dynamic>('getAlarmDiagnostics');
    } catch (_) {
      return null;
    }
  }

  static Future<void> clearDiagnosticLog() async {
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('clearDiagnosticLog');
    } catch (_) {}
  }

  static Future<void> openAppNotificationSettings() async {
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('openAppNotificationSettings');
    } catch (_) {}
  }

  static Future<bool> areNotificationsEnabled() async {
    if (!_isAndroid) return true;
    try {
      return await _channel.invokeMethod<bool>('areNotificationsEnabled') ?? true;
    } catch (_) {
      return true;
    }
  }

  static Future<bool> isIgnoringBatteryOptimizations() async {
    if (!_isAndroid) return true;
    try {
      return await _channel.invokeMethod<bool>('isIgnoringBatteryOptimizations') ?? true;
    } catch (_) {
      return true;
    }
  }

  static Future<void> openBatteryOptimizationSettings() async {
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('openBatteryOptimizationSettings');
    } catch (_) {}
  }
}
