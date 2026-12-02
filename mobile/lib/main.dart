import 'package:flutter/material.dart';

import 'screens/auth_screen.dart';
import 'screens/home_shell.dart';
import 'services/api_client.dart';

Future<void> main() async {
  WidgetsFlutterBinding.ensureInitialized();
  final baseUrl = await ApiClient.loadBaseUrl();
  runApp(UpsGlamApp(api: ApiClient(baseUrl)));
}

class UpsGlamApp extends StatelessWidget {
  final ApiClient api;
  const UpsGlamApp({super.key, required this.api});

  @override
  Widget build(BuildContext context) {
    return MaterialApp(
      debugShowCheckedModeBanner: false,
      title: 'UPS Glam',
      theme: ThemeData(
        useMaterial3: true,
        colorScheme: ColorScheme.fromSeed(
          seedColor: const Color(0xFF1261A0),
          secondary: const Color(0xFFF5B700),
        ),
      ),
      home: RootPage(api: api),
    );
  }
}

class RootPage extends StatefulWidget {
  final ApiClient api;
  const RootPage({super.key, required this.api});

  @override
  State<RootPage> createState() => _RootPageState();
}

class _RootPageState extends State<RootPage> {
  bool _loading = true;
  bool _loggedIn = false;

  @override
  void initState() {
    super.initState();
    widget.api.onSessionExpired = _handleSessionExpired;
    _restore();
  }

  @override
  void dispose() {
    widget.api.onSessionExpired = null;
    super.dispose();
  }

  void _handleSessionExpired() {
    if (!mounted) return;
    setState(() => _loggedIn = false);
  }

  Future<void> _restore() async {
    final token = await widget.api.accessToken;
    try {
      await widget.api.getConfig();
    } catch (_) {}
    if (!mounted) return;
    setState(() {
      _loggedIn = token != null && token.isNotEmpty;
      _loading = false;
    });
  }

  Future<void> _logout() async {
    await widget.api.logout();
    if (mounted) setState(() => _loggedIn = false);
  }

  @override
  Widget build(BuildContext context) {
    if (_loading) {
      return const Scaffold(body: Center(child: CircularProgressIndicator()));
    }
    if (_loggedIn) {
      return HomeShell(api: widget.api, onLogout: _logout);
    }
    return AuthScreen(
      api: widget.api,
      onAuthenticated: () => setState(() => _loggedIn = true),
    );
  }
}
