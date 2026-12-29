import 'dart:async';
import 'dart:math' as math;
import 'dart:ui';

import 'package:flutter/material.dart';
import 'package:intl/intl.dart';

import '../services/alarm_service.dart';

class AlarmScreen extends StatefulWidget {
  final AlarmTriggerPayload payload;

  const AlarmScreen({
    super.key,
    required this.payload,
  });

  @override
  State<AlarmScreen> createState() => _AlarmScreenState();
}

class _AlarmScreenState extends State<AlarmScreen>
    with TickerProviderStateMixin {
  late DateTime _now;
  Timer? _clockTimer;

  late AnimationController _pulseController;
  late AnimationController _waveController;
  late int _selectedSnoozeMinutes;
  bool _isActing = false;

  static const _snoozeOptions = [5, 10, 15];

  @override
  void initState() {
    super.initState();
    _now = DateTime.now();
    _selectedSnoozeMinutes = _snoozeOptions.contains(widget.payload.snoozeMinutes)
        ? widget.payload.snoozeMinutes
        : 10;

    _clockTimer = Timer.periodic(const Duration(seconds: 1), (_) {
      if (mounted) {
        setState(() {
          _now = DateTime.now();
        });
      }
    });

    _pulseController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1600),
    )..repeat(reverse: true);

    _waveController = AnimationController(
      vsync: this,
      duration: const Duration(milliseconds: 1400),
    )..repeat();
  }

  @override
  void dispose() {
    _clockTimer?.cancel();
    _pulseController.dispose();
    _waveController.dispose();
    super.dispose();
  }

  Future<void> _handleDismiss() async {
    if (_isActing) return;
    setState(() => _isActing = true);
    await AlarmService.dismissAlarm();
    if (!mounted) return;
    Navigator.of(context).pop();
  }

  Future<void> _handleSnooze() async {
    if (_isActing) return;
    setState(() => _isActing = true);
    await AlarmService.snoozeAlarm(minutes: _selectedSnoozeMinutes);
    if (!mounted) return;
    ScaffoldMessenger.of(context).showSnackBar(
      SnackBar(
        content: Text('Alarm snoozed for $_selectedSnoozeMinutes minutes.'),
        behavior: SnackBarBehavior.floating,
      ),
    );
    Navigator.of(context).pop();
  }

  @override
  Widget build(BuildContext context) {
    final timeStr = DateFormat('h:mm').format(_now);
    final periodStr = DateFormat('a').format(_now);
    final dateStr = DateFormat('EEEE, d MMMM yyyy').format(_now);

    return PopScope(
      canPop: false,
      child: Scaffold(
        backgroundColor: const Color(0xFF05050A),
        body: Stack(
          fit: StackFit.expand,
          children: [
            // Ambient AMOLED purple & cyan glow
            AnimatedBuilder(
              animation: _pulseController,
              builder: (context, _) {
                final t = _pulseController.value;
                return Stack(
                  children: [
                    Positioned(
                      top: -90 - (t * 25),
                      left: -70,
                      child: Container(
                        width: 300,
                        height: 300,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          gradient: RadialGradient(
                            colors: [
                              const Color(0xFF7C4DFF).withValues(alpha: 0.34 + t * 0.14),
                              Colors.transparent,
                            ],
                          ),
                        ),
                      ),
                    ),
                    Positioned(
                      bottom: -110 - ((1 - t) * 20),
                      right: -80,
                      child: Container(
                        width: 340,
                        height: 340,
                        decoration: BoxDecoration(
                          shape: BoxShape.circle,
                          gradient: RadialGradient(
                            colors: [
                              const Color(0xFF00E5FF).withValues(alpha: 0.24 + (1 - t) * 0.12),
                              Colors.transparent,
                            ],
                          ),
                        ),
                      ),
                    ),
                  ],
                );
              },
            ),

            SafeArea(
              child: LayoutBuilder(
                builder: (context, constraints) {
                  return SingleChildScrollView(
                    physics: const BouncingScrollPhysics(),
                    padding: const EdgeInsets.symmetric(
                      horizontal: 24,
                      vertical: 20,
                    ),
                    child: ConstrainedBox(
                      constraints: BoxConstraints(
                        minHeight: constraints.maxHeight - 40,
                      ),
                      child: IntrinsicHeight(
                        child: Column(
                          mainAxisAlignment: MainAxisAlignment.spaceBetween,
                          children: [
                            // Top branding
                            Column(
                              children: [
                                if (widget.payload.isTest)
                                  Container(
                                    margin: const EdgeInsets.only(bottom: 12),
                                    padding: const EdgeInsets.symmetric(
                                      horizontal: 14,
                                      vertical: 5,
                                    ),
                                    decoration: BoxDecoration(
                                      borderRadius: BorderRadius.circular(20),
                                      color: const Color(0xFF00E5FF).withValues(alpha: 0.16),
                                      border: Border.all(
                                        color: const Color(0xFF00E5FF).withValues(alpha: 0.45),
                                      ),
                                    ),
                                    child: const Text(
                                      'TEST ALARM PREVIEW',
                                      style: TextStyle(
                                        color: Color(0xFF00E5FF),
                                        fontSize: 11,
                                        fontWeight: FontWeight.w800,
                                        letterSpacing: 1.4,
                                      ),
                                    ),
                                  ),
                                AnimatedBuilder(
                                  animation: _pulseController,
                                  builder: (context, child) {
                                    final scale = 0.94 + (_pulseController.value * 0.12);
                                    return Transform.scale(
                                      scale: scale,
                                      child: Container(
                                        padding: const EdgeInsets.all(14),
                                        decoration: BoxDecoration(
                                          shape: BoxShape.circle,
                                          gradient: LinearGradient(
                                            colors: [
                                              const Color(0xFF7C4DFF).withValues(alpha: 0.35),
                                              const Color(0xFF00E5FF).withValues(alpha: 0.25),
                                            ],
                                          ),
                                          border: Border.all(
                                            color: Colors.white.withValues(alpha: 0.2),
                                          ),
                                          boxShadow: [
                                            BoxShadow(
                                              color: const Color(0xFF7C4DFF).withValues(alpha: 0.35),
                                              blurRadius: 28,
                                              spreadRadius: 4,
                                            ),
                                          ],
                                        ),
                                        child: ClipOval(
                                          child: Image.asset(
                                            'assets/images/rupeelens_logo.png',
                                            width: 44,
                                            height: 44,
                                            fit: BoxFit.cover,
                                          ),
                                        ),
                                      ),
                                    );
                                  },
                                ),
                                const SizedBox(height: 12),
                                ShaderMask(
                                  shaderCallback: (bounds) => const LinearGradient(
                                    colors: [Color(0xFFB388FF), Color(0xFF00E5FF)],
                                  ).createShader(bounds),
                                  child: const Text(
                                    'RupeeLens',
                                    style: TextStyle(
                                      color: Colors.white,
                                      fontSize: 22,
                                      fontWeight: FontWeight.w800,
                                      letterSpacing: 1.1,
                                    ),
                                  ),
                                ),
                                const SizedBox(height: 4),
                                Text(
                                  'Daily Expense Alarm',
                                  style: TextStyle(
                                    color: Colors.white.withValues(alpha: 0.6),
                                    fontSize: 13,
                                    letterSpacing: 0.8,
                                  ),
                                ),
                              ],
                            ),

                            const SizedBox(height: 20),

                            // Center clock + wave + message glass card
                            ClipRRect(
                              borderRadius: BorderRadius.circular(32),
                              child: BackdropFilter(
                                filter: ImageFilter.blur(sigmaX: 20, sigmaY: 20),
                                child: Container(
                                  width: double.infinity,
                                  padding: const EdgeInsets.symmetric(
                                    horizontal: 22,
                                    vertical: 28,
                                  ),
                                  decoration: BoxDecoration(
                                    borderRadius: BorderRadius.circular(32),
                                    gradient: LinearGradient(
                                      begin: Alignment.topLeft,
                                      end: Alignment.bottomRight,
                                      colors: [
                                        Colors.white.withValues(alpha: 0.11),
                                        Colors.white.withValues(alpha: 0.04),
                                      ],
                                    ),
                                    border: Border.all(
                                      color: Colors.white.withValues(alpha: 0.16),
                                      width: 1.2,
                                    ),
                                  ),
                                  child: Column(
                                    children: [
                                      // Animated Clock Display
                                      Row(
                                        mainAxisAlignment: MainAxisAlignment.center,
                                        crossAxisAlignment: CrossAxisAlignment.baseline,
                                        textBaseline: TextBaseline.alphabetic,
                                        children: [
                                          Text(
                                            timeStr,
                                            style: const TextStyle(
                                              color: Colors.white,
                                              fontSize: 68,
                                              fontWeight: FontWeight.w900,
                                              letterSpacing: -1.5,
                                              height: 1.0,
                                            ),
                                          ),
                                          const SizedBox(width: 8),
                                          Text(
                                            periodStr,
                                            style: const TextStyle(
                                              color: Color(0xFF00E5FF),
                                              fontSize: 22,
                                              fontWeight: FontWeight.w800,
                                              letterSpacing: 1.0,
                                            ),
                                          ),
                                        ],
                                      ),
                                      const SizedBox(height: 8),
                                      Text(
                                        dateStr,
                                        textAlign: TextAlign.center,
                                        style: TextStyle(
                                          color: Colors.white.withValues(alpha: 0.72),
                                          fontSize: 14,
                                          fontWeight: FontWeight.w500,
                                        ),
                                      ),

                                      const SizedBox(height: 22),

                                      // Animated Sound-Wave Visualization
                                      SizedBox(
                                        height: 46,
                                        child: AnimatedBuilder(
                                          animation: _waveController,
                                          builder: (context, _) {
                                            return _SoundWaveBars(
                                              progress: _waveController.value,
                                            );
                                          },
                                        ),
                                      ),

                                      const SizedBox(height: 20),

                                      // Reminder Message
                                      const Text(
                                        "You haven't added today's expense yet!",
                                        textAlign: TextAlign.center,
                                        style: TextStyle(
                                          color: Colors.white,
                                          fontSize: 19,
                                          fontWeight: FontWeight.w700,
                                          height: 1.3,
                                        ),
                                      ),

                                      const SizedBox(height: 16),

                                      // Selected audio pill
                                      Container(
                                        padding: const EdgeInsets.symmetric(
                                          horizontal: 14,
                                          vertical: 9,
                                        ),
                                        decoration: BoxDecoration(
                                          borderRadius: BorderRadius.circular(18),
                                          color: Colors.black.withValues(alpha: 0.32),
                                          border: Border.all(
                                            color: const Color(0xFF7C4DFF).withValues(alpha: 0.38),
                                          ),
                                        ),
                                        child: Row(
                                          mainAxisSize: MainAxisSize.min,
                                          children: [
                                            const Icon(
                                              Icons.graphic_eq_rounded,
                                              size: 18,
                                              color: Color(0xFF00E5FF),
                                            ),
                                            const SizedBox(width: 8),
                                            Flexible(
                                              child: Text(
                                                widget.payload.soundName,
                                                maxLines: 1,
                                                overflow: TextOverflow.ellipsis,
                                                style: TextStyle(
                                                  color: Colors.white.withValues(alpha: 0.9),
                                                  fontSize: 13,
                                                  fontWeight: FontWeight.w600,
                                                ),
                                              ),
                                            ),
                                          ],
                                        ),
                                      ),

                                      if (widget.payload.usedFallback) ...[
                                        const SizedBox(height: 8),
                                        Text(
                                          'Custom sound unavailable — using default alarm sound.',
                                          textAlign: TextAlign.center,
                                          style: TextStyle(
                                            color: Colors.amber.shade300,
                                            fontSize: 11,
                                          ),
                                        ),
                                      ],
                                    ],
                                  ),
                                ),
                              ),
                            ),

                            const SizedBox(height: 24),

                            // Snooze options + Snooze / Dismiss controls
                            Column(
                              children: [
                                Text(
                                  'Snooze Duration',
                                  style: TextStyle(
                                    color: Colors.white.withValues(alpha: 0.65),
                                    fontSize: 12,
                                    fontWeight: FontWeight.w600,
                                    letterSpacing: 0.5,
                                  ),
                                ),
                                const SizedBox(height: 10),
                                Row(
                                  mainAxisAlignment: MainAxisAlignment.center,
                                  children: _snoozeOptions.map((mins) {
                                    final selected = _selectedSnoozeMinutes == mins;
                                    return Padding(
                                      padding: const EdgeInsets.symmetric(horizontal: 6),
                                      child: GestureDetector(
                                        onTap: _isActing
                                            ? null
                                            : () => setState(() => _selectedSnoozeMinutes = mins),
                                        child: AnimatedContainer(
                                          duration: const Duration(milliseconds: 220),
                                          padding: const EdgeInsets.symmetric(
                                            horizontal: 18,
                                            vertical: 10,
                                          ),
                                          decoration: BoxDecoration(
                                            borderRadius: BorderRadius.circular(18),
                                            gradient: selected
                                                ? const LinearGradient(
                                                    colors: [
                                                      Color(0xFF7C4DFF),
                                                      Color(0xFF00B8D4),
                                                    ],
                                                  )
                                                : null,
                                            color: selected
                                                ? null
                                                : Colors.white.withValues(alpha: 0.08),
                                            border: Border.all(
                                              color: selected
                                                  ? Colors.transparent
                                                  : Colors.white.withValues(alpha: 0.16),
                                            ),
                                          ),
                                          child: Text(
                                            '$mins min',
                                            style: TextStyle(
                                              color: selected
                                                  ? Colors.white
                                                  : Colors.white.withValues(alpha: 0.78),
                                              fontWeight: FontWeight.w700,
                                              fontSize: 13,
                                            ),
                                          ),
                                        ),
                                      ),
                                    );
                                  }).toList(),
                                ),
                                const SizedBox(height: 20),

                                // Snooze button
                                SizedBox(
                                  width: double.infinity,
                                  height: 54,
                                  child: OutlinedButton.icon(
                                    style: OutlinedButton.styleFrom(
                                      foregroundColor: Colors.white,
                                      backgroundColor: Colors.white.withValues(alpha: 0.08),
                                      side: BorderSide(
                                        color: const Color(0xFF00E5FF).withValues(alpha: 0.55),
                                        width: 1.4,
                                      ),
                                      shape: RoundedRectangleBorder(
                                        borderRadius: BorderRadius.circular(20),
                                      ),
                                    ),
                                    onPressed: _isActing ? null : _handleSnooze,
                                    icon: const Icon(
                                      Icons.snooze_rounded,
                                      color: Color(0xFF00E5FF),
                                    ),
                                    label: Text(
                                      'Snooze ($_selectedSnoozeMinutes min)',
                                      style: const TextStyle(
                                        fontSize: 16,
                                        fontWeight: FontWeight.w700,
                                      ),
                                    ),
                                  ),
                                ),
                                const SizedBox(height: 12),

                                // Dismiss button
                                SizedBox(
                                  width: double.infinity,
                                  height: 58,
                                  child: DecoratedBox(
                                    decoration: BoxDecoration(
                                      borderRadius: BorderRadius.circular(20),
                                      gradient: const LinearGradient(
                                        colors: [
                                          Color(0xFF7C4DFF),
                                          Color(0xFF00E5FF),
                                        ],
                                      ),
                                      boxShadow: [
                                        BoxShadow(
                                          color: const Color(0xFF7C4DFF).withValues(alpha: 0.45),
                                          blurRadius: 20,
                                          offset: const Offset(0, 6),
                                        ),
                                      ],
                                    ),
                                    child: ElevatedButton.icon(
                                      style: ElevatedButton.styleFrom(
                                        backgroundColor: Colors.transparent,
                                        shadowColor: Colors.transparent,
                                        foregroundColor: Colors.white,
                                        shape: RoundedRectangleBorder(
                                          borderRadius: BorderRadius.circular(20),
                                        ),
                                      ),
                                      onPressed: _isActing ? null : _handleDismiss,
                                      icon: const Icon(Icons.alarm_off_rounded),
                                      label: const Text(
                                        'DISMISS ALARM',
                                        style: TextStyle(
                                          fontSize: 16,
                                          fontWeight: FontWeight.w800,
                                          letterSpacing: 1.0,
                                        ),
                                      ),
                                    ),
                                  ),
                                ),
                              ],
                            ),
                          ],
                        ),
                      ),
                    ),
                  );
                },
              ),
            ),
          ],
        ),
      ),
    );
  }
}

class _SoundWaveBars extends StatelessWidget {
  final double progress;

  const _SoundWaveBars({required this.progress});

  @override
  Widget build(BuildContext context) {
    const barCount = 19;
    return Row(
      mainAxisAlignment: MainAxisAlignment.center,
      crossAxisAlignment: CrossAxisAlignment.center,
      children: List.generate(barCount, (index) {
        final phase = (progress * 2 * math.pi) + (index * 0.55);
        final wave = (math.sin(phase) + 1) / 2;
        final centerWeight = 1 - ((index - (barCount - 1) / 2).abs() / (barCount / 2));
        final height = 8 + (wave * 34 * (0.45 + 0.55 * centerWeight));

        final color = Color.lerp(
          const Color(0xFF7C4DFF),
          const Color(0xFF00E5FF),
          index / (barCount - 1),
        )!;

        return Container(
          width: 4.5,
          height: height,
          margin: const EdgeInsets.symmetric(horizontal: 2.8),
          decoration: BoxDecoration(
            color: color.withValues(alpha: 0.9),
            borderRadius: BorderRadius.circular(6),
            boxShadow: [
              BoxShadow(
                color: color.withValues(alpha: 0.45),
                blurRadius: 6,
              ),
            ],
          ),
        );
      }),
    );
  }
}
