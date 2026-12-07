import 'package:cached_network_image/cached_network_image.dart';
import 'package:flutter/material.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/realtime_service.dart';
import 'post_detail_screen.dart';

/// Cadena de remix de una publicación: de la foto original hasta ella (cada filtro encima del anterior) y,
/// debajo, los remixes que otras personas hicieron de esta foto.
class RemixChainScreen extends StatefulWidget {
  final ApiClient api;
  final RealtimeService realtime;
  final PostDto post;
  final void Function(String username) onOpenProfile;

  const RemixChainScreen({
    super.key,
    required this.api,
    required this.realtime,
    required this.post,
    required this.onOpenProfile,
  });

  @override
  State<RemixChainScreen> createState() => _RemixChainScreenState();
}

class _RemixChainScreenState extends State<RemixChainScreen> {
  List<PostDto> _chain = [];
  final List<PostDto> _remixes = [];
  String? _nextCursor;
  bool _loading = true;
  bool _loadingMore = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    _load();
  }

  Future<void> _load() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final results = await Future.wait([
        widget.api.getChain(widget.post.id),
        widget.api.getRemixes(widget.post.id),
      ]);
      if (!mounted) return;
      final page = results[1] as CursorPage<PostDto>;
      setState(() {
        _chain = results[0] as List<PostDto>;
        _remixes
          ..clear()
          ..addAll(page.items);
        _nextCursor = page.nextCursor;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _error = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _loadMore() async {
    if (_loadingMore || _nextCursor == null) return;
    setState(() => _loadingMore = true);
    try {
      final page = await widget.api.getRemixes(widget.post.id, cursor: _nextCursor);
      if (!mounted) return;
      setState(() {
        _remixes.addAll(page.items);
        _nextCursor = page.nextCursor;
      });
    } catch (_) {
      // El botón sigue disponible para reintentar.
    } finally {
      if (mounted) setState(() => _loadingMore = false);
    }
  }

  void _open(PostDto post) {
    Navigator.push(
      context,
      MaterialPageRoute(
        builder: (_) => PostDetailScreen(
          api: widget.api,
          realtime: widget.realtime,
          initialPost: post,
          onOpenProfile: widget.onOpenProfile,
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Scaffold(
      appBar: AppBar(title: const Text('Remixes')),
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
                        FilledButton(onPressed: _load, child: const Text('Reintentar')),
                      ],
                    ),
                  ),
                )
              : Center(
                  child: ConstrainedBox(
                    constraints: const BoxConstraints(maxWidth: 600),
                    child: ListView(
                      padding: const EdgeInsets.fromLTRB(16, 8, 16, 32),
                      children: [
                        if (_chain.length > 1) ...[
                          Text('Cómo llegó hasta aquí', style: theme.textTheme.titleMedium),
                          const SizedBox(height: 4),
                          Text(
                            'Cada versión parte de la foto de la anterior.',
                            style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant),
                          ),
                          const SizedBox(height: 12),
                          for (var i = 0; i < _chain.length; i++)
                            _ChainNode(
                              post: _chain[i],
                              step: i == 0 ? 'Foto original' : 'Remix $i',
                              isFirst: i == 0,
                              isLast: i == _chain.length - 1,
                              highlighted: _chain[i].id == widget.post.id,
                              onTap: () => _open(_chain[i]),
                            ),
                          const SizedBox(height: 20),
                        ],
                        Text(
                          _remixes.isEmpty
                              ? 'Aún nadie hizo un remix de esta foto'
                              : (_remixes.length == 1 && _nextCursor == null ? '1 remix de esta foto' : 'Remixes de esta foto'),
                          style: theme.textTheme.titleMedium,
                        ),
                        const SizedBox(height: 8),
                        for (final r in _remixes)
                          _RemixTile(post: r, onTap: () => _open(r)),
                        if (_nextCursor != null)
                          Padding(
                            padding: const EdgeInsets.only(top: 8),
                            child: Center(
                              child: _loadingMore
                                  ? const CircularProgressIndicator()
                                  : OutlinedButton(onPressed: _loadMore, child: const Text('Ver más')),
                            ),
                          ),
                      ],
                    ),
                  ),
                ),
    );
  }
}

class _Thumb extends StatelessWidget {
  final String url;
  final double size;
  const _Thumb({required this.url, required this.size});

  @override
  Widget build(BuildContext context) {
    return ClipRRect(
      borderRadius: BorderRadius.circular(10),
      child: SizedBox(
        width: size,
        height: size,
        child: CachedNetworkImage(
          imageUrl: url,
          fit: BoxFit.cover,
          placeholder: (_, _) => Container(color: Theme.of(context).colorScheme.surfaceContainerHighest),
          errorWidget: (_, _, _) => Container(
            color: Theme.of(context).colorScheme.surfaceContainerHighest,
            child: const Icon(Icons.broken_image_outlined),
          ),
        ),
      ),
    );
  }
}

/// Un paso de la cadena, unido al anterior y al siguiente por una línea vertical.
class _ChainNode extends StatelessWidget {
  final PostDto post;
  final String step;
  final bool isFirst;
  final bool isLast;
  final bool highlighted;
  final VoidCallback onTap;

  const _ChainNode({
    required this.post,
    required this.step,
    required this.isFirst,
    required this.isLast,
    required this.highlighted,
    required this.onTap,
  });

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final line = theme.colorScheme.outlineVariant;
    return IntrinsicHeight(
      child: Row(
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          SizedBox(
            width: 28,
            child: Column(
              children: [
                Expanded(child: Container(width: 2, color: isFirst ? Colors.transparent : line)),
                Container(
                  width: 12,
                  height: 12,
                  decoration: BoxDecoration(
                    shape: BoxShape.circle,
                    color: highlighted ? theme.colorScheme.primary : theme.colorScheme.surface,
                    border: Border.all(color: theme.colorScheme.primary, width: 2),
                  ),
                ),
                Expanded(child: Container(width: 2, color: isLast ? Colors.transparent : line)),
              ],
            ),
          ),
          Expanded(
            child: Padding(
              padding: const EdgeInsets.symmetric(vertical: 6),
              child: Material(
                color: highlighted ? theme.colorScheme.primaryContainer : theme.colorScheme.surfaceContainerLow,
                borderRadius: BorderRadius.circular(14),
                child: InkWell(
                  borderRadius: BorderRadius.circular(14),
                  onTap: onTap,
                  child: Padding(
                    padding: const EdgeInsets.all(10),
                    child: Row(
                      children: [
                        _Thumb(url: post.imageUrl, size: 64),
                        const SizedBox(width: 12),
                        Expanded(
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            children: [
                              Text(step, style: theme.textTheme.labelMedium?.copyWith(color: theme.colorScheme.primary)),
                              Text('@${post.author.username}', style: const TextStyle(fontWeight: FontWeight.w700)),
                              Text(
                                post.caption.isEmpty ? 'Filtro ${post.filter}' : '${post.filter} · ${post.caption}',
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: theme.textTheme.bodySmall,
                              ),
                            ],
                          ),
                        ),
                        if (highlighted)
                          Text('Esta', style: theme.textTheme.labelSmall?.copyWith(color: theme.colorScheme.primary)),
                      ],
                    ),
                  ),
                ),
              ),
            ),
          ),
        ],
      ),
    );
  }
}

class _RemixTile extends StatelessWidget {
  final PostDto post;
  final VoidCallback onTap;
  const _RemixTile({required this.post, required this.onTap});

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return ListTile(
      contentPadding: EdgeInsets.zero,
      onTap: onTap,
      leading: _Thumb(url: post.imageUrl, size: 56),
      title: Text('@${post.author.username}', style: const TextStyle(fontWeight: FontWeight.w600)),
      subtitle: Text(
        post.caption.isEmpty ? 'Filtro ${post.filter}' : '${post.filter} · ${post.caption}',
        maxLines: 1,
        overflow: TextOverflow.ellipsis,
      ),
      trailing: Row(
        mainAxisSize: MainAxisSize.min,
        children: [
          Icon(Icons.favorite_border, size: 16, color: theme.colorScheme.onSurfaceVariant),
          const SizedBox(width: 4),
          Text('${post.likeCount}'),
        ],
      ),
    );
  }
}
