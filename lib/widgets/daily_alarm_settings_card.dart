import 'dart:ui';

import 'package:flutter/foundation.dart'
    show kIsWeb, defaultTargetPlatform, TargetPlatform;
import 'package:flutter/material.dart';
import 'package:intl/intl.dart';

import '../services/alarm_service.dart';

class DailyAlarmSettingsCard extends StatefulWidget {
  const DailyAlarmSettingsCard({super.key});

  @override
  State<DailyAlarmSettingsCard> createState() => _DailyAlarmSettingsCardState();
}

class _DailyAlarmSettingsCardState extends State<DailyAlarmSettingsCard>
    with SingleTickerProviderStateMixin, WidgetsBindingObserver {
  // ── Palette (self-contained dark green/black + blue/teal glass) ──────────
  static const Color _bgTop = Color(0xFF071C17);
  static const Color _bgMid = Color(0xFF05161C);
  static const Color _bgBottom = Color(0xFF020A0C);
  static const Color _accentTeal = Color(0xFF2DD4BF);
  static const Color _accentCyan = Color(0xFF22D3EE);
  static const Color _accentBlue = Color(0xFF3B82F6);
  static const Color _accentSky = Color(0xFF38BDF8);
  static const Color _textPrimary = Color(0xFFF0FDFA);
  static const Color _textSecondary = Color(0xFF9DBFC4);
  static const Color _warning = Color(0xFFFBBF24);
  static const Color _warningText = Color(0xFFFEF3C7);

  static const List<int> _snoozeOptions = [5, 10, 15];

  AlarmSettingsData _settings = AlarmSettingsData.defaults;
  bool _loading = true;
  bool _saving = false;
  bool _dirty = false;
  bool _expanded = false;
  bool _pickingFile = false;
  bool _handlingResume = false;
  bool _refreshingFromAlarm = false;
  bool _fileMissing = false;
  bool _canExactAlarm = true;
  bool _canFullScreen = true;
  bool _notificationsEnabled = true;
  bool _ignoringBatteryOptimizations = true;
  Map<String, dynamic>? _diagnostics;

  late AnimationController _pulseController;
  late Animation<double> _scaleAnimation;

  bool get _isAndroid =>
      !kIsWeb && defaultTargetPlatform == TargetPlatform.android;

  @override
  void initState() {
    super.initState();
    WidgetsBinding.instance.addObserver(this);

    _pulseController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1900),
    )..repeat(reverse: true);

    _scaleAnimation = Tween<double>(begin: 0.97, end: 1.035).animate(
      CurvedAnimation(parent: _pulseController, curve: Curves.easeInOut),
    );

    AlarmService.alarmEvents.addListener(_onAlarmEvent);
    _loadAll(initial: true);
  }

  @override
  void dispose() {
    AlarmService.alarmEvents.removeListener(_onAlarmEvent);
    WidgetsBinding.instance.removeObserver(this);
    AlarmService.stopPreview();
    _pulseController.dispose();
    super.dispose();
  }

  void _onAlarmEvent() {
    _refreshAfterAlarmEvent();
  }

  /// Keeps the card summary and controls in sync when the native alarm starts
  /// or stops ringing (dismissed, snoozed, skipped, or finished while the card
  /// is already on screen).
  Future<void> _refreshAfterAlarmEvent() async {
    if (!mounted || _loading || _refreshingFromAlarm || _pickingFile) return;
    _refreshingFromAlarm = true;
    try {
      // Let native finish persisting playing/snooze/schedule state first.
      await Future<void>.delayed(const Duration(milliseconds: 300));
      if (!mounted) return;
      if (!_dirty && !_saving) {
        await _loadAll();
      } else {
        final diag = await AlarmService.getAlarmDiagnostics();
        if (mounted) setState(() => _diagnostics = diag);
      }
    } finally {
      _refreshingFromAlarm = false;
    }
  }

  @override
  void didChangeAppLifecycleState(AppLifecycleState state) {
    if (state == AppLifecycleState.resumed) {
      _onResumed();
    }
  }

  Future<void> _onResumed() async {
    if (_loading || _handlingResume || _pickingFile) return;
    _handlingResume = true;
    try {
      await _refreshPermissions();
      if (!_dirty && !_saving) {
        // Re-apply the saved schedule (for example now that Exact Alarms is
        // allowed) and pick up native changes such as a completed one-time alarm.
        await _loadAll();
      } else {
        final diag = await AlarmService.getAlarmDiagnostics();
        if (mounted) {
          setState(() => _diagnostics = diag);
        }
      }
    } finally {
      _handlingResume = false;
    }
  }

  Future<({bool exact, bool fullScreen, bool notifications, bool batteryOk})>
      _readPermissions() async {
    final canExact = await AlarmService.canScheduleExactAlarms();
    final canFull = await AlarmService.canUseFullScreenIntent();
    final notifications = await AlarmService.areNotificationsEnabled();
    final ignoringBattery = await AlarmService.isIgnoringBatteryOptimizations();
    return (
      exact: canExact,
      fullScreen: canFull,
      notifications: notifications,
      batteryOk: ignoringBattery,
    );
  }

  Future<void> _refreshPermissions() async {
    final perms = await _readPermissions();
    if (!mounted) return;
    setState(() {
      _canExactAlarm = perms.exact;
      _canFullScreen = perms.fullScreen;
      _notificationsEnabled = perms.notifications;
      _ignoringBatteryOptimizations = perms.batteryOk;
    });
  }

  Future<void> _loadAll({bool initial = false}) async {
    if (initial && mounted) {
      setState(() => _loading = true);
    }

    // Reconcile Dart settings with the native store first. Native preserve mode
    // keeps an already-confirmed alarm untouched while repairing any missing or
    // stale schedule. This is what makes the UI show only confirmed schedules.
    if (_isAndroid) {
      try {
        await AlarmService.syncForCurrentUser();
      } catch (_) {
        // Keep loading whatever state is available; UI will show "not confirmed".
      }
    }

    final settings = await AlarmService.loadSettings();
    final available = await AlarmService.isSoundAvailable(settings);
    final perms = await _readPermissions();
    final diag = await AlarmService.getAlarmDiagnostics();

    if (!mounted) return;
    setState(() {
      _settings = settings;
      _diagnostics = diag;
      _fileMissing = !available;
      _canExactAlarm = perms.exact;
      _canFullScreen = perms.fullScreen;
      _notificationsEnabled = perms.notifications;
      _ignoringBatteryOptimizations = perms.batteryOk;
      _dirty = false;
      _loading = false;
      _saving = false;
    });
  }

  // ── Native confirmed schedule helpers ────────────────────────────────────

  DateTime? _millisToDate(dynamic value) {
    final ms = (value as num?)?.toInt() ?? 0;
    if (ms <= 0) return null;
    return DateTime.fromMillisecondsSinceEpoch(ms);
  }

  bool _isNativeConfirmed(Map<String, dynamic>? diag) {
    if (diag == null) return false;
    if (diag['enabled'] != true) return false;
    if (diag['dailyPendingIntentExists'] != true) return false;
    final scheduledUid = diag['scheduledUid'] as String? ?? '';
    if (scheduledUid != AlarmService.currentAccountKey) return false;
    final mode = diag['scheduledMode'] as String? ?? '';
    if (mode.isEmpty ||
        mode == 'failed' ||
        mode == 'disabled' ||
        mode == 'one_time_past' ||
        mode == 'persist_failed') {
      return false;
    }
    final trigger = (diag['scheduledTriggerAt'] as num?)?.toInt() ?? 0;
    return trigger > 0;
  }

  bool get _nativeConfirmed => _isNativeConfirmed(_diagnostics);

  bool get _isPlaying => _diagnostics?['isPlaying'] == true;

  DateTime? get _scheduledTriggerAt {
    final dt = _millisToDate(_diagnostics?['scheduledTriggerAt']);
    return dt;
  }

  DateTime? get _snoozeTriggerAt {
    final dt = _millisToDate(_diagnostics?['snoozeTriggerAt']);
    if (dt == null) return null;
    return dt.isAfter(DateTime.now()) ? dt : null;
  }

  bool get _needsAttention =>
      _isAndroid && _settings.enabled && !_isPlaying && !_nativeConfirmed;

  String _formatTime(int hour, int minute) {
    final displayHour = hour % 12 == 0 ? 12 : hour % 12;
    final displayMinute = minute.toString().padLeft(2, '0');
    final period = hour >= 12 ? 'PM' : 'AM';
    return '$displayHour:$displayMinute $period';
  }

  String _describeDateTime(DateTime dateTime) {
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final target = DateTime(dateTime.year, dateTime.month, dateTime.day);
    final tomorrow = DateTime(now.year, now.month, now.day + 1);
    String dayLabel;
    if (target == today) {
      dayLabel = 'Today';
    } else if (target == tomorrow) {
      dayLabel = 'Tomorrow';
    } else {
      dayLabel = DateFormat('EEE, d MMM').format(dateTime);
    }
    return '$dayLabel, ${_formatTime(dateTime.hour, dateTime.minute)}';
  }

  /// Compact summary line shown in the collapsed header. On Android it is
  /// derived from the confirmed native schedule, not from Dart preferences.
  String _summaryNextText() {
    if (_isAndroid) {
      if (_isPlaying) return 'Ringing now';
      final snooze = _snoozeTriggerAt;
      if (snooze != null) return 'Snoozed until ${_describeDateTime(snooze)}';
      if (!_settings.enabled) return 'No alarm scheduled';
      if (_nativeConfirmed) {
        final trigger = _scheduledTriggerAt;
        if (trigger != null) {
          if (_settings.repeatMode == AlarmRepeatMode.once) {
            return 'Once • ${_describeDateTime(trigger)}';
          }
          return 'Next alarm • ${_describeDateTime(trigger)}';
        }
      }
      return 'Not scheduled on this device • Tap to review';
    }

    // Non-Android fallback (local notification path).
    if (!_settings.enabled) return 'No alarm scheduled';
    if (_settings.repeatMode == AlarmRepeatMode.once) {
      final dt = _settings.onceDateTime;
      if (dt == null) return 'Choose a date for the one-time alarm';
      return 'Once • ${_describeDateTime(dt)}';
    }
    final now = DateTime.now();
    var next = DateTime(
      now.year,
      now.month,
      now.day,
      _settings.hour,
      _settings.minute,
    );
    if (!next.isAfter(now)) {
      next = DateTime(
        now.year,
        now.month,
        now.day + 1,
        _settings.hour,
        _settings.minute,
      );
    }
    return 'Next alarm • ${_describeDateTime(next)}';
  }

  /// One-line hint in the compact summary when setup needs user action.
  String? _summaryHint() {
    if (!_isAndroid || !_settings.enabled) return null;
    if (_needsAttention) return 'Not confirmed on device • Tap to review';
    if (_isPlaying) return null;
    if (!_canExactAlarm) {
      return 'Allow "Alarms & reminders" for exact timing';
    }
    if (!_canFullScreen) {
      return 'Allow "Full-screen notifications" for lock-screen alarm UI';
    }
    if (!_notificationsEnabled) {
      return 'Allow notifications for alarm alerts';
    }
    if (!_ignoringBatteryOptimizations) {
      return 'Set battery usage to Unrestricted';
    }
    return null;
  }

  // ── Setting changes ──────────────────────────────────────────────────────

  Future<void> _selectTime() async {
    final picked = await showTimePicker(
      context: context,
      initialTime: TimeOfDay(hour: _settings.hour, minute: _settings.minute),
      builder: (context, child) {
        return MediaQuery(
          data: MediaQuery.of(context).copyWith(alwaysUse24HourFormat: false),
          child: child!,
        );
      },
    );

    if (picked == null || !mounted) return;

    if (_settings.repeatMode == AlarmRepeatMode.once) {
      final now = DateTime.now();
      final existing = _settings.onceDateTime;
      final base = existing != null
          ? DateTime(existing.year, existing.month, existing.day)
          : DateTime(now.year, now.month, now.day);
      var candidate =
          DateTime(base.year, base.month, base.day, picked.hour, picked.minute);
      if (!candidate.isAfter(now)) {
        if (existing == null) {
          candidate = DateTime(
            base.year,
            base.month,
            base.day + 1,
            picked.hour,
            picked.minute,
          );
        } else {
          _showMessage(
            'That time has already passed on the selected date. Choose a future time or change the date.',
            isError: true,
          );
          return;
        }
      }
      setState(() {
        _settings = _settings.copyWith(
          hour: picked.hour,
          minute: picked.minute,
          onceDateTime: candidate,
        );
        _dirty = true;
      });
    } else {
      setState(() {
        _settings = _settings.copyWith(hour: picked.hour, minute: picked.minute);
        _dirty = true;
      });
    }

    await _autoSaveIfEnabled();
  }

  Future<void> _pickOnceDate() async {
    final now = DateTime.now();
    final today = DateTime(now.year, now.month, now.day);
    final current = _settings.onceDateTime;
    var initial = current != null
        ? DateTime(current.year, current.month, current.day)
        : today;
    if (initial.isBefore(today)) initial = today;

    final picked = await showDatePicker(
      context: context,
      initialDate: initial,
      firstDate: today,
      lastDate: DateTime(now.year + 5, now.month, now.day),
      helpText: 'Select alarm date',
    );
    if (picked == null || !mounted) return;

    final candidate = DateTime(
      picked.year,
      picked.month,
      picked.day,
      _settings.hour,
      _settings.minute,
    );
    if (!candidate.isAfter(DateTime.now())) {
      _showMessage(
        'That time has already passed today. Choose a later time or another date.',
        isError: true,
      );
      return;
    }

    setState(() {
      _settings = _settings.copyWith(onceDateTime: candidate);
      _dirty = true;
    });
    await _autoSaveIfEnabled();
  }

  Future<void> _changeRepeatMode(AlarmRepeatMode mode) async {
    if (_settings.repeatMode == mode) return;
    setState(() {
      if (mode == AlarmRepeatMode.once) {
        final now = DateTime.now();
        var dt = DateTime(
          now.year,
          now.month,
          now.day,
          _settings.hour,
          _settings.minute,
        );
        if (!dt.isAfter(now)) {
          dt = DateTime(
            now.year,
            now.month,
            now.day + 1,
            _settings.hour,
            _settings.minute,
          );
        }
        _settings = _settings.copyWith(repeatMode: mode, onceDateTime: dt);
      } else {
        _settings = _settings.copyWith(repeatMode: mode, onceDateTime: null);
      }
      _dirty = true;
    });
    await _autoSaveIfEnabled();
  }

  Future<void> _changeVibration(bool value) async {
    setState(() {
      _settings = _settings.copyWith(vibrationEnabled: value);
      _dirty = true;
    });
    await _autoSaveIfEnabled();
  }

  Future<void> _changeSnooze(int minutes) async {
    if (_settings.snoozeMinutes == minutes) return;
    setState(() {
      _settings = _settings.copyWith(snoozeMinutes: minutes);
      _dirty = true;
    });
    await _autoSaveIfEnabled();
  }

  Future<void> _toggleEnabled(bool value) async {
    if (_saving) return;
    final previous = _settings;
    setState(() {
      _settings = _settings.copyWith(enabled: value);
      _dirty = true;
    });
    final saved = await _saveSettings();
    if (!saved && mounted && _settings.enabled == value) {
      // Validation failed before saving; revert the optimistic switch change.
      setState(() {
        _settings = previous;
        _dirty = false;
      });
    }
  }

  Future<void> _pickAudioFile() async {
    await AlarmService.stopPreview();
    _pickingFile = true;
    try {
      final picked = await AlarmService.pickAndPersistAudioFile();
      if (picked == null || !mounted) return;

      setState(() {
        _settings = _settings.copyWith(
          soundType: AlarmSoundType.file,
          soundUri: picked.path,
          soundName: picked.name,
        );
        _fileMissing = false;
        _dirty = true;
      });

      _showMessage('Selected audio: ${picked.name}');
      await _autoSaveIfEnabled();
    } catch (e) {
      if (!mounted) return;
      _showMessage('Could not load audio file: $e', isError: true);
    } finally {
      _pickingFile = false;
    }
  }

  Future<void> _pickSystemRingtone() async {
    await AlarmService.stopPreview();
    final ringtones = await AlarmService.getSystemRingtones();
    if (!mounted) return;

    if (ringtones.isEmpty) {
      _showMessage(
        'No built-in ringtones were returned on this device.',
        isError: true,
      );
      return;
    }

    String? previewingUri;

    final selected = await showModalBottomSheet<SystemRingtone>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (sheetContext) {
        return StatefulBuilder(
          builder: (context, setSheetState) {
            return ClipRRect(
              borderRadius: const BorderRadius.vertical(top: Radius.circular(28)),
              child: BackdropFilter(
                filter: ImageFilter.blur(sigmaX: 18, sigmaY: 18),
                child: Container(
                  height: MediaQuery.of(context).size.height * 0.65,
                  decoration: BoxDecoration(
                    gradient: const LinearGradient(
                      begin: Alignment.topLeft,
                      end: Alignment.bottomRight,
                      colors: [_bgTop, _bgMid, _bgBottom],
                    ),
                    borderRadius:
                        const BorderRadius.vertical(top: Radius.circular(28)),
                    border: Border.all(
                      color: _accentCyan.withValues(alpha: 0.30),
                    ),
                  ),
                  child: SafeArea(
                    top: false,
                    child: Column(
                      children: [
                        const SizedBox(height: 10),
                        Container(
                          width: 44,
                          height: 4,
                          decoration: BoxDecoration(
                            color: Colors.white.withValues(alpha: 0.24),
                            borderRadius: BorderRadius.circular(4),
                          ),
                        ),
                        Padding(
                          padding: const EdgeInsets.fromLTRB(20, 16, 12, 10),
                          child: Row(
                            children: [
                              const Icon(
                                Icons.music_note_rounded,
                                color: _accentCyan,
                              ),
                              const SizedBox(width: 10),
                              const Expanded(
                                child: Text(
                                  'Built-in Phone Ringtones',
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                    fontSize: 18,
                                    fontWeight: FontWeight.w800,
                                    color: _textPrimary,
                                  ),
                                ),
                              ),
                              IconButton(
                                icon: const Icon(
                                  Icons.close_rounded,
                                  color: _textSecondary,
                                ),
                                onPressed: () {
                                  AlarmService.stopPreview();
                                  Navigator.pop(sheetContext);
                                },
                              ),
                            ],
                          ),
                        ),
                        Divider(
                          height: 1,
                          color: _accentCyan.withValues(alpha: 0.16),
                        ),
                        Expanded(
                          child: ListView.builder(
                            itemCount: ringtones.length,
                            itemBuilder: (context, index) {
                              final item = ringtones[index];
                              final isCurrent =
                                  _settings.soundType ==
                                          AlarmSoundType.ringtone &&
                                      _settings.soundUri == item.uri;
                              final isPlaying = previewingUri == item.uri;

                              return ListTile(
                                leading: IconButton(
                                  icon: Icon(
                                    isPlaying
                                        ? Icons.stop_circle_rounded
                                        : Icons.play_circle_fill_rounded,
                                    color: isPlaying
                                        ? _warning
                                        : _accentCyan,
                                    size: 30,
                                  ),
                                  onPressed: () async {
                                    if (isPlaying) {
                                      await AlarmService.stopPreview();
                                      setSheetState(() => previewingUri = null);
                                    } else {
                                      try {
                                        await AlarmService.previewSound(
                                          soundType: AlarmSoundType.ringtone,
                                          soundUri: item.uri,
                                        );
                                        setSheetState(
                                            () => previewingUri = item.uri);
                                      } catch (_) {
                                        if (sheetContext.mounted) {
                                          _showMessage(
                                            'Could not preview ${item.title}.',
                                            isError: true,
                                          );
                                        }
                                      }
                                    }
                                  },
                                ),
                                title: Text(
                                  item.title,
                                  maxLines: 1,
                                  overflow: TextOverflow.ellipsis,
                                  style: TextStyle(
                                    fontWeight: isCurrent
                                        ? FontWeight.w800
                                        : FontWeight.w500,
                                    color: _textPrimary,
                                  ),
                                ),
                                subtitle: Text(
                                  item.category,
                                  style: const TextStyle(
                                    fontSize: 12,
                                    color: _textSecondary,
                                  ),
                                ),
                                trailing: isCurrent
                                    ? const Icon(
                                        Icons.check_circle_rounded,
                                        color: _accentTeal,
                                      )
                                    : null,
                                onTap: () {
                                  AlarmService.stopPreview();
                                  Navigator.pop(sheetContext, item);
                                },
                              );
                            },
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            );
          },
        );
      },
    );

    await AlarmService.stopPreview();

    if (selected != null && mounted) {
      setState(() {
        _settings = _settings.copyWith(
          soundType: AlarmSoundType.ringtone,
          soundUri: selected.uri,
          soundName: selected.title,
        );
        _fileMissing = false;
        _dirty = true;
      });
      _showMessage('Selected ringtone: ${selected.title}');
      await _autoSaveIfEnabled();
    }
  }

  Future<void> _selectDefaultSound() async {
    await AlarmService.stopPreview();
    setState(() {
      _settings = _settings.copyWith(
        soundType: AlarmSoundType.defaultSound,
        soundUri: '',
        soundName: 'Default Alarm',
      );
      _fileMissing = false;
      _dirty = true;
    });
    await _autoSaveIfEnabled();
  }

  Future<void> _togglePreview() async {
    if (AlarmService.isPreviewPlaying.value) {
      await AlarmService.stopPreview();
      return;
    }

    try {
      final exists = await AlarmService.isSoundAvailable(_settings);
      if (!exists) {
        if (mounted) setState(() => _fileMissing = true);
        _showMessage(
          'Saved audio file is missing or inaccessible. Please select another sound.',
          isError: true,
        );
        return;
      }

      await AlarmService.previewSound(
        soundType: _settings.soundType,
        soundUri: _settings.soundUri,
      );
    } catch (e) {
      if (!mounted) return;
      _showMessage('Playback failed: $e', isError: true);
    }
  }

  bool _validateSettings() {
    if (!_settings.enabled) return true;
    if (_settings.repeatMode == AlarmRepeatMode.once) {
      final dt = _settings.onceDateTime;
      if (dt == null) {
        _showMessage('Choose a date for the one-time alarm.', isError: true);
        return false;
      }
      if (!dt.isAfter(DateTime.now())) {
        _showMessage(
          'The one-time alarm date and time is in the past. Please choose a future date or time.',
          isError: true,
        );
        return false;
      }
    }
    return true;
  }

  Future<bool> _autoSaveIfEnabled() async {
    if (!_settings.enabled) return true;
    return _saveSettings(showMessage: false);
  }

  Future<bool> _saveSettings({bool showMessage = true}) async {
    if (_saving) return false;
    if (!_validateSettings()) return false;
    if (!mounted) return false;

    final requestedEnabled = _settings.enabled;
    setState(() => _saving = true);
    await AlarmService.stopPreview();

    var saved = false;
    try {
      final result = await AlarmService.saveAndSchedule(_settings);
      final perms = await _readPermissions();
      // Always mirror persisted/native state after a save attempt instead of
      // trusting optimistic local state.
      final refreshed = await AlarmService.loadSettings();
      final diag = await AlarmService.getAlarmDiagnostics();
      final available = await AlarmService.isSoundAvailable(refreshed);

      if (!mounted) return false;
      setState(() {
        _settings = refreshed;
        _diagnostics = diag;
        _fileMissing = !available;
        _canExactAlarm = perms.exact;
        _canFullScreen = perms.fullScreen;
        _notificationsEnabled = perms.notifications;
        _ignoringBatteryOptimizations = perms.batteryOk;
        _dirty = false;
      });

      if (requestedEnabled && !result.scheduled) {
        if (showMessage) {
          _showMessage(
            'Alarm could not be confirmed on this device. Allow "Alarms & reminders" and try Save Alarm again.',
            isError: true,
          );
        }
        return false;
      }

      saved = true;

      if (showMessage) {
        if (!requestedEnabled) {
          _showMessage('Alarm disabled and cancelled.');
        } else {
          final trigger =
              result.triggerTime ?? (result.scheduled ? _scheduledTriggerAt : null);
          final when = trigger != null
              ? _describeDateTime(trigger)
              : 'the selected time';
          var message = result.exact
              ? 'Alarm confirmed for $when.'
              : 'Alarm saved, but Android may delay it. Allow "Alarms & reminders" for exact timing.';
          if (!_canFullScreen) {
            message =
                '$message Allow "Full-screen notifications" to show the alarm screen over the lock screen.';
          }
          _showMessage(message);
        }
      }
    } catch (e) {
      // Reload whatever was actually persisted so the UI never claims an
      // unverified enabled state after an error.
      try {
        final refreshed = await AlarmService.loadSettings();
        final diag = await AlarmService.getAlarmDiagnostics();
        if (mounted) {
          setState(() {
            _settings = refreshed;
            _diagnostics = diag;
            _dirty = false;
          });
        }
      } catch (_) {
        if (mounted) {
          setState(() {
            _settings = _settings.copyWith(enabled: false);
            _dirty = false;
          });
        }
      }
      if (showMessage && mounted) {
        _showMessage('Failed to save alarm settings: $e', isError: true);
      }
      saved = false;
    } finally {
      if (mounted) {
        setState(() => _saving = false);
      }
    }
    return saved;
  }

  void _showMessage(String message, {bool isError = false}) {
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text(message),
        backgroundColor: isError ? Colors.red.shade700 : null,
        behavior: SnackBarBehavior.floating,
      ),
    );
  }

  // ── Diagnostics sheet (native confirmation + rolling log) ────────────────

  Future<void> _showDiagnosticsSheet() async {
    var diag = await AlarmService.getAlarmDiagnostics();
    if (!mounted) return;

    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      backgroundColor: Colors.transparent,
      builder: (sheetContext) {
        return StatefulBuilder(
          builder: (context, setSheetState) {
            final log = (diag?['diagnosticLog'] as String?) ?? '';
            final confirmed = _isNativeConfirmed(diag);
            final rows = <(String, String)>[
              ('Schedule confirmed', confirmed ? 'YES' : 'NO'),
              (
                'Next trigger',
                _describeMillis(diag?['scheduledTriggerAt'])
              ),
              (
                'Exact mode',
                '${diag?['scheduledExact'] == true ? 'exact' : 'inexact'} • '
                    '${diag?['scheduledMode'] ?? '-'}'
              ),
              (
                'PendingIntent',
                diag?['dailyPendingIntentExists'] == true ? 'registered' : 'missing'
              ),
              (
                'Exact alarm allowed',
                diag?['canScheduleExactAlarms'] == true ? 'yes' : 'no'
              ),
              (
                'Full-screen allowed',
                '${diag?['canUseFullScreenIntent'] == true ? 'yes' : 'no'}'
                    ' • app-op ${diag?['fullScreenIntentAppOpMode'] ?? '-'}'
              ),
              (
                'Notifications',
                diag?['notificationsEnabled'] == true ? 'enabled' : 'disabled'
              ),
              (
                'Battery unrestricted',
                diag?['ignoringBatteryOptimizations'] == true ? 'yes' : 'no'
              ),
              ('Active UID', (diag?['activeUid'] as String?)?.isNotEmpty == true
                  ? diag!['activeUid'] as String
                  : 'guest'),
              (
                'Expense logged today',
                diag?['hasExpenseToday'] == true ? 'yes (daily skipped)' : 'no'
              ),
              ('Ringing now', diag?['isPlaying'] == true ? 'yes' : 'no'),
              ('Last handled', (diag?['lastHandledAction'] as String?) ?? '-'),
              ('Timezone', (diag?['timezone'] as String?) ?? '-'),
            ];

            return ClipRRect(
              borderRadius: const BorderRadius.vertical(top: Radius.circular(28)),
              child: Container(
                height: MediaQuery.of(context).size.height * 0.72,
                decoration: BoxDecoration(
                  gradient: const LinearGradient(
                    begin: Alignment.topLeft,
                    end: Alignment.bottomRight,
                    colors: [_bgTop, _bgMid, _bgBottom],
                  ),
                  borderRadius:
                      const BorderRadius.vertical(top: Radius.circular(28)),
                  border: Border.all(color: _accentCyan.withValues(alpha: 0.30)),
                ),
                child: SafeArea(
                  top: false,
                  child: Column(
                    children: [
                      const SizedBox(height: 10),
                      Container(
                        width: 44,
                        height: 4,
                        decoration: BoxDecoration(
                          color: Colors.white.withValues(alpha: 0.24),
                          borderRadius: BorderRadius.circular(4),
                        ),
                      ),
                      Padding(
                        padding: const EdgeInsets.fromLTRB(20, 14, 8, 8),
                        child: Row(
                          children: [
                            const Icon(Icons.monitor_heart_rounded,
                                color: _accentCyan),
                            const SizedBox(width: 10),
                            const Expanded(
                              child: Text(
                                'Alarm diagnostics',
                                style: TextStyle(
                                  fontSize: 17,
                                  fontWeight: FontWeight.w800,
                                  color: _textPrimary,
                                ),
                              ),
                            ),
                            IconButton(
                              tooltip: 'Refresh',
                              icon: const Icon(Icons.refresh_rounded,
                                  color: _accentCyan),
                              onPressed: () async {
                                final fresh =
                                    await AlarmService.getAlarmDiagnostics();
                                setSheetState(() => diag = fresh);
                              },
                            ),
                            IconButton(
                              tooltip: 'Clear log',
                              icon: const Icon(Icons.delete_sweep_rounded,
                                  color: _textSecondary),
                              onPressed: () async {
                                await AlarmService.clearDiagnosticLog();
                                final fresh =
                                    await AlarmService.getAlarmDiagnostics();
                                setSheetState(() => diag = fresh);
                              },
                            ),
                            IconButton(
                              tooltip: 'Close',
                              icon: const Icon(Icons.close_rounded,
                                  color: _textSecondary),
                              onPressed: () => Navigator.pop(sheetContext),
                            ),
                          ],
                        ),
                      ),
                      Expanded(
                        child: ListView(
                          padding: const EdgeInsets.fromLTRB(18, 4, 18, 18),
                          children: [
                            Container(
                              padding: const EdgeInsets.all(12),
                              decoration: BoxDecoration(
                                borderRadius: BorderRadius.circular(16),
                                gradient: LinearGradient(
                                  colors: [
                                    _accentCyan.withValues(alpha: 0.12),
                                    _accentBlue.withValues(alpha: 0.06),
                                  ],
                                ),
                                border: Border.all(
                                  color: _accentCyan.withValues(alpha: 0.22),
                                ),
                              ),
                              child: Column(
                                children: [
                                  for (final row in rows)
                                    Padding(
                                      padding: const EdgeInsets.symmetric(
                                          vertical: 3),
                                      child: Row(
                                        crossAxisAlignment:
                                            CrossAxisAlignment.start,
                                        children: [
                                          SizedBox(
                                            width: 140,
                                            child: Text(
                                              row.$1,
                                              style: const TextStyle(
                                                fontSize: 11.5,
                                                color: _textSecondary,
                                              ),
                                            ),
                                          ),
                                          Expanded(
                                            child: Text(
                                              row.$2,
                                              style: const TextStyle(
                                                fontSize: 11.5,
                                                fontWeight: FontWeight.w700,
                                                color: _textPrimary,
                                              ),
                                            ),
                                          ),
                                        ],
                                      ),
                                    ),
                                ],
                              ),
                            ),
                            const SizedBox(height: 12),
                            SelectableText(
                              log.isEmpty ? 'No diagnostic events yet.' : log,
                              style: const TextStyle(
                                fontSize: 10.5,
                                height: 1.35,
                                fontFamily: 'monospace',
                                color: Color(0xFFCDE8E8),
                              ),
                            ),
                          ],
                        ),
                      ),
                    ],
                  ),
                ),
              ),
            );
          },
        );
      },
    );
  }

  String _describeMillis(dynamic value) {
    final dt = _millisToDate(value);
    if (dt == null) return '-';
    return '${_describeDateTime(dt)} (${dt.year}-'
        '${dt.month.toString().padLeft(2, '0')}-'
        '${dt.day.toString().padLeft(2, '0')} '
        '${dt.hour.toString().padLeft(2, '0')}:'
        '${dt.minute.toString().padLeft(2, '0')})';
  }

  // ── UI building blocks ───────────────────────────────────────────────────

  TextStyle _labelStyle() => const TextStyle(
        fontSize: 11,
        fontWeight: FontWeight.w600,
        color: _textSecondary,
        letterSpacing: 0.2,
      );

  Widget _sectionIcon(Color color, IconData icon) {
    return Container(
      width: 42,
      height: 42,
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(13),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [
            color.withValues(alpha: 0.22),
            color.withValues(alpha: 0.08),
          ],
        ),
        border: Border.all(color: color.withValues(alpha: 0.28)),
      ),
      child: Icon(icon, color: color, size: 22),
    );
  }

  List<Widget> _buildPermissionBanners() {
    final banners = <Widget>[];

    if (!_canExactAlarm) {
      banners.add(
        _PermissionBanner(
          icon: Icons.schedule_rounded,
          text:
              'Allow "Alarms & reminders" for exact timing. Without it Android may delay the alarm and block background playback.',
          buttonLabel: 'ALLOW',
          onPressed: () async {
            await AlarmService.openExactAlarmSettings();
            await _refreshPermissions();
          },
        ),
      );
    }

    if (!_canFullScreen) {
      banners.add(
        _PermissionBanner(
          icon: Icons.fullscreen_rounded,
          text:
              'Allow "Full-screen notifications" so the alarm screen appears over the lock screen. Without it the alarm still rings with sound, vibration and notification actions.',
          buttonLabel: 'ALLOW',
          onPressed: () async {
            await AlarmService.openFullScreenIntentSettings();
            await _refreshPermissions();
          },
        ),
      );
    }

    if (!_notificationsEnabled) {
      banners.add(
        _PermissionBanner(
          icon: Icons.notifications_off_rounded,
          text:
              'Allow notifications so the alarm can alert you and open full-screen.',
          buttonLabel: 'ALLOW',
          onPressed: () async {
            await AlarmService.openAppNotificationSettings();
            await _refreshPermissions();
          },
        ),
      );
    }

    if (!_ignoringBatteryOptimizations) {
      banners.add(
        _PermissionBanner(
          icon: Icons.battery_alert_rounded,
          text:
              'For reliable alarms when the app is closed, set Battery usage to Unrestricted.',
          buttonLabel: 'OPEN',
          onPressed: () async {
            await AlarmService.openBatteryOptimizationSettings();
            await _refreshPermissions();
          },
        ),
      );
    }

    return banners;
  }

  Widget _buildSummaryHeader() {
    final Color statusColor = _needsAttention
        ? _warning
        : (_settings.enabled ? _accentTeal : const Color(0xFF94A3B8));
    final String statusLabel = _needsAttention
        ? 'CHECK'
        : (_settings.enabled ? 'ENABLED' : 'DISABLED');
    final String nextText = _summaryNextText();
    final String? hint = _summaryHint();

    return Semantics(
      button: true,
      label: _expanded
          ? 'Collapse daily expense alarm settings'
          : 'Expand daily expense alarm settings',
      child: InkWell(
        borderRadius: const BorderRadius.vertical(top: Radius.circular(26)),
        onTap: () => setState(() => _expanded = !_expanded),
        child: Padding(
          padding: const EdgeInsets.fromLTRB(16, 16, 14, 16),
          child: Row(
            crossAxisAlignment: CrossAxisAlignment.center,
            children: [
              AnimatedBuilder(
                animation: _scaleAnimation,
                builder: (context, child) {
                  return Transform.scale(
                    scale: _settings.enabled ? _scaleAnimation.value : 1.0,
                    child: child,
                  );
                },
                child: Container(
                  width: 46,
                  height: 46,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    gradient: _settings.enabled
                        ? const LinearGradient(
                            begin: Alignment.topLeft,
                            end: Alignment.bottomRight,
                            colors: [_accentTeal, _accentSky],
                          )
                        : null,
                    color: _settings.enabled
                        ? null
                        : Colors.white.withValues(alpha: 0.08),
                    border: Border.all(
                      color: _settings.enabled
                          ? Colors.white.withValues(alpha: 0.22)
                          : Colors.white.withValues(alpha: 0.14),
                    ),
                    boxShadow: _settings.enabled
                        ? [
                            BoxShadow(
                              color: _accentTeal.withValues(alpha: 0.35),
                              blurRadius: 16,
                              offset: const Offset(0, 4),
                            ),
                          ]
                        : null,
                  ),
                  child: Icon(
                    _settings.enabled
                        ? Icons.alarm_on_rounded
                        : Icons.alarm_off_rounded,
                    color: _settings.enabled
                        ? const Color(0xFF04201C)
                        : const Color(0xFF9DBFC4),
                    size: 25,
                  ),
                ),
              ),
              const SizedBox(width: 12),
              Expanded(
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  mainAxisSize: MainAxisSize.min,
                  children: [
                    Row(
                      children: [
                        const Flexible(
                          child: Text(
                            'Daily Expense Alarm',
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: TextStyle(
                              fontSize: 15.5,
                              fontWeight: FontWeight.w800,
                              height: 1.15,
                              color: _textPrimary,
                              letterSpacing: 0.1,
                            ),
                          ),
                        ),
                        const SizedBox(width: 8),
                        Container(
                          padding: const EdgeInsets.symmetric(
                            horizontal: 8,
                            vertical: 4,
                          ),
                          decoration: BoxDecoration(
                            color: statusColor.withValues(alpha: 0.14),
                            borderRadius: BorderRadius.circular(30),
                            border: Border.all(
                              color: statusColor.withValues(alpha: 0.38),
                            ),
                          ),
                          child: Row(
                            mainAxisSize: MainAxisSize.min,
                            children: [
                              Container(
                                width: 6,
                                height: 6,
                                decoration: BoxDecoration(
                                  shape: BoxShape.circle,
                                  color: statusColor,
                                ),
                              ),
                              const SizedBox(width: 5),
                              Text(
                                statusLabel,
                                style: TextStyle(
                                  fontSize: 9.5,
                                  fontWeight: FontWeight.w800,
                                  letterSpacing: 0.5,
                                  color: statusColor,
                                ),
                              ),
                            ],
                          ),
                        ),
                      ],
                    ),
                    const SizedBox(height: 5),
                    Text(
                      nextText,
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                      style: TextStyle(
                        fontSize: 12,
                        fontWeight: FontWeight.w700,
                        height: 1.3,
                        color: _settings.enabled
                            ? (_needsAttention
                                ? _warning
                                : const Color(0xFF99F6E4))
                            : _textSecondary,
                      ),
                    ),
                    if (hint != null) ...[
                      const SizedBox(height: 4),
                      Row(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          const Padding(
                            padding: EdgeInsets.only(top: 1),
                            child: Icon(
                              Icons.info_outline_rounded,
                              size: 13,
                              color: _warning,
                            ),
                          ),
                          const SizedBox(width: 4),
                          Expanded(
                            child: Text(
                              hint,
                              maxLines: 2,
                              overflow: TextOverflow.ellipsis,
                              style: const TextStyle(
                                fontSize: 10.5,
                                fontWeight: FontWeight.w600,
                                height: 1.25,
                                color: _warning,
                              ),
                            ),
                          ),
                        ],
                      ),
                    ],
                  ],
                ),
              ),
              const SizedBox(width: 8),
              Container(
                width: 36,
                height: 36,
                decoration: BoxDecoration(
                  shape: BoxShape.circle,
                  color: _accentCyan.withValues(alpha: 0.10),
                  border: Border.all(
                    color: _accentCyan.withValues(alpha: 0.28),
                  ),
                ),
                child: AnimatedRotation(
                  turns: _expanded ? 0.5 : 0.0,
                  duration: const Duration(milliseconds: 280),
                  curve: Curves.easeOutCubic,
                  child: const Icon(
                    Icons.keyboard_arrow_down_rounded,
                    color: _accentCyan,
                    size: 25,
                  ),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildExpandedContent() {
    return Padding(
      padding: const EdgeInsets.fromLTRB(16, 0, 16, 16),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Container(
            height: 1,
            decoration: BoxDecoration(
              gradient: LinearGradient(
                colors: [
                  Colors.transparent,
                  _accentCyan.withValues(alpha: 0.28),
                  Colors.transparent,
                ],
              ),
            ),
          ),
          const SizedBox(height: 14),

          ..._buildPermissionBanners(),

          // Enable / Disable
          _GlassSubCard(
            child: Row(
              children: [
                _sectionIcon(
                  _settings.enabled ? _accentTeal : const Color(0xFF94A3B8),
                  _settings.enabled
                      ? Icons.alarm_on_rounded
                      : Icons.alarm_off_rounded,
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text('Alarm Status', style: _labelStyle()),
                      const SizedBox(height: 2),
                      Text(
                        _settings.enabled ? 'Enabled' : 'Disabled',
                        style: const TextStyle(
                          fontSize: 14,
                          fontWeight: FontWeight.w800,
                          color: _textPrimary,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        _settings.enabled
                            ? 'Expense-aware alarm is active'
                            : 'Turn on to schedule the alarm',
                        style: const TextStyle(
                          fontSize: 11.5,
                          height: 1.25,
                          color: _textSecondary,
                        ),
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 8),
                Switch.adaptive(
                  value: _settings.enabled,
                  activeThumbColor: const Color(0xFF04201C),
                  activeTrackColor: _accentTeal,
                  inactiveThumbColor: const Color(0xFFE2E8F0),
                  inactiveTrackColor: Colors.white.withValues(alpha: 0.14),
                  onChanged: _saving ? null : _toggleEnabled,
                ),
              ],
            ),
          ),

          if (_needsAttention) ...[
            const SizedBox(height: 12),
            _GlassSubCard(
              accent: _warning,
              child: Row(
                crossAxisAlignment: CrossAxisAlignment.start,
                children: [
                  const Padding(
                    padding: EdgeInsets.only(top: 1),
                    child: Icon(
                      Icons.error_outline_rounded,
                      size: 19,
                      color: _warning,
                    ),
                  ),
                  const SizedBox(width: 9),
                  Expanded(
                    child: Column(
                      crossAxisAlignment: CrossAxisAlignment.start,
                      children: [
                        const Text(
                          'Not confirmed on this device',
                          style: TextStyle(
                            fontSize: 12.5,
                            fontWeight: FontWeight.w800,
                            color: _warningText,
                          ),
                        ),
                        const SizedBox(height: 2),
                        Text(
                          'Android AlarmManager has no verified pending alarm for this account. Tap Save Alarm below to schedule it again.',
                          style: TextStyle(
                            fontSize: 11.5,
                            height: 1.3,
                            color: _warningText.withValues(alpha: 0.82),
                          ),
                        ),
                      ],
                    ),
                  ),
                ],
              ),
            ),
          ],

          const SizedBox(height: 12),

          // Alarm time
          _GlassSubCard(
            child: Row(
              children: [
                _sectionIcon(_accentTeal, Icons.access_time_filled_rounded),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text('Alarm Time', style: _labelStyle()),
                      const SizedBox(height: 2),
                      FittedBox(
                        fit: BoxFit.scaleDown,
                        alignment: Alignment.centerLeft,
                        child: Text(
                          _formatTime(_settings.hour, _settings.minute),
                          style: const TextStyle(
                            fontSize: 21,
                            fontWeight: FontWeight.w900,
                            height: 1.15,
                            color: _textPrimary,
                          ),
                        ),
                      ),
                    ],
                  ),
                ),
                TextButton(
                  style: TextButton.styleFrom(
                    foregroundColor: _accentCyan,
                    minimumSize: const Size(0, 36),
                    padding: const EdgeInsets.symmetric(horizontal: 10),
                    tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                  ),
                  onPressed: _saving ? null : _selectTime,
                  child: const Text(
                    'CHANGE',
                    maxLines: 1,
                    style: TextStyle(
                      fontWeight: FontWeight.w800,
                      fontSize: 12,
                      letterSpacing: 0.4,
                    ),
                  ),
                ),
              ],
            ),
          ),

          const SizedBox(height: 12),

          // Repeat: Every day / Once
          _GlassSubCard(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    _sectionIcon(_accentSky, Icons.repeat_rounded),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text('Repeat', style: _labelStyle()),
                          const SizedBox(height: 2),
                          Text(
                            _settings.repeatMode == AlarmRepeatMode.daily
                                ? 'Every day'
                                : 'Once',
                            style: const TextStyle(
                              fontSize: 14,
                              fontWeight: FontWeight.w700,
                              color: _textPrimary,
                            ),
                          ),
                        ],
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 10),
                Row(
                  children: [
                    Expanded(
                      child: _OptionPill(
                        label: 'Every day',
                        icon: Icons.repeat_rounded,
                        selected:
                            _settings.repeatMode == AlarmRepeatMode.daily,
                        onTap: _saving
                            ? null
                            : () => _changeRepeatMode(AlarmRepeatMode.daily),
                      ),
                    ),
                    const SizedBox(width: 8),
                    Expanded(
                      child: _OptionPill(
                        label: 'Once',
                        icon: Icons.looks_one_rounded,
                        selected: _settings.repeatMode == AlarmRepeatMode.once,
                        onTap: _saving
                            ? null
                            : () => _changeRepeatMode(AlarmRepeatMode.once),
                      ),
                    ),
                  ],
                ),
                if (_settings.repeatMode == AlarmRepeatMode.once) ...[
                  const SizedBox(height: 10),
                  InkWell(
                    borderRadius: BorderRadius.circular(12),
                    onTap: _saving ? null : _pickOnceDate,
                    child: Container(
                      width: double.infinity,
                      padding: const EdgeInsets.symmetric(
                        horizontal: 12,
                        vertical: 10,
                      ),
                      decoration: BoxDecoration(
                        borderRadius: BorderRadius.circular(12),
                        color: _accentCyan.withValues(alpha: 0.10),
                        border: Border.all(
                          color: _accentCyan.withValues(alpha: 0.30),
                        ),
                      ),
                      child: Row(
                        children: [
                          const Icon(
                            Icons.event_rounded,
                            size: 18,
                            color: _accentCyan,
                          ),
                          const SizedBox(width: 8),
                          Expanded(
                            child: Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                Text('Alarm Date', style: _labelStyle()),
                                const SizedBox(height: 1),
                                FittedBox(
                                  fit: BoxFit.scaleDown,
                                  alignment: Alignment.centerLeft,
                                  child: Text(
                                    _settings.onceDateTime == null
                                        ? 'Choose date'
                                        : DateFormat('EEE, d MMM yyyy')
                                            .format(_settings.onceDateTime!),
                                    style: const TextStyle(
                                      fontSize: 13.5,
                                      fontWeight: FontWeight.w700,
                                      color: _textPrimary,
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ),
                          const SizedBox(width: 6),
                          const Icon(
                            Icons.edit_calendar_rounded,
                            size: 18,
                            color: _accentCyan,
                          ),
                        ],
                      ),
                    ),
                  ),
                ],
              ],
            ),
          ),

          const SizedBox(height: 12),

          // Alarm sound selection + preview
          _GlassSubCard(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    _sectionIcon(_accentCyan, Icons.music_note_rounded),
                    const SizedBox(width: 12),
                    Expanded(
                      child: Column(
                        crossAxisAlignment: CrossAxisAlignment.start,
                        children: [
                          Text('Selected Alarm Sound', style: _labelStyle()),
                          const SizedBox(height: 2),
                          Text(
                            _settings.soundName,
                            maxLines: 1,
                            overflow: TextOverflow.ellipsis,
                            style: const TextStyle(
                              fontSize: 14,
                              fontWeight: FontWeight.w700,
                              color: _textPrimary,
                            ),
                          ),
                        ],
                      ),
                    ),
                    ValueListenableBuilder<bool>(
                      valueListenable: AlarmService.isPreviewPlaying,
                      builder: (context, isPlaying, _) {
                        return IconButton(
                          tooltip: isPlaying ? 'Stop Preview' : 'Preview Sound',
                          icon: Icon(
                            isPlaying
                                ? Icons.stop_circle_rounded
                                : Icons.play_circle_fill_rounded,
                            color: isPlaying ? _warning : _accentCyan,
                            size: 32,
                          ),
                          onPressed: _togglePreview,
                        );
                      },
                    ),
                  ],
                ),
                if (_fileMissing) ...[
                  const SizedBox(height: 6),
                  const Row(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Padding(
                        padding: EdgeInsets.only(top: 1),
                        child: Icon(
                          Icons.warning_amber_rounded,
                          size: 14,
                          color: _warning,
                        ),
                      ),
                      SizedBox(width: 5),
                      Expanded(
                        child: Text(
                          'Saved audio file is missing. Default alarm will be used as fallback.',
                          style: TextStyle(
                            fontSize: 11,
                            height: 1.3,
                            color: _warning,
                          ),
                        ),
                      ),
                    ],
                  ),
                ],
                const SizedBox(height: 10),
                Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    _SourceChip(
                      label: 'Default',
                      icon: Icons.notifications_rounded,
                      selected: _settings.soundType ==
                          AlarmSoundType.defaultSound,
                      onTap: _selectDefaultSound,
                    ),
                    _SourceChip(
                      label: 'Built-in Ringtone',
                      icon: Icons.library_music_rounded,
                      selected: _settings.soundType == AlarmSoundType.ringtone,
                      onTap: _pickSystemRingtone,
                    ),
                    _SourceChip(
                      label: 'Custom Audio',
                      icon: Icons.audio_file_rounded,
                      selected: _settings.soundType == AlarmSoundType.file,
                      onTap: _pickAudioFile,
                    ),
                  ],
                ),
              ],
            ),
          ),

          const SizedBox(height: 12),

          // Vibration ON/OFF
          _GlassSubCard(
            child: Row(
              children: [
                _sectionIcon(
                  _accentTeal,
                  _settings.vibrationEnabled
                      ? Icons.vibration_rounded
                      : Icons.phone_android_rounded,
                ),
                const SizedBox(width: 12),
                Expanded(
                  child: Column(
                    crossAxisAlignment: CrossAxisAlignment.start,
                    children: [
                      Text('Vibration', style: _labelStyle()),
                      const SizedBox(height: 2),
                      Text(
                        _settings.vibrationEnabled
                            ? 'Vibrates while the alarm rings'
                            : 'Sound only, no vibration',
                        style: const TextStyle(
                          fontSize: 13,
                          fontWeight: FontWeight.w700,
                          color: _textPrimary,
                        ),
                      ),
                      const SizedBox(height: 2),
                      Text(
                        _settings.vibrationEnabled ? 'ON' : 'OFF',
                        style: const TextStyle(
                          fontSize: 11.5,
                          height: 1.25,
                          color: _textSecondary,
                        ),
                      ),
                    ],
                  ),
                ),
                const SizedBox(width: 8),
                Switch.adaptive(
                  value: _settings.vibrationEnabled,
                  activeThumbColor: const Color(0xFF04201C),
                  activeTrackColor: _accentTeal,
                  inactiveThumbColor: const Color(0xFFE2E8F0),
                  inactiveTrackColor: Colors.white.withValues(alpha: 0.14),
                  onChanged: _saving ? null : _changeVibration,
                ),
              ],
            ),
          ),

          const SizedBox(height: 12),

          // Default snooze duration
          _GlassSubCard(
            child: Column(
              crossAxisAlignment: CrossAxisAlignment.start,
              children: [
                Row(
                  children: [
                    const Icon(
                      Icons.snooze_rounded,
                      size: 20,
                      color: _accentSky,
                    ),
                    const SizedBox(width: 8),
                    const Expanded(
                      child: Text(
                        'Snooze',
                        maxLines: 1,
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontSize: 14,
                          fontWeight: FontWeight.w700,
                          color: _textPrimary,
                        ),
                      ),
                    ),
                    Text(
                      'After ringing',
                      maxLines: 1,
                      style: TextStyle(
                        fontSize: 11,
                        color: _textSecondary,
                      ),
                    ),
                  ],
                ),
                const SizedBox(height: 10),
                Row(
                  children: [
                    for (var i = 0; i < _snoozeOptions.length; i++) ...[
                      if (i > 0) const SizedBox(width: 8),
                      Expanded(
                        child: _OptionPill(
                          label: '${_snoozeOptions[i]} min',
                          selected:
                              _settings.snoozeMinutes == _snoozeOptions[i],
                          onTap: _saving
                              ? null
                              : () => _changeSnooze(_snoozeOptions[i]),
                        ),
                      ),
                    ],
                  ],
                ),
              ],
            ),
          ),

          const SizedBox(height: 16),

          // Single clear Save button
          SizedBox(
            width: double.infinity,
            height: 50,
            child: DecoratedBox(
              decoration: BoxDecoration(
                borderRadius: BorderRadius.circular(16),
                gradient: LinearGradient(
                  begin: Alignment.centerLeft,
                  end: Alignment.centerRight,
                  colors: _saving
                      ? const [Color(0xFF0F766E), Color(0xFF0369A1)]
                      : const [_accentTeal, Color(0xFF0EA5E9)],
                ),
                boxShadow: [
                  BoxShadow(
                    color: const Color(0xFF0EA5E9)
                        .withValues(alpha: _saving ? 0.12 : 0.30),
                    blurRadius: 18,
                    offset: const Offset(0, 7),
                  ),
                ],
              ),
              child: Material(
                color: Colors.transparent,
                child: InkWell(
                  borderRadius: BorderRadius.circular(16),
                  onTap: _saving ? null : () => _saveSettings(),
                  child: Center(
                    child: Row(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        if (_saving)
                          const SizedBox(
                            width: 16,
                            height: 16,
                            child: CircularProgressIndicator(
                              strokeWidth: 2,
                              color: Colors.white,
                            ),
                          )
                        else
                          const Icon(
                            Icons.save_rounded,
                            size: 19,
                            color: Colors.white,
                          ),
                        const SizedBox(width: 8),
                        const Text(
                          'Save Alarm',
                          maxLines: 1,
                          style: TextStyle(
                            fontSize: 14,
                            fontWeight: FontWeight.w800,
                            color: Colors.white,
                            letterSpacing: 0.2,
                          ),
                        ),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ),

          const SizedBox(height: 12),

          Row(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              const Padding(
                padding: EdgeInsets.only(top: 1),
                child: Icon(
                  Icons.auto_awesome_rounded,
                  size: 15,
                  color: _accentTeal,
                ),
              ),
              const SizedBox(width: 6),
              Expanded(
                child: Text(
                  _settings.repeatMode == AlarmRepeatMode.once
                      ? 'One-time alarms ring once at the selected date and time, even if an expense is logged that day.'
                      : "Checks this account's expenses automatically and skips today's alarm if an expense is already logged.",
                  style: const TextStyle(
                    fontSize: 11,
                    height: 1.3,
                    color: _textSecondary,
                  ),
                ),
              ),
            ],
          ),

          const SizedBox(height: 4),

          Row(
            children: [
              const Expanded(
                child: Text(
                  'Only this account’s alarms are managed here.',
                  style: TextStyle(
                    fontSize: 10.5,
                    height: 1.3,
                    color: Color(0xFF7FA3A8),
                  ),
                ),
              ),
              TextButton(
                style: TextButton.styleFrom(
                  foregroundColor: _accentCyan,
                  minimumSize: const Size(0, 32),
                  padding: const EdgeInsets.symmetric(horizontal: 8),
                  tapTargetSize: MaterialTapTargetSize.shrinkWrap,
                ),
                onPressed: _showDiagnosticsSheet,
                child: const Text(
                  'Alarm health',
                  style: TextStyle(fontSize: 11.5, fontWeight: FontWeight.w700),
                ),
              ),
            ],
          ),
        ],
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    if (_loading) {
      return const Padding(
        padding: EdgeInsets.symmetric(vertical: 22),
        child: Center(
          child: SizedBox(
            width: 24,
            height: 24,
            child: CircularProgressIndicator(strokeWidth: 2.4),
          ),
        ),
      );
    }

    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 10),
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 320),
        curve: Curves.easeOutCubic,
        width: double.infinity,
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(26),
          gradient: const LinearGradient(
            begin: Alignment.topLeft,
            end: Alignment.bottomRight,
            colors: [_bgTop, _bgMid, _bgBottom],
            stops: [0.0, 0.55, 1.0],
          ),
          border: Border.all(
            width: 1.2,
            color: _settings.enabled
                ? _accentCyan.withValues(alpha: 0.36)
                : Colors.white.withValues(alpha: 0.12),
          ),
          boxShadow: [
            BoxShadow(
              color: Colors.black.withValues(alpha: 0.30),
              blurRadius: 22,
              offset: const Offset(0, 10),
            ),
            if (_settings.enabled)
              BoxShadow(
                color: _accentTeal.withValues(alpha: 0.12),
                blurRadius: 26,
                offset: const Offset(0, 8),
              ),
          ],
        ),
        clipBehavior: Clip.antiAlias,
        child: Material(
          color: Colors.transparent,
          child: Column(
            crossAxisAlignment: CrossAxisAlignment.start,
            children: [
              _buildSummaryHeader(),
              ClipRect(
                child: AnimatedSize(
                  duration: const Duration(milliseconds: 320),
                  curve: Curves.easeInOutCubic,
                  alignment: Alignment.topCenter,
                  child: _expanded
                      ? _buildExpandedContent()
                      : const SizedBox(width: double.infinity, height: 0),
                ),
              ),
            ],
          ),
        ),
      ),
    );
  }
}

class _GlassSubCard extends StatelessWidget {
  final Widget child;
  final Color accent;

  const _GlassSubCard({
    required this.child,
    this.accent = const Color(0xFF38BDF8),
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(13),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(18),
        gradient: LinearGradient(
          begin: Alignment.topLeft,
          end: Alignment.bottomRight,
          colors: [
            accent.withValues(alpha: 0.14),
            const Color(0xFF3B82F6).withValues(alpha: 0.06),
          ],
        ),
        border: Border.all(
          color: accent.withValues(alpha: 0.26),
        ),
        boxShadow: [
          BoxShadow(
            color: Colors.black.withValues(alpha: 0.16),
            blurRadius: 10,
            offset: const Offset(0, 4),
          ),
        ],
      ),
      child: child,
    );
  }
}

class _OptionPill extends StatelessWidget {
  final String label;
  final IconData? icon;
  final bool selected;
  final VoidCallback? onTap;

  const _OptionPill({
    required this.label,
    this.icon,
    required this.selected,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return InkWell(
      borderRadius: BorderRadius.circular(12),
      onTap: onTap,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 200),
        curve: Curves.easeOut,
        padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 9),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(12),
          gradient: selected
              ? const LinearGradient(
                  colors: [Color(0xFF14B8A6), Color(0xFF0EA5E9)],
                )
              : null,
          color: selected ? null : Colors.white.withValues(alpha: 0.05),
          border: Border.all(
            color: selected
                ? Colors.white.withValues(alpha: 0.20)
                : const Color(0xFF38BDF8).withValues(alpha: 0.18),
          ),
          boxShadow: selected
              ? [
                  BoxShadow(
                    color: const Color(0xFF0EA5E9).withValues(alpha: 0.28),
                    blurRadius: 10,
                    offset: const Offset(0, 3),
                  ),
                ]
              : null,
        ),
        child: Row(
          mainAxisAlignment: MainAxisAlignment.center,
          children: [
            if (icon != null) ...[
              Icon(
                icon,
                size: 15,
                color: selected ? Colors.white : const Color(0xFF9DBFC4),
              ),
              const SizedBox(width: 5),
            ],
            Flexible(
              child: Text(
                label,
                maxLines: 1,
                overflow: TextOverflow.ellipsis,
                textAlign: TextAlign.center,
                style: TextStyle(
                  fontSize: 12,
                  fontWeight: FontWeight.w700,
                  color: selected ? Colors.white : const Color(0xFFCDE8E8),
                ),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _SourceChip extends StatelessWidget {
  final String label;
  final IconData icon;
  final bool selected;
  final VoidCallback onTap;

  const _SourceChip({
    required this.label,
    required this.icon,
    required this.selected,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    return InkWell(
      borderRadius: BorderRadius.circular(14),
      onTap: onTap,
      child: AnimatedContainer(
        duration: const Duration(milliseconds: 200),
        curve: Curves.easeOut,
        padding: const EdgeInsets.symmetric(horizontal: 11, vertical: 8),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(14),
          gradient: selected
              ? const LinearGradient(
                  colors: [Color(0xFF14B8A6), Color(0xFF0EA5E9)],
                )
              : null,
          color: selected ? null : Colors.white.withValues(alpha: 0.05),
          border: Border.all(
            color: selected
                ? Colors.white.withValues(alpha: 0.20)
                : const Color(0xFF38BDF8).withValues(alpha: 0.18),
          ),
          boxShadow: selected
              ? [
                  BoxShadow(
                    color: const Color(0xFF0EA5E9).withValues(alpha: 0.24),
                    blurRadius: 10,
                    offset: const Offset(0, 3),
                  ),
                ]
              : null,
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(
              icon,
              size: 16,
              color: selected ? Colors.white : const Color(0xFF9DBFC4),
            ),
            const SizedBox(width: 6),
            Text(
              label,
              maxLines: 1,
              style: TextStyle(
                fontSize: 12,
                fontWeight: FontWeight.w700,
                color: selected ? Colors.white : const Color(0xFFCDE8E8),
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _PermissionBanner extends StatelessWidget {
  final IconData icon;
  final String text;
  final String buttonLabel;
  final VoidCallback onPressed;

  const _PermissionBanner({
    required this.icon,
    required this.text,
    required this.buttonLabel,
    required this.onPressed,
  });

  @override
  Widget build(BuildContext context) {
    return Container(
      margin: const EdgeInsets.only(bottom: 10),
      padding: const EdgeInsets.fromLTRB(12, 9, 6, 9),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(15),
        gradient: LinearGradient(
          colors: [
            const Color(0xFFF59E0B).withValues(alpha: 0.16),
            const Color(0xFFF59E0B).withValues(alpha: 0.05),
          ],
        ),
        border: Border.all(color: const Color(0xFFFBBF24).withValues(alpha: 0.38)),
      ),
      child: Row(
        children: [
          Icon(icon, size: 18, color: const Color(0xFFFBBF24)),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              text,
              style: const TextStyle(
                fontSize: 11.5,
                height: 1.3,
                color: Color(0xFFFEF3C7),
              ),
            ),
          ),
          const SizedBox(width: 4),
          TextButton(
            style: TextButton.styleFrom(
              foregroundColor: const Color(0xFFFDE68A),
              minimumSize: const Size(0, 32),
              padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
              tapTargetSize: MaterialTapTargetSize.shrinkWrap,
            ),
            onPressed: onPressed,
            child: Text(
              buttonLabel,
              maxLines: 1,
              style: const TextStyle(fontWeight: FontWeight.w800, fontSize: 11),
            ),
          ),
        ],
      ),
    );
  }
}
