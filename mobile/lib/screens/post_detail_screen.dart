import 'package:flutter/material.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/realtime_service.dart';
import '../widgets/post_card.dart';

class PostDetailScreen extends StatefulWidget {
  final ApiClient api;
  final RealtimeService realtime;
  final PostDto initialPost;
  final void Function(String username) onOpenProfile;

  const PostDetailScreen({
    super.key,
    required this.api,
    required this.realtime,
    required this.initialPost,
    required this.onOpenProfile,
  });

  @override
  State<PostDetailScreen> createState() => _PostDetailScreenState();
}

class _PostDetailScreenState extends State<PostDetailScreen> {
  late PostDto _post;

  @override
  void initState() {
    super.initState();
    _post = widget.initialPost;
  }

  Future<void> _toggleLike() async {
    final wasLiked = _post.likedByMe;
    final optimisticCount = (_post.likeCount + (wasLiked ? -1 : 1)).clamp(0, 1 << 30);
    setState(() {
      _post = _post.copyWith(likedByMe: !wasLiked, likeCount: optimisticCount);
    });
    try {
      final res = wasLiked ? await widget.api.unlikePost(_post.id) : await widget.api.likePost(_post.id);
      if (!mounted) return;
      setState(() {
        _post = _post.copyWith(likedByMe: res.liked, likeCount: res.likeCount);
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _post = _post.copyWith(likedByMe: wasLiked, likeCount: widget.initialPost.likeCount);
      });
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
    }
  }

  @override
  Widget build(BuildContext context) {
    return Scaffold(
      appBar: AppBar(title: const Text('Publicación')),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 600),
          child: ListView(
            padding: const EdgeInsets.symmetric(vertical: 8),
            children: [
              PostCard(
                api: widget.api,
                realtime: widget.realtime,
                post: _post,
                onToggleLike: _toggleLike,
                onOpenProfile: widget.onOpenProfile,
                onPostUpdated: (updated) => setState(() => _post = updated),
                onPostDeleted: (_) => Navigator.pop(context, true),
              ),
            ],
          ),
        ),
      ),
    );
  }
}
