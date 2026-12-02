import 'package:cached_network_image/cached_network_image.dart';
import 'package:flutter/material.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/realtime_service.dart';
import '../widgets/user_avatar.dart';
import 'post_detail_screen.dart';

class PublicProfileScreen extends StatefulWidget {
  final ApiClient api;
  final RealtimeService realtime;
  final String username;

  const PublicProfileScreen({
    super.key,
    required this.api,
    required this.realtime,
    required this.username,
  });

  @override
  State<PublicProfileScreen> createState() => _PublicProfileScreenState();
}

class _PublicProfileScreenState extends State<PublicProfileScreen> {
  PublicProfile? _profile;
  final List<PostDto> _posts = [];
  String? _nextCursor;
  bool _loading = true;
  bool _loadingMore = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load({bool more = false}) async {
    if (more) {
      if (_loadingMore || _nextCursor == null) return;
      setState(() => _loadingMore = true);
    } else {
      setState(() {
        _loading = true;
        _error = null;
      });
    }
    try {
      if (!more) {
        final profile = await widget.api.getUserProfile(widget.username);
        final page = await widget.api.getUserPosts(widget.username);
        if (!mounted) return;
        setState(() {
          _profile = profile;
          _posts
            ..clear()
            ..addAll(page.items);
          _nextCursor = page.nextCursor;
        });
      } else {
        final page = await widget.api.getUserPosts(widget.username, cursor: _nextCursor);
        if (!mounted) return;
        setState(() {
          _posts.addAll(page.items);
          _nextCursor = page.nextCursor;
        });
      }
    } catch (e) {
      if (!mounted) return;
      setState(() => _error = e.toString());
    } finally {
      if (mounted) {
        setState(() {
          _loading = false;
          _loadingMore = false;
        });
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Scaffold(
      appBar: AppBar(title: Text('@${widget.username}')),
      body: _loading
          ? const Center(child: CircularProgressIndicator())
          : _error != null
              ? Center(
                  child: Padding(
                    padding: const EdgeInsets.all(24),
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Text(_error!, textAlign: TextAlign.center),
                        const SizedBox(height: 12),
                        OutlinedButton(onPressed: () => _load(), child: const Text('Reintentar')),
                      ],
                    ),
                  ),
                )
              : RefreshIndicator(
                  onRefresh: () => _load(),
                  child: Center(
                    child: ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 720),
                      child: CustomScrollView(
                        slivers: [
                          if (_profile != null)
                            SliverToBoxAdapter(
                              child: Padding(
                                padding: const EdgeInsets.all(16),
                                child: Row(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  children: [
                                    UserAvatar(
                                      imageUrl: _profile!.avatarUrl,
                                      label: _profile!.title,
                                      radius: 36,
                                    ),
                                    const SizedBox(width: 16),
                                    Expanded(
                                      child: Column(
                                        crossAxisAlignment: CrossAxisAlignment.start,
                                        children: [
                                          Text(_profile!.title, style: theme.textTheme.titleLarge),
                                          Text(
                                            '@${_profile!.username} · ${_profile!.postCount} publicaciones',
                                            style: theme.textTheme.bodySmall?.copyWith(
                                              color: theme.colorScheme.onSurfaceVariant,
                                            ),
                                          ),
                                          if (_profile!.bio != null && _profile!.bio!.trim().isNotEmpty) ...[
                                            const SizedBox(height: 6),
                                            Text(_profile!.bio!),
                                          ],
                                        ],
                                      ),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                          const SliverToBoxAdapter(child: Divider(height: 1)),
                          if (_posts.isEmpty)
                            const SliverFillRemaining(
                              hasScrollBody: false,
                              child: Center(child: Text('Sin publicaciones todavía')),
                            )
                          else
                            SliverPadding(
                              padding: const EdgeInsets.all(4),
                              sliver: SliverGrid(
                                gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                                  crossAxisCount: 3,
                                  mainAxisSpacing: 4,
                                  crossAxisSpacing: 4,
                                ),
                                delegate: SliverChildBuilderDelegate(
                                  (context, index) {
                                    final post = _posts[index];
                                    return InkWell(
                                      onTap: () async {
                                        final deleted = await Navigator.push<bool>(
                                          context,
                                          MaterialPageRoute(
                                            builder: (_) => PostDetailScreen(
                                              api: widget.api,
                                              realtime: widget.realtime,
                                              initialPost: post,
                                              onOpenProfile: (u) {
                                                if (u != widget.username) {
                                                  Navigator.push(
                                                    context,
                                                    MaterialPageRoute(
                                                      builder: (_) => PublicProfileScreen(
                                                        api: widget.api,
                                                        realtime: widget.realtime,
                                                        username: u,
                                                      ),
                                                    ),
                                                  );
                                                }
                                              },
                                            ),
                                          ),
                                        );
                                        if (deleted == true) _load();
                                      },
                                      child: CachedNetworkImage(
                                        imageUrl: post.imageUrl,
                                        fit: BoxFit.cover,
                                        placeholder: (_, _) => Container(color: theme.colorScheme.surfaceContainerHighest),
                                        errorWidget: (_, _, _) => const Icon(Icons.broken_image_outlined),
                                      ),
                                    );
                                  },
                                  childCount: _posts.length,
                                ),
                              ),
                            ),
                          if (_nextCursor != null)
                            SliverToBoxAdapter(
                              child: Padding(
                                padding: const EdgeInsets.all(16),
                                child: OutlinedButton(
                                  onPressed: _loadingMore ? null : () => _load(more: true),
                                  child: _loadingMore
                                      ? const SizedBox(
                                          width: 18,
                                          height: 18,
                                          child: CircularProgressIndicator(strokeWidth: 2),
                                        )
                                      : const Text('Cargar más publicaciones'),
                                ),
                              ),
                            ),
                        ],
                      ),
                    ),
                  ),
                ),
    );
  }
}
