import 'dart:ui';

import 'package:flutter/material.dart';

import '../services/alarm_service.dart';

class DailyAlarmSettingsCard extends StatefulWidget {
  const DailyAlarmSettingsCard({super.key});

  @override
  State<DailyAlarmSettingsCard> createState() => _DailyAlarmSettingsCardState();
}

class _DailyAlarmSettingsCardState extends State<DailyAlarmSettingsCard>
    with SingleTickerProviderStateMixin {
  AlarmSettingsData _settings = AlarmSettingsData.defaults;
  bool _loading = true;
  bool _saving = false;
  bool _fileMissing = false;
  bool _canExactAlarm = true;
  bool _canFullScreen = true;

  late AnimationController _pulseController;
  late Animation<double> _scaleAnimation;

  static const _snoozeOptions = [5, 10, 15];

  @override
  void initState() {
    super.initState();

    _pulseController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1800),
    )..repeat(reverse: true);

    _scaleAnimation = Tween<double>(begin: 0.95, end: 1.05).animate(
      CurvedAnimation(parent: _pulseController, curve: Curves.easeInOut),
    );

    _loadAll();
  }

  @override
  void dispose() {
    // Always stop audio preview when leaving the settings screen
    AlarmService.stopPreview();
    _pulseController.dispose();
    super.dispose();
  }

  Future<void> _loadAll() async {
    final settings = await AlarmService.loadSettings();
    final available = await AlarmService.isSoundAvailable(settings);
    final canExact = await AlarmService.canScheduleExactAlarms();
    final canFull = await AlarmService.canUseFullScreenIntent();

    if (!mounted) return;
    setState(() {
      _settings = settings;
      _fileMissing = !available;
      _canExactAlarm = canExact;
      _canFullScreen = canFull;
      _loading = false;
    });
  }

  String _formatTime(int hour, int minute) {
    final displayHour = hour % 12 == 0 ? 12 : hour % 12;
    final displayMinute = minute.toString().padLeft(2, '0');
    final period = hour >= 12 ? 'PM' : 'AM';
    return '$displayHour:$displayMinute $period';
  }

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
    setState(() {
      _settings = _settings.copyWith(hour: picked.hour, minute: picked.minute);
    });
  }

  Future<void> _pickAudioFile() async {
    await AlarmService.stopPreview();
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
      });

      _showMessage('Selected audio: ${picked.name}. Tap Save to apply.');
    } catch (e) {
      if (!mounted) return;
      _showMessage('Could not load audio file: $e', isError: true);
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

    final isDark = Theme.of(context).brightness == Brightness.dark;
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
                    color: isDark
                        ? const Color(0xFF14141F).withValues(alpha: 0.94)
                        : Colors.white.withValues(alpha: 0.96),
                    borderRadius:
                        const BorderRadius.vertical(top: Radius.circular(28)),
                    border: Border.all(
                      color: const Color(0xFF7C4DFF).withValues(alpha: 0.25),
                    ),
                  ),
                  child: Column(
                    children: [
                      const SizedBox(height: 10),
                      Container(
                        width: 44,
                        height: 4,
                        decoration: BoxDecoration(
                          color: Colors.grey.withValues(alpha: 0.4),
                          borderRadius: BorderRadius.circular(4),
                        ),
                      ),
                      Padding(
                        padding: const EdgeInsets.fromLTRB(20, 16, 12, 10),
                        child: Row(
                          children: [
                            const Icon(
                              Icons.music_note_rounded,
                              color: Color(0xFF7C4DFF),
                            ),
                            const SizedBox(width: 10),
                            const Expanded(
                              child: Text(
                                'Built-in Phone Ringtones',
                                style: TextStyle(
                                  fontSize: 18,
                                  fontWeight: FontWeight.w800,
                                ),
                              ),
                            ),
                            IconButton(
                              icon: const Icon(Icons.close_rounded),
                              onPressed: () {
                                AlarmService.stopPreview();
                                Navigator.pop(sheetContext);
                              },
                            ),
                          ],
                        ),
                      ),
                      const Divider(height: 1),
                      Expanded(
                        child: ListView.builder(
                          itemCount: ringtones.length,
                          itemBuilder: (context, index) {
                            final item = ringtones[index];
                            final isCurrent =
                                _settings.soundType == AlarmSoundType.ringtone &&
                                    _settings.soundUri == item.uri;
                            final isPlaying = previewingUri == item.uri;

                            return ListTile(
                              leading: IconButton(
                                icon: Icon(
                                  isPlaying
                                      ? Icons.stop_circle_rounded
                                      : Icons.play_circle_fill_rounded,
                                  color: isPlaying
                                      ? const Color(0xFF00B8D4)
                                      : const Color(0xFF7C4DFF),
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
                                ),
                              ),
                              subtitle: Text(
                                item.category,
                                style: const TextStyle(fontSize: 12),
                              ),
                              trailing: isCurrent
                                  ? const Icon(
                                      Icons.check_circle_rounded,
                                      color: Colors.green,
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
      });
      _showMessage('Selected ringtone: ${selected.title}. Tap Save to apply.');
    }
  }

  void _selectDefaultSound() {
    AlarmService.stopPreview();
    setState(() {
      _settings = _settings.copyWith(
        soundType: AlarmSoundType.defaultSound,
        soundUri: '',
        soundName: 'Default Alarm',
      );
      _fileMissing = false;
    });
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

  Future<void> _saveSettings() async {
    if (_saving) return;
    setState(() => _saving = true);
    await AlarmService.stopPreview();

    try {
      final result = await AlarmService.saveAndSchedule(_settings);
      final canExact = await AlarmService.canScheduleExactAlarms();
      final canFull = await AlarmService.canUseFullScreenIntent();

      if (!mounted) return;
      setState(() {
        _canExactAlarm = canExact;
        _canFullScreen = canFull;
      });

      if (!_settings.enabled) {
        _showMessage('Daily alarm disabled and cancelled.');
      } else if (result.exact) {
        _showMessage(
          'Alarm saved for ${_formatTime(_settings.hour, _settings.minute)}.',
        );
      } else {
        _showMessage(
          'Alarm saved (inexact mode). Allow Exact Alarms in Settings for precise timing.',
        );
      }
    } catch (e) {
      if (!mounted) return;
      _showMessage('Failed to save alarm settings: $e', isError: true);
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  Future<void> _testAlarm() async {
    await AlarmService.stopPreview();
    try {
      await AlarmService.triggerTestAlarm(_settings);
    } catch (e) {
      if (!mounted) return;
      _showMessage('Could not launch test alarm: $e', isError: true);
    }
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

  @override
  Widget build(BuildContext context) {
    final isDark = Theme.of(context).brightness == Brightness.dark;
    final primaryColor = Theme.of(context).colorScheme.primary;
    const accentPurple = Color(0xFF7C4DFF);
    const accentCyan = Color(0xFF00B8D4);

    if (_loading) {
      return const Padding(
        padding: EdgeInsets.symmetric(vertical: 16),
        child: Center(child: CircularProgressIndicator()),
      );
    }

    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 8),
      child: ClipRRect(
        borderRadius: BorderRadius.circular(24),
        child: BackdropFilter(
          filter: ImageFilter.blur(sigmaX: 14, sigmaY: 14),
          child: AnimatedBuilder(
            animation: _pulseController,
            builder: (context, child) {
              return Container(
                width: double.infinity,
                padding: const EdgeInsets.all(18),
                decoration: BoxDecoration(
                  borderRadius: BorderRadius.circular(24),
                  gradient: LinearGradient(
                    begin: Alignment.topLeft,
                    end: Alignment.bottomRight,
                    colors: isDark
                        ? [
                            accentPurple.withValues(alpha: 0.16),
                            accentCyan.withValues(alpha: 0.08),
                            Colors.white.withValues(alpha: 0.03),
                          ]
                        : [
                            accentPurple.withValues(alpha: 0.08),
                            accentCyan.withValues(alpha: 0.06),
                            Colors.white.withValues(alpha: 0.92),
                          ],
                  ),
                  border: Border.all(
                    width: 1.2,
                    color: _settings.enabled
                        ? accentPurple.withValues(alpha: 0.38)
                        : Colors.grey.withValues(alpha: 0.22),
                  ),
                  boxShadow: [
                    BoxShadow(
                      color: _settings.enabled
                          ? accentPurple.withValues(alpha: isDark ? 0.18 : 0.10)
                          : Colors.black.withValues(alpha: 0.04),
                      blurRadius: 18,
                      offset: const Offset(0, 6),
                    ),
                  ],
                ),
                child: Column(
                  crossAxisAlignment: CrossAxisAlignment.start,
                  children: [
                    // Header row + Enable/Disable switch
                    Row(
                      children: [
                        Transform.scale(
                          scale: _settings.enabled ? _scaleAnimation.value : 1,
                          child: Container(
                            width: 50,
                            height: 50,
                            decoration: BoxDecoration(
                              shape: BoxShape.circle,
                              gradient: _settings.enabled
                                  ? const LinearGradient(
                                      colors: [accentPurple, accentCyan],
                                    )
                                  : null,
                              color: _settings.enabled
                                  ? null
                                  : Colors.grey.withValues(alpha: 0.16),
                            ),
                            child: Icon(
                              _settings.enabled
                                  ? Icons.alarm_on_rounded
                                  : Icons.alarm_off_rounded,
                              color:
                                  _settings.enabled ? Colors.white : Colors.grey,
                              size: 26,
                            ),
                          ),
                        ),
                        const SizedBox(width: 14),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              const Text(
                                'Daily Expense Alarm',
                                style: TextStyle(
                                  fontSize: 16,
                                  fontWeight: FontWeight.w800,
                                ),
                              ),
                              const SizedBox(height: 3),
                              Text(
                                _settings.enabled
                                    ? 'Rings daily only if no expense is logged.'
                                    : 'Enable a custom full-screen expense alarm.',
                                style: TextStyle(
                                  fontSize: 12,
                                  height: 1.3,
                                  color: Theme.of(context)
                                      .colorScheme
                                      .onSurfaceVariant,
                                ),
                              ),
                            ],
                          ),
                        ),
                        Switch.adaptive(
                          value: _settings.enabled,
                          activeThumbColor: accentPurple,
                          activeTrackColor: accentPurple.withValues(alpha: 0.4),
                          onChanged: (value) async {
                            setState(() {
                              _settings = _settings.copyWith(enabled: value);
                            });
                            await _saveSettings();
                          },
                        ),
                      ],
                    ),

                    AnimatedSize(
                      duration: const Duration(milliseconds: 350),
                      curve: Curves.easeInOut,
                      child: _settings.enabled
                          ? Column(
                              crossAxisAlignment: CrossAxisAlignment.start,
                              children: [
                                const SizedBox(height: 16),

                                // Permission notices (explained clearly before opening Settings)
                                if (!_canExactAlarm)
                                  _PermissionBanner(
                                    icon: Icons.schedule_rounded,
                                    text:
                                        'Allow "Alarms & reminders" so your daily alarm fires at the exact minute.',
                                    buttonLabel: 'ALLOW',
                                    onPressed: () async {
                                      await AlarmService.openExactAlarmSettings();
                                      if (!mounted) return;
                                      final allowed = await AlarmService
                                          .canScheduleExactAlarms();
                                      if (mounted) {
                                        setState(() => _canExactAlarm = allowed);
                                      }
                                    },
                                  ),
                                if (!_canFullScreen)
                                  _PermissionBanner(
                                    icon: Icons.fullscreen_rounded,
                                    text:
                                        'Allow full-screen alarm notifications so RupeeLens can wake the screen.',
                                    buttonLabel: 'ALLOW',
                                    onPressed: () async {
                                      await AlarmService
                                          .openFullScreenIntentSettings();
                                      if (!mounted) return;
                                      final allowed = await AlarmService
                                          .canUseFullScreenIntent();
                                      if (mounted) {
                                        setState(() => _canFullScreen = allowed);
                                      }
                                    },
                                  ),

                                // Alarm time display & picker
                                _GlassSubCard(
                                  isDark: isDark,
                                  child: Row(
                                    children: [
                                      Container(
                                        width: 42,
                                        height: 42,
                                        decoration: BoxDecoration(
                                          borderRadius:
                                              BorderRadius.circular(13),
                                          color: accentPurple.withValues(
                                              alpha: 0.14),
                                        ),
                                        child: const Icon(
                                          Icons.access_time_filled_rounded,
                                          color: accentPurple,
                                        ),
                                      ),
                                      const SizedBox(width: 12),
                                      Expanded(
                                        child: Column(
                                          crossAxisAlignment:
                                              CrossAxisAlignment.start,
                                          children: [
                                            Text(
                                              'Alarm Time',
                                              style: TextStyle(
                                                fontSize: 11,
                                                fontWeight: FontWeight.w600,
                                                color: Theme.of(context)
                                                    .colorScheme
                                                    .onSurfaceVariant,
                                              ),
                                            ),
                                            const SizedBox(height: 2),
                                            Text(
                                              _formatTime(_settings.hour,
                                                  _settings.minute),
                                              style: const TextStyle(
                                                fontSize: 20,
                                                fontWeight: FontWeight.w900,
                                              ),
                                            ),
                                          ],
                                        ),
                                      ),
                                      TextButton(
                                        onPressed: _selectTime,
                                        child: const Text(
                                          'CHANGE',
                                          style: TextStyle(
                                            fontWeight: FontWeight.w800,
                                          ),
                                        ),
                                      ),
                                    ],
                                  ),
                                ),

                                const SizedBox(height: 12),

                                // Alarm sound selection + preview
                                _GlassSubCard(
                                  isDark: isDark,
                                  child: Column(
                                    crossAxisAlignment:
                                        CrossAxisAlignment.start,
                                    children: [
                                      Row(
                                        children: [
                                          Container(
                                            width: 42,
                                            height: 42,
                                            decoration: BoxDecoration(
                                              borderRadius:
                                                  BorderRadius.circular(13),
                                              color: accentCyan.withValues(
                                                  alpha: 0.14),
                                            ),
                                            child: const Icon(
                                              Icons.music_note_rounded,
                                              color: accentCyan,
                                            ),
                                          ),
                                          const SizedBox(width: 12),
                                          Expanded(
                                            child: Column(
                                              crossAxisAlignment:
                                                  CrossAxisAlignment.start,
                                              children: [
                                                Text(
                                                  'Selected Alarm Sound',
                                                  style: TextStyle(
                                                    fontSize: 11,
                                                    fontWeight: FontWeight.w600,
                                                    color: Theme.of(context)
                                                        .colorScheme
                                                        .onSurfaceVariant,
                                                  ),
                                                ),
                                                const SizedBox(height: 2),
                                                Text(
                                                  _settings.soundName,
                                                  maxLines: 1,
                                                  overflow:
                                                      TextOverflow.ellipsis,
                                                  style: const TextStyle(
                                                    fontSize: 14,
                                                    fontWeight: FontWeight.w700,
                                                  ),
                                                ),
                                              ],
                                            ),
                                          ),
                                          ValueListenableBuilder<bool>(
                                            valueListenable:
                                                AlarmService.isPreviewPlaying,
                                            builder: (context, isPlaying, _) {
                                              return IconButton(
                                                tooltip: isPlaying
                                                    ? 'Stop Preview'
                                                    : 'Preview Sound',
                                                icon: Icon(
                                                  isPlaying
                                                      ? Icons
                                                          .stop_circle_rounded
                                                      : Icons
                                                          .play_circle_fill_rounded,
                                                  color: isPlaying
                                                      ? Colors.redAccent
                                                      : accentCyan,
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
                                        Text(
                                          '⚠ Saved audio file is missing. Default alarm will be used as fallback.',
                                          style: TextStyle(
                                            fontSize: 11,
                                            color: isDark
                                                ? Colors.amber.shade300
                                                : Colors.orange.shade800,
                                          ),
                                        ),
                                      ],
                                      const SizedBox(height: 12),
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
                                            label: 'Ringtone',
                                            icon: Icons.library_music_rounded,
                                            selected: _settings.soundType ==
                                                AlarmSoundType.ringtone,
                                            onTap: _pickSystemRingtone,
                                          ),
                                          _SourceChip(
                                            label: 'Audio File',
                                            icon: Icons.audio_file_rounded,
                                            selected: _settings.soundType ==
                                                AlarmSoundType.file,
                                            onTap: _pickAudioFile,
                                          ),
                                        ],
                                      ),
                                    ],
                                  ),
                                ),

                                const SizedBox(height: 12),

                                // Default snooze duration
                                _GlassSubCard(
                                  isDark: isDark,
                                  child: Row(
                                    children: [
                                      const Icon(
                                        Icons.snooze_rounded,
                                        size: 20,
                                        color: accentPurple,
                                      ),
                                      const SizedBox(width: 8),
                                      const Expanded(
                                        child: Text(
                                          'Snooze',
                                          style: TextStyle(
                                            fontSize: 13,
                                            fontWeight: FontWeight.w700,
                                          ),
                                        ),
                                      ),
                                      ..._snoozeOptions.map((mins) {
                                        final selected =
                                            _settings.snoozeMinutes == mins;
                                        return Padding(
                                          padding:
                                              const EdgeInsets.only(left: 6),
                                          child: ChoiceChip(
                                            label: Text('${mins}m'),
                                            selected: selected,
                                            visualDensity:
                                                VisualDensity.compact,
                                            onSelected: (_) {
                                              setState(() {
                                                _settings = _settings.copyWith(
                                                  snoozeMinutes: mins,
                                                );
                                              });
                                            },
                                          ),
                                        );
                                      }),
                                    ],
                                  ),
                                ),

                                const SizedBox(height: 14),

                                // Save + Test buttons
                                Row(
                                  children: [
                                    Expanded(
                                      child: DecoratedBox(
                                        decoration: BoxDecoration(
                                          borderRadius:
                                              BorderRadius.circular(14),
                                          gradient: const LinearGradient(
                                            colors: [accentPurple, accentCyan],
                                          ),
                                        ),
                                        child: ElevatedButton.icon(
                                          style: ElevatedButton.styleFrom(
                                            backgroundColor: Colors.transparent,
                                            shadowColor: Colors.transparent,
                                            foregroundColor: Colors.white,
                                            padding: const EdgeInsets.symmetric(
                                              vertical: 12,
                                            ),
                                            shape: RoundedRectangleBorder(
                                              borderRadius:
                                                  BorderRadius.circular(14),
                                            ),
                                          ),
                                          onPressed:
                                              _saving ? null : _saveSettings,
                                          icon: _saving
                                              ? const SizedBox(
                                                  width: 16,
                                                  height: 16,
                                                  child:
                                                      CircularProgressIndicator(
                                                    strokeWidth: 2,
                                                    color: Colors.white,
                                                  ),
                                                )
                                              : const Icon(Icons.save_rounded,
                                                  size: 18),
                                          label: const Text(
                                            'Save Alarm',
                                            style: TextStyle(
                                              fontWeight: FontWeight.w700,
                                            ),
                                          ),
                                        ),
                                      ),
                                    ),
                                    const SizedBox(width: 10),
                                    OutlinedButton.icon(
                                      style: OutlinedButton.styleFrom(
                                        padding: const EdgeInsets.symmetric(
                                          horizontal: 14,
                                          vertical: 12,
                                        ),
                                        side: BorderSide(
                                          color: accentPurple.withValues(
                                              alpha: 0.45),
                                        ),
                                        shape: RoundedRectangleBorder(
                                          borderRadius:
                                              BorderRadius.circular(14),
                                        ),
                                      ),
                                      onPressed: _testAlarm,
                                      icon: const Icon(
                                        Icons.notifications_active_rounded,
                                        size: 18,
                                      ),
                                      label: const Text(
                                        'Test Alarm',
                                        style: TextStyle(
                                          fontWeight: FontWeight.w700,
                                        ),
                                      ),
                                    ),
                                  ],
                                ),

                                const SizedBox(height: 10),

                                Row(
                                  children: [
                                    Icon(
                                      Icons.auto_awesome_rounded,
                                      size: 15,
                                      color: primaryColor,
                                    ),
                                    const SizedBox(width: 6),
                                    Expanded(
                                      child: Text(
                                        "Checks your account's expenses automatically and skips if logged today.",
                                        style: TextStyle(
                                          fontSize: 11,
                                          color: Theme.of(context)
                                              .colorScheme
                                              .onSurfaceVariant,
                                        ),
                                      ),
                                    ),
                                  ],
                                ),
                              ],
                            )
                          : const SizedBox.shrink(),
                    ),
                  ],
                ),
              );
            },
          ),
        ),
      ),
    );
  }
}

class _GlassSubCard extends StatelessWidget {
  final bool isDark;
  final Widget child;

  const _GlassSubCard({required this.isDark, required this.child});

  @override
  Widget build(BuildContext context) {
    return Container(
      width: double.infinity,
      padding: const EdgeInsets.all(14),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(18),
        color: isDark
            ? Colors.black.withValues(alpha: 0.22)
            : Colors.white.withValues(alpha: 0.72),
        border: Border.all(
          color: const Color(0xFF7C4DFF).withValues(alpha: 0.16),
        ),
      ),
      child: child,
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
      child: Container(
        padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
        decoration: BoxDecoration(
          borderRadius: BorderRadius.circular(14),
          gradient: selected
              ? const LinearGradient(
                  colors: [Color(0xFF7C4DFF), Color(0xFF00B8D4)],
                )
              : null,
          color: selected ? null : Colors.grey.withValues(alpha: 0.12),
          border: Border.all(
            color: selected
                ? Colors.transparent
                : Colors.grey.withValues(alpha: 0.25),
          ),
        ),
        child: Row(
          mainAxisSize: MainAxisSize.min,
          children: [
            Icon(
              icon,
              size: 16,
              color: selected ? Colors.white : null,
            ),
            const SizedBox(width: 6),
            Text(
              label,
              style: TextStyle(
                fontSize: 12,
                fontWeight: FontWeight.w700,
                color: selected ? Colors.white : null,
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
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
      decoration: BoxDecoration(
        borderRadius: BorderRadius.circular(14),
        color: Colors.amber.withValues(alpha: 0.12),
        border: Border.all(color: Colors.amber.withValues(alpha: 0.35)),
      ),
      child: Row(
        children: [
          Icon(icon, size: 18, color: Colors.amber.shade700),
          const SizedBox(width: 8),
          Expanded(
            child: Text(
              text,
              style: const TextStyle(fontSize: 11, height: 1.25),
            ),
          ),
          TextButton(
            onPressed: onPressed,
            child: Text(
              buttonLabel,
              style: const TextStyle(fontWeight: FontWeight.w800, fontSize: 11),
            ),
          ),
        ],
      ),
    );
  }
}
