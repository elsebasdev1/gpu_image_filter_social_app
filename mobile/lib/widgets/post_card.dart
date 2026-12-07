import 'package:cached_network_image/cached_network_image.dart';
import 'package:flutter/material.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/realtime_service.dart';
import '../screens/remix_chain_screen.dart';
import '../screens/remix_screen.dart';
import 'comments_sheet.dart';
import 'likers_sheet.dart';
import 'user_avatar.dart';

class PostCard extends StatelessWidget {
  final ApiClient api;
  final RealtimeService realtime;
  final PostDto post;
  final VoidCallback onToggleLike;
  final void Function(String username) onOpenProfile;
  final void Function(PostDto updated) onPostUpdated;
  final void Function(String postId) onPostDeleted;

  /// Se llama cuando el usuario publica un remix desde esta tarjeta (p. ej. para refrescar el feed).
  final void Function(PostDto remix)? onRemixPublished;

  const PostCard({
    super.key,
    required this.api,
    required this.realtime,
    required this.post,
    required this.onToggleLike,
    required this.onOpenProfile,
    required this.onPostUpdated,
    required this.onPostDeleted,
    this.onRemixPublished,
  });

  Future<void> _remix(BuildContext context) async {
    final created = await Navigator.push<PostDto>(
      context,
      MaterialPageRoute(
        builder: (_) => RemixScreen(api: api, realtime: realtime, source: post),
      ),
    );
    if (created == null) return;
    onPostUpdated(post.copyWith(remixCount: post.remixCount + 1));
    onRemixPublished?.call(created);
    if (context.mounted) {
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Remix publicado')));
    }
  }

  void _openChain(BuildContext context) {
    Navigator.push(
      context,
      MaterialPageRoute(
        builder: (_) => RemixChainScreen(
          api: api,
          realtime: realtime,
          post: post,
          onOpenProfile: onOpenProfile,
        ),
      ),
    );
  }

  Future<void> _editCaption(BuildContext context) async {
    final controller = TextEditingController(text: post.caption);
    final maxLen = api.effectiveConfig.limits.captionMax;
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (_) => AlertDialog(
        title: const Text('Editar descripción'),
        content: TextField(
          controller: controller,
          maxLength: maxLen,
          maxLines: 3,
          decoration: const InputDecoration(
            labelText: 'Descripción',
            border: OutlineInputBorder(),
          ),
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancelar')),
          FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Guardar')),
        ],
      ),
    );
    if (confirmed != true) return;
    try {
      final updated = await api.updatePost(post.id, controller.text);
      onPostUpdated(updated);
    } catch (e) {
      if (context.mounted) {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
      }
    }
  }

  Future<void> _deletePost(BuildContext context) async {
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (_) => AlertDialog(
        title: const Text('Eliminar publicación'),
        content: const Text('Esta acción borrará la publicación y sus comentarios de forma permanente.'),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancelar')),
          FilledButton(
            style: FilledButton.styleFrom(backgroundColor: Theme.of(context).colorScheme.error),
            onPressed: () => Navigator.pop(context, true),
            child: const Text('Eliminar'),
          ),
        ],
      ),
    );
    if (confirmed != true) return;
    try {
      await api.deletePost(post.id);
      onPostDeleted(post.id);
    } catch (e) {
      if (context.mounted) {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
      }
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Card(
      margin: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
      clipBehavior: Clip.antiAlias,
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          ListTile(
            contentPadding: const EdgeInsets.symmetric(horizontal: 12, vertical: 2),
            leading: GestureDetector(
              onTap: () => onOpenProfile(post.author.username),
              child: UserAvatar(imageUrl: post.author.avatarUrl, label: post.author.title),
            ),
            title: GestureDetector(
              onTap: () => onOpenProfile(post.author.username),
              child: Text(post.author.title, style: const TextStyle(fontWeight: FontWeight.w600)),
            ),
            subtitle: Text(
              '@${post.author.username} · ${formatRelativeTime(post.createdAt)}',
              style: theme.textTheme.bodySmall,
            ),
            trailing: Row(
              mainAxisSize: MainAxisSize.min,
              children: [
                if (post.filter.isNotEmpty)
                  Container(
                    padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
                    decoration: BoxDecoration(
                      color: theme.colorScheme.secondaryContainer,
                      borderRadius: BorderRadius.circular(12),
                    ),
                    child: Text(
                      post.filter,
                      style: TextStyle(
                        fontSize: 11,
                        fontWeight: FontWeight.w600,
                        color: theme.colorScheme.onSecondaryContainer,
                      ),
                    ),
                  ),
                if (post.mine)
                  PopupMenuButton<String>(
                    onSelected: (value) {
                      if (value == 'edit') _editCaption(context);
                      if (value == 'delete') _deletePost(context);
                    },
                    itemBuilder: (_) => const [
                      PopupMenuItem(value: 'edit', child: Text('Editar descripción')),
                      PopupMenuItem(value: 'delete', child: Text('Eliminar')),
                    ],
                  ),
              ],
            ),
          ),
          if (post.remixOf != null)
            InkWell(
              onTap: () => _openChain(context),
              child: Padding(
                padding: const EdgeInsets.fromLTRB(16, 0, 16, 10),
                child: Row(
                  children: [
                    Icon(Icons.autorenew, size: 16, color: theme.colorScheme.primary),
                    const SizedBox(width: 6),
                    Flexible(
                      child: Text(
                        'Remix de @${post.remixOf!.username}',
                        overflow: TextOverflow.ellipsis,
                        style: TextStyle(
                          fontSize: 13,
                          fontWeight: FontWeight.w600,
                          color: theme.colorScheme.primary,
                        ),
                      ),
                    ),
                    Icon(Icons.chevron_right, size: 16, color: theme.colorScheme.primary),
                  ],
                ),
              ),
            ),
          GestureDetector(
            onDoubleTap: () {
              if (!post.likedByMe) onToggleLike();
            },
            child: AspectRatio(
              aspectRatio: post.aspectRatio,
              child: CachedNetworkImage(
                imageUrl: post.imageUrl,
                fit: BoxFit.cover,
                placeholder: (_, _) => Container(
                  color: theme.colorScheme.surfaceContainerHighest,
                  child: const Center(child: CircularProgressIndicator(strokeWidth: 2)),
                ),
                errorWidget: (_, _, _) => Container(
                  color: theme.colorScheme.surfaceContainerHighest,
                  child: const Center(child: Icon(Icons.broken_image_outlined, size: 40)),
                ),
              ),
            ),
          ),
          Padding(
            padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
            child: Row(
              children: [
                IconButton(
                  onPressed: onToggleLike,
                  icon: Icon(
                    post.likedByMe ? Icons.favorite : Icons.favorite_border,
                    color: post.likedByMe ? Colors.red : null,
                  ),
                ),
                InkWell(
                  onTap: () => showLikersSheet(context, api: api, postId: post.id, onOpenProfile: onOpenProfile),
                  borderRadius: BorderRadius.circular(8),
                  child: Padding(
                    padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 4),
                    child: Text('${post.likeCount}', style: const TextStyle(fontWeight: FontWeight.w600)),
                  ),
                ),
                const SizedBox(width: 8),
                IconButton(
                  onPressed: () => showCommentsSheet(
                    context,
                    api: api,
                    realtime: realtime,
                    post: post,
                    onOpenProfile: onOpenProfile,
                    onCountDelta: (delta) {
                      final next = (post.commentCount + delta).clamp(0, 1 << 30);
                      onPostUpdated(post.copyWith(commentCount: next));
                    },
                  ),
                  icon: const Icon(Icons.chat_bubble_outline),
                ),
                Text('${post.commentCount}', style: const TextStyle(fontWeight: FontWeight.w600)),
                const Spacer(),
                OutlinedButton.icon(
                  onPressed: () => _remix(context),
                  icon: const Icon(Icons.autorenew, size: 18),
                  label: const Text('Remix'),
                  style: OutlinedButton.styleFrom(
                    visualDensity: VisualDensity.compact,
                    padding: const EdgeInsets.symmetric(horizontal: 12),
                    shape: const StadiumBorder(),
                  ),
                ),
                const SizedBox(width: 4),
              ],
            ),
          ),
          if (post.remixCount > 0)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 6),
              child: InkWell(
                onTap: () => _openChain(context),
                child: Text(
                  post.remixCount == 1 ? 'Ver 1 remix' : 'Ver ${post.remixCount} remixes',
                  style: TextStyle(fontSize: 13, color: theme.colorScheme.onSurfaceVariant),
                ),
              ),
            ),
          if (post.caption.isNotEmpty)
            Padding(
              padding: const EdgeInsets.fromLTRB(16, 0, 16, 12),
              child: Text.rich(
                TextSpan(
                  children: [
                    TextSpan(text: '${post.author.username} ', style: const TextStyle(fontWeight: FontWeight.w700)),
                    TextSpan(text: post.caption),
                  ],
                ),
              ),
            )
          else
            const SizedBox(height: 8),
        ],
      ),
    );
  }
}
