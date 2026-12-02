import 'package:flutter/material.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import 'user_avatar.dart';

Future<void> showLikersSheet(
  BuildContext context, {
  required ApiClient api,
  required String postId,
  required void Function(String username) onOpenProfile,
}) {
  return showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    showDragHandle: true,
    builder: (_) => DraggableScrollableSheet(
      expand: false,
      initialChildSize: 0.55,
      minChildSize: 0.35,
      maxChildSize: 0.85,
      builder: (_, controller) => _LikersSheetBody(
        api: api,
        postId: postId,
        scrollController: controller,
        onOpenProfile: onOpenProfile,
      ),
    ),
  );
}

class _LikersSheetBody extends StatefulWidget {
  final ApiClient api;
  final String postId;
  final ScrollController scrollController;
  final void Function(String username) onOpenProfile;

  const _LikersSheetBody({
    required this.api,
    required this.postId,
    required this.scrollController,
    required this.onOpenProfile,
  });

  @override
  State<_LikersSheetBody> createState() => _LikersSheetBodyState();
}

class _LikersSheetBodyState extends State<_LikersSheetBody> {
  final List<LikerDto> _items = [];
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
      final page = await widget.api.getLikes(widget.postId, cursor: more ? _nextCursor : null);
      if (!mounted) return;
      setState(() {
        if (!more) _items.clear();
        _items.addAll(page.items);
        _nextCursor = page.nextCursor;
      });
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
    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.only(bottom: 8),
          child: Text('Me gusta', style: Theme.of(context).textTheme.titleMedium),
        ),
        const Divider(height: 1),
        Expanded(
          child: _loading
              ? const Center(child: CircularProgressIndicator())
              : _error != null
                  ? Center(child: Text(_error!))
                  : _items.isEmpty
                      ? const Center(child: Text('Todavía no hay me gusta'))
                      : ListView.builder(
                          controller: widget.scrollController,
                          itemCount: _items.length + (_nextCursor != null ? 1 : 0),
                          itemBuilder: (_, i) {
                            if (i >= _items.length) {
                              return Padding(
                                padding: const EdgeInsets.all(12),
                                child: OutlinedButton(
                                  onPressed: _loadingMore ? null : () => _load(more: true),
                                  child: _loadingMore
                                      ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                                      : const Text('Cargar más'),
                                ),
                              );
                            }
                            final item = _items[i];
                            return ListTile(
                              leading: UserAvatar(imageUrl: item.user.avatarUrl, label: item.user.title),
                              title: Text(item.user.title),
                              subtitle: Text('@${item.user.username}'),
                              trailing: Text(
                                formatRelativeTime(item.likedAt),
                                style: Theme.of(context).textTheme.bodySmall,
                              ),
                              onTap: () {
                                Navigator.pop(context);
                                widget.onOpenProfile(item.user.username);
                              },
                            );
                          },
                        ),
        ),
      ],
    );
  }
}
