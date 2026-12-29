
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

class AlarmSettingsData {
  final bool enabled;
  final int hour;
  final int minute;
  final AlarmSoundType soundType;
  final String soundUri;
  final String soundName;
  final int snoozeMinutes;

  const AlarmSettingsData({
    required this.enabled,
    required this.hour,
    required this.minute,
    required this.soundType,
    required this.soundUri,
    required this.soundName,
    required this.snoozeMinutes,
  });

  AlarmSettingsData copyWith({
    bool? enabled,
    int? hour,
    int? minute,
    AlarmSoundType? soundType,
    String? soundUri,
    String? soundName,
    int? snoozeMinutes,
  }) {
    return AlarmSettingsData(
      enabled: enabled ?? this.enabled,
      hour: hour ?? this.hour,
      minute: minute ?? this.minute,
      soundType: soundType ?? this.soundType,
      soundUri: soundUri ?? this.soundUri,
      soundName: soundName ?? this.soundName,
      snoozeMinutes: snoozeMinutes ?? this.snoozeMinutes,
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
  final bool isTest;
  final int snoozeMinutes;
  final DateTime triggerTime;

  const AlarmTriggerPayload({
    required this.soundName,
    required this.usedFallback,
    required this.isTest,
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
      isTest: map['isTest'] == true,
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
  static bool _isInitialized = false;
  static void Function(AlarmTriggerPayload payload)? _onAlarmTriggered;

  static String get _uidSuffix {
    final uid = FirebaseAuth.instance.currentUser?.uid;
    return (uid == null || uid.isEmpty) ? 'guest' : uid;
  }

  static String? get _currentUid => FirebaseAuth.instance.currentUser?.uid;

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
  }) async {
    if (onAlarmTriggered != null) {
      _onAlarmTriggered = onAlarmTriggered;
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
      }
    });
  }

  static void _handleIncomingTrigger(AlarmTriggerPayload payload) {
    // Double-check live Hive box when app is already open (skip for test alarms)
    if (!payload.isTest && ExpenseService.hasExpenseForDate(DateTime.now())) {
      unawaited(dismissAlarm());
      return;
    }
    _onAlarmTriggered?.call(payload);
  }

  static Future<AlarmTriggerPayload?> consumePendingAlarm() async {
    if (!_isAndroid) return null;
    try {
      final result = await _channel.invokeMethod<dynamic>('consumePendingAlarm');
      if (result is Map) {
        final payload = AlarmTriggerPayload.fromMap(result);
        if (!payload.isTest && ExpenseService.hasExpenseForDate(DateTime.now())) {
          await dismissAlarm();
          return null;
        }
        return payload;
      }
    } catch (_) {
      // Ignore if native side has no pending alarm
    }
    return null;
  }

  static Future<AlarmSettingsData> loadSettings() async {
    final prefs = await SharedPreferences.getInstance();

    // Migrate legacy global reminder keys once if user has no per-account settings yet
    final hasScopedEnabled = prefs.containsKey(_key('alarm_enabled'));
    final enabled = hasScopedEnabled
        ? (prefs.getBool(_key('alarm_enabled')) ?? false)
        : (prefs.getBool('daily_reminder_enabled') ?? false);

    final hour = prefs.getInt(_key('alarm_hour')) ??
        prefs.getInt('daily_reminder_hour') ??
        20;
    final minute = prefs.getInt(_key('alarm_minute')) ??
        prefs.getInt('daily_reminder_minute') ??
        0;

    final soundType = AlarmSoundType.fromValue(
      prefs.getString(_key('alarm_sound_type')),
    );
    final soundUri = prefs.getString(_key('alarm_sound_uri')) ?? '';
    final soundName =
        prefs.getString(_key('alarm_sound_name')) ?? 'Default Alarm';
    final snoozeMinutes = prefs.getInt(_key('alarm_snooze_minutes')) ?? 10;

    return AlarmSettingsData(
      enabled: enabled,
      hour: hour,
      minute: minute,
      soundType: soundType,
      soundUri: soundUri,
      soundName: soundName,
      snoozeMinutes: snoozeMinutes,
    );
  }

  static Future<AlarmScheduleResult> saveAndSchedule(
    AlarmSettingsData settings,
  ) async {
    final prefs = await SharedPreferences.getInstance();

    await prefs.setBool(_key('alarm_enabled'), settings.enabled);
    await prefs.setInt(_key('alarm_hour'), settings.hour);
    await prefs.setInt(_key('alarm_minute'), settings.minute);
    await prefs.setString(_key('alarm_sound_type'), settings.soundType.value);
    await prefs.setString(_key('alarm_sound_uri'), settings.soundUri);
    await prefs.setString(_key('alarm_sound_name'), settings.soundName);
    await prefs.setInt(_key('alarm_snooze_minutes'), settings.snoozeMinutes);

    // Keep legacy keys in sync so any legacy reader stays consistent
    await prefs.setBool('daily_reminder_enabled', settings.enabled);
    await prefs.setInt('daily_reminder_hour', settings.hour);
    await prefs.setInt('daily_reminder_minute', settings.minute);

    if (!_isAndroid) {
      return AlarmScheduleResult(scheduled: settings.enabled, exact: false);
    }

    await syncExpenseDatesFromLocal();

    final result = await _channel.invokeMapMethod<String, dynamic>(
      'saveAndScheduleAlarm',
      {
        'uid': _currentUid,
        'enabled': settings.enabled,
        'hour': settings.hour,
        'minute': settings.minute,
        'soundType': settings.soundType.value,
        'soundUri': settings.soundUri,
        'soundName': settings.soundName,
        'snoozeMinutes': settings.snoozeMinutes,
      },
    );

    final millis = (result?['triggerAtMillis'] as num?)?.toInt() ?? 0;
    return AlarmScheduleResult(
      scheduled: result?['scheduled'] == true,
      exact: result?['exact'] == true,
      triggerTime: millis > 0 ? DateTime.fromMillisecondsSinceEpoch(millis) : null,
    );
  }

  static Future<void> syncForCurrentUser() async {
    if (!_isAndroid) return;
    final uid = _currentUid;
    if (uid == null || uid.isEmpty) {
      await clearActiveUser();
      return;
    }

    final settings = await loadSettings();
    await syncExpenseDatesFromLocal();
    await _channel.invokeMethod('saveAndScheduleAlarm', {
      'uid': uid,
      'enabled': settings.enabled,
      'hour': settings.hour,
      'minute': settings.minute,
      'soundType': settings.soundType.value,
      'soundUri': settings.soundUri,
      'soundName': settings.soundName,
      'snoozeMinutes': settings.snoozeMinutes,
    });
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

  static Future<void> triggerTestAlarm(AlarmSettingsData settings) async {
    if (!_isAndroid) return;
    await stopPreview();
    await _channel.invokeMethod('triggerTestAlarm', {
      'uid': _currentUid,
      'soundType': settings.soundType.value,
      'soundUri': settings.soundUri,
      'soundName': settings.soundName,
      'snoozeMinutes': settings.snoozeMinutes,
    });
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
      'minutes': minutes,
      'soundType': settings.soundType.value,
      'soundUri': settings.soundUri,
      'soundName': settings.soundName,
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
      return await _channel.invokeMethod<bool>('canUseFullScreenIntent') ?? true;
    } catch (_) {
      return true;
    }
  }

  static Future<void> openFullScreenIntentSettings() async {
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('openFullScreenIntentSettings');
    } catch (_) {}
  }

  static Future<void> openAppNotificationSettings() async {
    if (!_isAndroid) return;
    try {
      await _channel.invokeMethod('openAppNotificationSettings');
    } catch (_) {}
  }
}
