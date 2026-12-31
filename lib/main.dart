import 'package:flutter/material.dart';
import 'package:firebase_core/firebase_core.dart';
import 'package:firebase_auth/firebase_auth.dart';
import 'package:hive_flutter/hive_flutter.dart';
import 'package:timezone/data/latest.dart' as tz;

import 'firebase_options.dart';

import 'models/expense.dart';
import 'services/theme_service.dart';
import 'services/auth_service.dart';
import 'services/expense_service.dart';
import 'screens/home_screen.dart';
import 'screens/alarm_screen.dart';
import 'services/alarm_service.dart';
import 'services/notification_service.dart';
import 'login_screen.dart';
import 'splash_screen.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();

  // Firebase
  await Firebase.initializeApp(
    options: DefaultFirebaseOptions.currentPlatform,
  );

  // Hive
  await Hive.initFlutter();

  Hive.registerAdapter(ExpenseAdapter());

  await Hive.openBox<Expense>('expenses');

  // Timezone
  tz.initializeTimeZones();

  // Notifications & Custom Daily Alarm
  await NotificationService.initialize();
  await AlarmService.initialize(
    onAlarmTriggered: RupeeLensAppState.openAlarmScreen,
    onAlarmFinished: RupeeLensAppState.closeAlarmScreen,
  );
  await NotificationService.scheduleDailyReminder();

  runApp(const RupeeLensApp());
}

class RupeeLensApp extends StatefulWidget {
  const RupeeLensApp({super.key});

  @override
  State<RupeeLensApp> createState() => RupeeLensAppState();
}

class RupeeLensAppState extends State<RupeeLensApp> {
  static final GlobalKey<NavigatorState> navigatorKey =
      GlobalKey<NavigatorState>();
  static bool _isAlarmRouteOpen = false;
  static Route<void>? _alarmRoute;
  static AlarmTriggerPayload? _queuedAlarmPayload;

  static void openAlarmScreen(AlarmTriggerPayload payload) {
    final navigator = navigatorKey.currentState;
    if (navigator == null) {
      // Navigator is not mounted yet (cold start from an alarm). Show it as
      // soon as the app has built.
      _queuedAlarmPayload = payload;
      return;
    }
    if (_isAlarmRouteOpen) return;

    _isAlarmRouteOpen = true;
    _queuedAlarmPayload = null;
    final route = MaterialPageRoute<void>(
      fullscreenDialog: true,
      builder: (_) => AlarmScreen(payload: payload),
    );
    _alarmRoute = route;
    navigator.push(route).whenComplete(() {
      if (identical(_alarmRoute, route)) {
        _alarmRoute = null;
        _isAlarmRouteOpen = false;
      }
    });
  }

  static void closeAlarmScreen() {
    final navigator = navigatorKey.currentState;
    final route = _alarmRoute;
    if (navigator == null || route == null || !route.isActive) return;
    // Remove only the alarm route so we can never accidentally pop the
    // screen underneath it if Dismiss/Snooze already closed the route.
    navigator.removeRoute(route);
    _alarmRoute = null;
    _isAlarmRouteOpen = false;
  }

  String? syncedUserId;

  @override
  void initState() {
    super.initState();
    loadTheme();
    WidgetsBinding.instance.addPostFrameCallback((_) async {
      final pending = await AlarmService.consumePendingAlarm();
      if (pending != null) {
        openAlarmScreen(pending);
      }
      final queued = _queuedAlarmPayload;
      if (queued != null) {
        openAlarmScreen(queued);
      }
    });
  }

  Future<void> loadTheme() async {
    final bool isDark = await ThemeService.loadTheme();

    themeNotifier.value =
    isDark ? ThemeMode.dark : ThemeMode.light;
  }

  Future<void> initializeCloudSync(String uid) async {
    if (syncedUserId == uid) {
      return;
    }

    syncedUserId = uid;

    // Load only this account's expenses: clears stale Hive data from any
    // previous account, fetches the cloud copy, starts the listener and pushes
    // this account's expense dates to the native alarm store.
    await ExpenseService.activateForAppStart(uid);

    // Sync this account's alarm settings. Native ensure mode preserves an
    // alarm that is already registered and still valid.
    await AlarmService.syncForCurrentUser();
  }

  static final ValueNotifier<ThemeMode> themeNotifier =
  ValueNotifier(ThemeMode.light);

  @override
  Widget build(BuildContext context) {
    return ValueListenableBuilder<ThemeMode>(
      valueListenable: themeNotifier,
      builder: (context, ThemeMode currentMode, child) {
        return MaterialApp(
          navigatorKey: navigatorKey,
          debugShowCheckedModeBanner: false,

          title: "RupeeLens",

          // LIGHT THEME
          theme: ThemeData(
            colorSchemeSeed: Colors.green,
            brightness: Brightness.light,
            useMaterial3: true,
          ),

          // DARK THEME
          darkTheme: ThemeData(
            colorSchemeSeed: Colors.green,
            brightness: Brightness.dark,
            useMaterial3: true,
          ),

          themeMode: currentMode,

          // FIREBASE AUTH PERSISTENCE
          home: SplashScreen(
            child: StreamBuilder<User?>(
              stream: AuthService.authStateChanges,
              builder: (context, snapshot) {
                if (snapshot.connectionState == ConnectionState.waiting) {
                  return const Scaffold(
                    body: Center(
                      child: CircularProgressIndicator(),
                    ),
                  );
                }

                if (snapshot.hasData && snapshot.data != null) {
                  final user = snapshot.data!;

                  initializeCloudSync(user.uid);

                  return const HomeScreen();
                }

                syncedUserId = null;

                return const LoginScreen();
              },
            ),
          ),
        );
      },
    );
  }
}
