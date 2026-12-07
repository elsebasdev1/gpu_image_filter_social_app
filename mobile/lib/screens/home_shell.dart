import 'dart:async';

import 'package:flutter/material.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/realtime_service.dart';
import 'create_screen.dart';
import 'feed_screen.dart';
import 'profile_screen.dart';
import 'post_detail_screen.dart';
import 'public_profile_screen.dart';

class HomeShell extends StatefulWidget {
  final ApiClient api;
  final Future<void> Function() onLogout;

  const HomeShell({
    super.key,
    required this.api,
    required this.onLogout,
  });

  @override
  State<HomeShell> createState() => _HomeShellState();
}

class _HomeShellState extends State<HomeShell> {
  final RealtimeService _realtime = RealtimeService();
  final GlobalKey<FeedScreenState> _feedKey = GlobalKey<FeedScreenState>();
  final GlobalKey<ProfileScreenState> _profileKey = GlobalKey<ProfileScreenState>();

  StreamSubscription<RealtimeEvent>? _remixSub;
  int _index = 0;

  @override
  void initState() {
    super.initState();
    _initRealtime();
    _remixSub = _realtime.events.listen(_onRealtime);
  }

  /// Avisa en vivo cuando otra persona hace un remix de una foto mía.
  Future<void> _onRealtime(RealtimeEvent event) async {
    if (event.table != 'posts' || event.type != 'INSERT') return;
    final parent = event.record['parent_post_id']?.toString();
    final id = event.record['id']?.toString();
    if (parent == null || parent.isEmpty || id == null) return;
    try {
      final me = await widget.api.userId;
      final created = await widget.api.getPost(id);
      if (!mounted || created.mine || me == null || created.remixOf?.userId != me) return;
      ScaffoldMessenger.of(context)
        ..hideCurrentSnackBar()
        ..showSnackBar(SnackBar(
          content: Text('@${created.author.username} hizo un remix de tu foto'),
          action: SnackBarAction(
            label: 'Ver',
            onPressed: () => Navigator.push(
              context,
              MaterialPageRoute(
                builder: (_) => PostDetailScreen(
                  api: widget.api,
                  realtime: _realtime,
                  initialPost: created,
                  onOpenProfile: _openUserProfile,
                ),
              ),
            ),
          ),
        ));
    } catch (_) {}
  }

  Future<void> _initRealtime() async {
    try {
      final config = await widget.api.getConfig();
      var token = await widget.api.accessToken;
      var uid = await widget.api.userId;
      if (uid == null || uid.isEmpty) {
        try {
          final me = await widget.api.getMe();
          uid = me.id;
        } catch (_) {}
      }
      token ??= await widget.api.accessToken;
      if (token != null && token.isNotEmpty) {
        widget.api.onTokenRefreshed = _realtime.updateAccessToken;
        await _realtime.connect(config: config, accessToken: token, userId: uid);
      }
    } catch (_) {
      // Realtime will reconnect or fall back to manual refresh / polling.
    }
  }

  @override
  void dispose() {
    _remixSub?.cancel();
    widget.api.onTokenRefreshed = null;
    _realtime.dispose();
    super.dispose();
  }

  void _openUserProfile(String username) {
    Navigator.push(
      context,
      MaterialPageRoute(
        builder: (_) => PublicProfileScreen(
          api: widget.api,
          realtime: _realtime,
          username: username,
        ),
      ),
    );
  }

  void _handlePostPublished(PostDto _) {
    setState(() => _index = 0);
    _feedKey.currentState?.reload(silent: true);
    _profileKey.currentState?.reload();
  }

  @override
  Widget build(BuildContext context) {
    final pages = [
      FeedScreen(
        key: _feedKey,
        api: widget.api,
        realtime: _realtime,
        onOpenProfile: _openUserProfile,
      ),
      CreateScreen(
        api: widget.api,
        realtime: _realtime,
        onPostPublished: _handlePostPublished,
      ),
      ProfileScreen(
        key: _profileKey,
        api: widget.api,
        realtime: _realtime,
        onLogout: widget.onLogout,
        onOpenProfile: _openUserProfile,
        onPostPublished: _handlePostPublished,
      ),
    ];

    final wide = MediaQuery.sizeOf(context).width >= 720;

    if (wide) {
      return Scaffold(
        body: Row(
          children: [
            NavigationRail(
              selectedIndex: _index,
              labelType: NavigationRailLabelType.all,
              onDestinationSelected: (v) {
                setState(() => _index = v);
                if (v == 2) _profileKey.currentState?.reload();
              },
              destinations: const [
                NavigationRailDestination(
                  icon: Icon(Icons.home_outlined),
                  selectedIcon: Icon(Icons.home),
                  label: Text('Feed'),
                ),
                NavigationRailDestination(
                  icon: Icon(Icons.add_circle_outline),
                  selectedIcon: Icon(Icons.add_circle),
                  label: Text('Crear'),
                ),
                NavigationRailDestination(
                  icon: Icon(Icons.person_outline),
                  selectedIcon: Icon(Icons.person),
                  label: Text('Perfil'),
                ),
              ],
            ),
            const VerticalDivider(width: 1),
            Expanded(child: IndexedStack(index: _index, children: pages)),
          ],
        ),
      );
    }

    return Scaffold(
      body: IndexedStack(index: _index, children: pages),
      bottomNavigationBar: NavigationBar(
        selectedIndex: _index,
        onDestinationSelected: (v) {
          setState(() => _index = v);
          if (v == 2) _profileKey.currentState?.reload();
        },
        destinations: const [
          NavigationDestination(
            icon: Icon(Icons.home_outlined),
            selectedIcon: Icon(Icons.home),
            label: 'Feed',
          ),
          NavigationDestination(
            icon: Icon(Icons.add_circle_outline),
            selectedIcon: Icon(Icons.add_circle),
            label: 'Crear',
          ),
          NavigationDestination(
            icon: Icon(Icons.person_outline),
            selectedIcon: Icon(Icons.person),
            label: 'Perfil',
          ),
        ],
      ),
    );
  }
}
