import 'dart:async';

import 'package:flutter/material.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/realtime_service.dart';
import 'user_avatar.dart';

Future<void> showCommentsSheet(
  BuildContext context, {
  required ApiClient api,
  required RealtimeService realtime,
  required PostDto post,
  required void Function(int delta) onCountDelta,
  required void Function(String username) onOpenProfile,
}) {
  return showModalBottomSheet<void>(
    context: context,
    isScrollControlled: true,
    showDragHandle: true,
    builder: (_) => Padding(
      padding: EdgeInsets.only(bottom: MediaQuery.of(context).viewInsets.bottom),
      child: DraggableScrollableSheet(
        expand: false,
        initialChildSize: 0.7,
        minChildSize: 0.45,
        maxChildSize: 0.92,
        builder: (_, controller) => _CommentsSheetBody(
          api: api,
          realtime: realtime,
          post: post,
          scrollController: controller,
          onCountDelta: onCountDelta,
          onOpenProfile: onOpenProfile,
        ),
      ),
    ),
  );
}

class _CommentsSheetBody extends StatefulWidget {
  final ApiClient api;
  final RealtimeService realtime;
  final PostDto post;
  final ScrollController scrollController;
  final void Function(int delta) onCountDelta;
  final void Function(String username) onOpenProfile;

  const _CommentsSheetBody({
    required this.api,
    required this.realtime,
    required this.post,
    required this.scrollController,
    required this.onCountDelta,
    required this.onOpenProfile,
  });

  @override
  State<_CommentsSheetBody> createState() => _CommentsSheetBodyState();
}

class _CommentsSheetBodyState extends State<_CommentsSheetBody> {
  final List<CommentDto> _comments = [];
  final TextEditingController _input = TextEditingController();
  StreamSubscription<RealtimeEvent>? _rtSub;

  String? _nextCursor;
  bool _loading = true;
  bool _loadingMore = false;
  bool _sending = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _load();
    _rtSub = widget.realtime.events.listen((event) {
      if (event.table != 'comments') return;
      final postId = event.record['post_id']?.toString() ?? event.oldRecord['post_id']?.toString();
      if (postId != widget.post.id) return;
      if (event.type == 'INSERT' || event.type == 'DELETE') {
        _load(silent: true);
      }
    });
  }

  @override
  void dispose() {
    _rtSub?.cancel();
    _input.dispose();
    super.dispose();
  }

  Future<void> _load({bool more = false, bool silent = false}) async {
    if (more) {
      if (_loadingMore || _nextCursor == null) return;
      setState(() => _loadingMore = true);
    } else if (!silent) {
      setState(() {
        _loading = true;
        _error = null;
      });
    }
    try {
      final page = await widget.api.getComments(widget.post.id, cursor: more ? _nextCursor : null);
      if (!mounted) return;
      setState(() {
        if (!more) _comments.clear();
        _comments.addAll(page.items);
        _nextCursor = page.nextCursor;
      });
    } catch (e) {
      if (!mounted || silent) return;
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

  Future<void> _send() async {
    final text = _input.text.trim();
    if (text.isEmpty || _sending) return;
    setState(() => _sending = true);
    try {
      final created = await widget.api.addComment(widget.post.id, text);
      if (!mounted) return;
      _input.clear();
      setState(() {
        if (!_comments.any((c) => c.id == created.id)) {
          _comments.add(created);
        }
      });
      widget.onCountDelta(1);
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
      }
    } finally {
      if (mounted) setState(() => _sending = false);
    }
  }

  Future<void> _delete(CommentDto comment) async {
    try {
      await widget.api.deleteComment(widget.post.id, comment.id);
      if (!mounted) return;
      setState(() => _comments.removeWhere((c) => c.id == comment.id));
      widget.onCountDelta(-1);
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final maxLen = widget.api.effectiveConfig.limits.commentMax;
    return Column(
      children: [
        Padding(
          padding: const EdgeInsets.only(bottom: 8),
          child: Text('Comentarios', style: Theme.of(context).textTheme.titleMedium),
        ),
        const Divider(height: 1),
        Expanded(
          child: _loading
              ? const Center(child: CircularProgressIndicator())
              : _error != null
                  ? Center(child: Text(_error!))
                  : _comments.isEmpty
                      ? const Center(child: Text('Sé el primero en comentar'))
                      : ListView.builder(
                          controller: widget.scrollController,
                          itemCount: _comments.length + (_nextCursor != null ? 1 : 0),
                          itemBuilder: (_, i) {
                            if (i >= _comments.length) {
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
                            final c = _comments[i];
                            final canDelete = c.mine || widget.post.mine;
                            return ListTile(
                              leading: GestureDetector(
                                onTap: () {
                                  Navigator.pop(context);
                                  widget.onOpenProfile(c.author.username);
                                },
                                child: UserAvatar(imageUrl: c.author.avatarUrl, label: c.author.title, radius: 18),
                              ),
                              title: Row(
                                children: [
                                  GestureDetector(
                                    onTap: () {
                                      Navigator.pop(context);
                                      widget.onOpenProfile(c.author.username);
                                    },
                                    child: Text(c.author.title, style: const TextStyle(fontWeight: FontWeight.w600, fontSize: 14)),
                                  ),
                                  const SizedBox(width: 6),
                                  Text(
                                    formatRelativeTime(c.createdAt),
                                    style: Theme.of(context).textTheme.bodySmall,
                                  ),
                                ],
                              ),
                              subtitle: Padding(
                                padding: const EdgeInsets.only(top: 2),
                                child: Text(c.body),
                              ),
                              trailing: canDelete
                                  ? IconButton(
                                      icon: const Icon(Icons.delete_outline, size: 20),
                                      tooltip: 'Eliminar comentario',
                                      onPressed: () => _delete(c),
                                    )
                                  : null,
                            );
                          },
                        ),
        ),
        const Divider(height: 1),
        Padding(
          padding: const EdgeInsets.fromLTRB(12, 8, 8, 12),
          child: Row(
            children: [
              Expanded(
                child: TextField(
                  controller: _input,
                  maxLength: maxLen,
                  minLines: 1,
                  maxLines: 3,
                  textInputAction: TextInputAction.send,
                  onSubmitted: (_) => _send(),
                  decoration: const InputDecoration(
                    hintText: 'Añadir un comentario...',
                    border: OutlineInputBorder(),
                    isDense: true,
                    counterText: '',
                  ),
                ),
              ),
              const SizedBox(width: 6),
              IconButton.filled(
                onPressed: _sending ? null : _send,
                icon: _sending
                    ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.send),
              ),
            ],
          ),
        ),
      ],
    );
  }
}
