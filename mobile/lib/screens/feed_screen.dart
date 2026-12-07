import 'dart:async';

import 'package:flutter/material.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/realtime_service.dart';
import '../widgets/post_card.dart';
import '../widgets/server_settings_sheet.dart';
import '../widgets/user_avatar.dart';

class FeedScreen extends StatefulWidget {
  final ApiClient api;
  final RealtimeService realtime;
  final void Function(String username) onOpenProfile;

  const FeedScreen({
    super.key,
    required this.api,
    required this.realtime,
    required this.onOpenProfile,
  });

  @override
  State<FeedScreen> createState() => FeedScreenState();
}

class FeedScreenState extends State<FeedScreen> {
  final List<PostDto> _posts = [];
  final ScrollController _scroll = ScrollController();
  StreamSubscription<RealtimeEvent>? _rtSub;

  String? _nextCursor;
  bool _loading = true;
  bool _loadingMore = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    reload();
    _scroll.addListener(_onScroll);
    _rtSub = widget.realtime.events.listen(_handleRealtime);
  }

  @override
  void dispose() {
    _rtSub?.cancel();
    _scroll.dispose();
    super.dispose();
  }

  void _onScroll() {
    if (_scroll.position.pixels >= _scroll.position.maxScrollExtent - 360) {
      loadMore();
    }
  }

  Future<void> _handleRealtime(RealtimeEvent event) async {
    if (!mounted) return;
    if (event.table == 'posts') {
      if (event.type == 'INSERT') {
        final id = event.record['id']?.toString();
        final parent = event.record['parent_post_id']?.toString();
        if (parent != null && _posts.any((p) => p.id == parent)) {
          _refreshSinglePost(parent);   // alguien hizo un remix de una foto visible: actualiza su contador
        }
        if (id != null && !_posts.any((p) => p.id == id)) {
          try {
            final created = await widget.api.getPost(id);
            if (!mounted) return;
            setState(() {
              if (!_posts.any((p) => p.id == created.id)) {
                _posts.insert(0, created);
              }
            });
          } catch (_) {
            await reload(silent: true);
          }
        }
      } else if (event.type == 'UPDATE') {
        final id = event.record['id']?.toString();
        if (id != null && _posts.any((p) => p.id == id)) {
          _refreshSinglePost(id);
        }
      } else if (event.type == 'DELETE') {
        final id = event.oldRecord['id']?.toString() ?? event.record['id']?.toString();
        if (id != null) {
          setState(() => _posts.removeWhere((p) => p.id == id));
        }
      }
    } else if (event.table == 'likes' || event.table == 'comments') {
      final postId = event.record['post_id']?.toString() ?? event.oldRecord['post_id']?.toString();
      if (postId != null && _posts.any((p) => p.id == postId)) {
        _refreshSinglePost(postId);
      }
    }
  }

  Future<void> _refreshSinglePost(String postId) async {
    try {
      final updated = await widget.api.getPost(postId);
      if (!mounted) return;
      final idx = _posts.indexWhere((p) => p.id == postId);
      if (idx != -1) {
        setState(() => _posts[idx] = updated);
      }
    } catch (_) {}
  }

  Future<void> reload({bool silent = false}) async {
    if (!silent) {
      setState(() {
        _loading = true;
        _error = null;
      });
    }
    try {
      final page = await widget.api.getFeed(limit: widget.api.effectiveConfig.limits.defaultPageSize);
      if (!mounted) return;
      setState(() {
        _posts
          ..clear()
          ..addAll(page.items);
        _nextCursor = page.nextCursor;
        _error = null;
      });
    } catch (e) {
      if (!mounted) return;
      if (!silent || _posts.isEmpty) {
        setState(() => _error = e.toString());
      }
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> loadMore() async {
    if (_loadingMore || _nextCursor == null) return;
    setState(() => _loadingMore = true);
    try {
      final page = await widget.api.getFeed(
        cursor: _nextCursor,
        limit: widget.api.effectiveConfig.limits.defaultPageSize,
      );
      if (!mounted) return;
      setState(() {
        for (final item in page.items) {
          if (!_posts.any((p) => p.id == item.id)) {
            _posts.add(item);
          }
        }
        _nextCursor = page.nextCursor;
      });
    } catch (_) {
    } finally {
      if (mounted) setState(() => _loadingMore = false);
    }
  }

  Future<void> _toggleLike(int index) async {
    final post = _posts[index];
    final wasLiked = post.likedByMe;
    final optimisticCount = (post.likeCount + (wasLiked ? -1 : 1)).clamp(0, 1 << 30);
    setState(() {
      _posts[index] = post.copyWith(likedByMe: !wasLiked, likeCount: optimisticCount);
    });
    try {
      final res = wasLiked ? await widget.api.unlikePost(post.id) : await widget.api.likePost(post.id);
      if (!mounted) return;
      final currentIdx = _posts.indexWhere((p) => p.id == post.id);
      if (currentIdx != -1) {
        setState(() {
          _posts[currentIdx] = _posts[currentIdx].copyWith(likedByMe: res.liked, likeCount: res.likeCount);
        });
      }
    } catch (e) {
      if (!mounted) return;
      final currentIdx = _posts.indexWhere((p) => p.id == post.id);
      if (currentIdx != -1) {
        setState(() => _posts[currentIdx] = post);
      }
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(
        title: const Text('UPS Glam'),
        actions: [
          IconButton(
            tooltip: 'Buscar usuarios',
            icon: const Icon(Icons.search),
            onPressed: () async {
              final username = await showSearch<String?>(
                context: context,
                delegate: _UserSearchDelegate(widget.api),
              );
              if (username != null && username.isNotEmpty) {
                widget.onOpenProfile(username);
              }
            },
          ),
          IconButton(
            tooltip: 'Configurar servidor',
            icon: const Icon(Icons.dns_outlined),
            onPressed: () async {
              final changed = await showServerSettingsSheet(context, widget.api);
              if (changed == true) reload();
            },
          ),
        ],
      ),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : _error != null && _posts.isEmpty
              ? Center(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        const Icon(Icons.cloud_off_outlined, size: 48),
                        const SizedBox(height: 12),
                        Text(_error!, textAlign: TextAlign.center),
                        const SizedBox(height: 12),
                        FilledButton(onPressed: () => reload(), child: const Text('Reintentar')),
                      ],
                    ),
                  ),
                )
              : RefreshIndicator(
                  onRefresh: () => reload(),
                  child: _posts.isEmpty
                      ? ListView(
                          children: const [
                            SizedBox(height: 140),
                            Center(child: Text('Aún no hay publicaciones. ¡Crea la primera!')),
                          ],
                        )
                      : Center(
                          child: ConstrainedBox(
                            constraints: const BoxConstraints(maxWidth: 600),
                            child: ListView.builder(
                              controller: _scroll,
                              itemCount: _posts.length + (_nextCursor != null ? 1 : 0),
                              itemBuilder: (_, i) {
                                if (i >= _posts.length) {
                                  return Padding(
                                    padding: const EdgeInsets.symmetric(vertical: 20),
                                    child: Center(
                                      child: _loadingMore
                                          ? const CircularProgressIndicator()
                                          : OutlinedButton(onPressed: loadMore, child: const Text('Cargar más')),
                                    ),
                                  );
                                }
                                final post = _posts[i];
                                return PostCard(
                                  api: widget.api,
                                  realtime: widget.realtime,
                                  post: post,
                                  onToggleLike: () => _toggleLike(i),
                                  onOpenProfile: widget.onOpenProfile,
                                  onPostUpdated: (updated) {
                                    final idx = _posts.indexWhere((p) => p.id == updated.id);
                                    if (idx != -1) setState(() => _posts[idx] = updated);
                                  },
                                  onPostDeleted: (postId) {
                                    setState(() => _posts.removeWhere((p) => p.id == postId));
                                  },
                                  onRemixPublished: (_) => reload(silent: true),
                                );
                              },
                            ),
                          ),
                        ),
                ),
    );
  }
}

class _UserSearchDelegate extends SearchDelegate<String?> {
  final ApiClient api;
  _UserSearchDelegate(this.api) : super(searchFieldLabel: 'Buscar usuario o nombre');

  @override
  List<Widget>? buildActions(BuildContext context) {
    return [
      if (query.isNotEmpty)
        IconButton(
          icon: const Icon(Icons.clear),
          onPressed: () => query = '',
        ),
    ];
  }

  @override
  Widget? buildLeading(BuildContext context) {
    return IconButton(
      icon: const Icon(Icons.arrow_back),
      onPressed: () => close(context, null),
    );
  }

  @override
  Widget buildResults(BuildContext context) => _buildMatches();

  @override
  Widget buildSuggestions(BuildContext context) => _buildMatches();

  Widget _buildMatches() {
    final trimmed = query.trim();
    if (trimmed.isEmpty) {
      return const Center(child: Text('Escribe un usuario o nombre visible'));
    }
    return FutureBuilder<List<UserSummary>>(
      future: api.searchUsers(trimmed),
      builder: (context, snapshot) {
        if (snapshot.connectionState == ConnectionState.waiting) {
          return const Center(child: CircularProgressIndicator());
        }
        if (snapshot.hasError) {
          return Center(child: Text(snapshot.error.toString()));
        }
        final users = snapshot.data ?? const [];
        if (users.isEmpty) {
          return const Center(child: Text('No se encontraron usuarios'));
        }
        return ListView.builder(
          itemCount: users.length,
          itemBuilder: (_, i) {
            final u = users[i];
            return ListTile(
              leading: UserAvatar(imageUrl: u.avatarUrl, label: u.title),
              title: Text(u.title),
              subtitle: Text('@${u.username}'),
              onTap: () => close(context, u.username),
            );
          },
        );
      },
    );
  }
}
