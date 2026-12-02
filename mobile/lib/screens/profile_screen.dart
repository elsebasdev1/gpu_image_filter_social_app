import 'package:cached_network_image/cached_network_image.dart';
import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:image_picker/image_picker.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/image_saver.dart';
import '../services/image_utils.dart';
import '../services/realtime_service.dart';
import '../widgets/before_after_view.dart';
import '../widgets/server_settings_sheet.dart';
import '../widgets/user_avatar.dart';
import 'post_detail_screen.dart';

class ProfileScreen extends StatefulWidget {
  final ApiClient api;
  final RealtimeService realtime;
  final Future<void> Function() onLogout;
  final void Function(String username) onOpenProfile;
  final void Function(PostDto post) onPostPublished;

  const ProfileScreen({
    super.key,
    required this.api,
    required this.realtime,
    required this.onLogout,
    required this.onOpenProfile,
    required this.onPostPublished,
  });

  @override
  State<ProfileScreen> createState() => ProfileScreenState();
}

class ProfileScreenState extends State<ProfileScreen> {
  final _picker = ImagePicker();

  UserProfile? _me;
  final List<PostDto> _myPosts = [];
  String? _postsCursor;
  final List<JobDto> _history = [];
  String? _historyCursor;

  bool _loading = true;
  bool _loadingMorePosts = false;
  bool _loadingMoreHistory = false;
  bool _updatingAvatar = false;
  String? _error;

  @override
  void initState() {
    super.initState();
    reload();
  }

  Future<void> reload() async {
    setState(() {
      _loading = true;
      _error = null;
    });
    try {
      final me = await widget.api.getMe();
      final results = await Future.wait([
        widget.api.getUserPosts(me.username),
        widget.api.getHistory(),
      ]);
      final postsPage = results[0] as CursorPage<PostDto>;
      final historyPage = results[1] as CursorPage<JobDto>;
      if (!mounted) return;
      setState(() {
        _me = me;
        _myPosts
          ..clear()
          ..addAll(postsPage.items);
        _postsCursor = postsPage.nextCursor;
        _history
          ..clear()
          ..addAll(historyPage.items);
        _historyCursor = historyPage.nextCursor;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _error = e.toString());
    } finally {
      if (mounted) setState(() => _loading = false);
    }
  }

  Future<void> _loadMorePosts() async {
    if (_loadingMorePosts || _postsCursor == null || _me == null) return;
    setState(() => _loadingMorePosts = true);
    try {
      final page = await widget.api.getUserPosts(_me!.username, cursor: _postsCursor);
      if (!mounted) return;
      setState(() {
        _myPosts.addAll(page.items);
        _postsCursor = page.nextCursor;
      });
    } catch (_) {
    } finally {
      if (mounted) setState(() => _loadingMorePosts = false);
    }
  }

  Future<void> _loadMoreHistory() async {
    if (_loadingMoreHistory || _historyCursor == null) return;
    setState(() => _loadingMoreHistory = true);
    try {
      final page = await widget.api.getHistory(cursor: _historyCursor);
      if (!mounted) return;
      setState(() {
        _history.addAll(page.items);
        _historyCursor = page.nextCursor;
      });
    } catch (_) {
    } finally {
      if (mounted) setState(() => _loadingMoreHistory = false);
    }
  }

  Future<void> _changeAvatar() async {
    final action = await showModalBottomSheet<String>(
      context: context,
      showDragHandle: true,
      builder: (_) => SafeArea(
        child: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            ListTile(
              leading: const Icon(Icons.photo_library_outlined),
              title: const Text('Elegir foto de galería'),
              onTap: () => Navigator.pop(context, 'pick'),
            ),
            if (_me?.avatarUrl != null && _me!.avatarUrl!.isNotEmpty)
              ListTile(
                leading: const Icon(Icons.delete_outline, color: Colors.red),
                title: const Text('Quitar foto de perfil', style: TextStyle(color: Colors.red)),
                onTap: () => Navigator.pop(context, 'delete'),
              ),
          ],
        ),
      ),
    );
    if (action == null) return;

    setState(() => _updatingAvatar = true);
    try {
      if (action == 'delete') {
        final updated = await widget.api.deleteAvatar();
        if (mounted) setState(() => _me = updated);
      } else {
        final picked = await _picker.pickImage(
          source: ImageSource.gallery,
          maxWidth: 640,
          maxHeight: 640,
          imageQuality: 85,
        );
        if (picked == null) return;
        final raw = await picked.readAsBytes();
        final avatarBytes = await ImageUtils.prepareAvatar(raw);
        final updated = await widget.api.putAvatar(avatarBytes);
        if (mounted) setState(() => _me = updated);
      }
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
      }
    } finally {
      if (mounted) setState(() => _updatingAvatar = false);
    }
  }

  Future<void> _editProfile() async {
    if (_me == null) return;
    final display = TextEditingController(text: _me!.displayName ?? '');
    final bio = TextEditingController(text: _me!.bio ?? '');
    final confirmed = await showDialog<bool>(
      context: context,
      builder: (_) => AlertDialog(
        title: const Text('Editar perfil'),
        content: Column(
          mainAxisSize: MainAxisSize.min,
          children: [
            TextField(
              controller: display,
              maxLength: 60,
              decoration: const InputDecoration(labelText: 'Nombre visible', border: OutlineInputBorder()),
            ),
            const SizedBox(height: 10),
            TextField(
              controller: bio,
              maxLength: 200,
              maxLines: 3,
              decoration: const InputDecoration(labelText: 'Biografía', border: OutlineInputBorder()),
            ),
          ],
        ),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: const Text('Cancelar')),
          FilledButton(onPressed: () => Navigator.pop(context, true), child: const Text('Guardar')),
        ],
      ),
    );
    if (confirmed != true) return;
    try {
      final updated = await widget.api.updateMe(displayName: display.text, bio: bio.text);
      if (mounted) setState(() => _me = updated);
    } catch (e) {
      if (mounted) {
        ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
      }
    }
  }

  Future<void> _openJobDetail(JobDto job) async {
    await showModalBottomSheet<void>(
      context: context,
      isScrollControlled: true,
      showDragHandle: true,
      builder: (_) => DraggableScrollableSheet(
        expand: false,
        initialChildSize: 0.78,
        maxChildSize: 0.94,
        builder: (_, controller) => _JobHistorySheet(
          api: widget.api,
          job: job,
          scrollController: controller,
          onPostPublished: (post) {
            Navigator.pop(context);
            widget.onPostPublished(post);
            reload();
          },
        ),
      ),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return DefaultTabController(
      length: 2,
      child: Scaffold(
        appBar: AppBar(
          title: const Text('Mi perfil'),
          actions: [
            IconButton(
              tooltip: 'Configurar servidor',
              icon: const Icon(Icons.dns_outlined),
              onPressed: () async {
                final changed = await showServerSettingsSheet(context, widget.api);
                if (changed == true) reload();
              },
            ),
            IconButton(
              tooltip: 'Cerrar sesión',
              icon: const Icon(Icons.logout),
              onPressed: () => widget.onLogout(),
            ),
          ],
        ),
        body: _loading
            ? const Center(child: CircularProgressIndicator())
            : _error != null && _me == null
                ? Center(
                    child: Padding(
                      padding: const EdgeInsets.all(24),
                      child: Column(
                        mainAxisSize: MainAxisSize.min,
                        children: [
                          Text(_error!, textAlign: TextAlign.center),
                          const SizedBox(height: 12),
                          FilledButton(onPressed: reload, child: const Text('Reintentar')),
                        ],
                      ),
                    ),
                  )
                : Center(
                    child: ConstrainedBox(
                      constraints: const BoxConstraints(maxWidth: 720),
                      child: NestedScrollView(
                        headerSliverBuilder: (_, _) => [
                          if (_me != null)
                            SliverToBoxAdapter(
                              child: Padding(
                                padding: const EdgeInsets.all(16),
                                child: Column(
                                  crossAxisAlignment: CrossAxisAlignment.start,
                                  children: [
                                    Row(
                                      children: [
                                        Stack(
                                          children: [
                                            GestureDetector(
                                              onTap: _updatingAvatar ? null : _changeAvatar,
                                              child: UserAvatar(
                                                imageUrl: _me!.avatarUrl,
                                                label: _me!.title,
                                                radius: 38,
                                              ),
                                            ),
                                            Positioned(
                                              right: 0,
                                              bottom: 0,
                                              child: CircleAvatar(
                                                radius: 13,
                                                backgroundColor: theme.colorScheme.primary,
                                                child: _updatingAvatar
                                                    ? const SizedBox(
                                                        width: 12,
                                                        height: 12,
                                                        child: CircularProgressIndicator(
                                                          strokeWidth: 2,
                                                          color: Colors.white,
                                                        ),
                                                      )
                                                    : const Icon(Icons.camera_alt, size: 14, color: Colors.white),
                                              ),
                                            ),
                                          ],
                                        ),
                                        const SizedBox(width: 16),
                                        Expanded(
                                          child: Column(
                                            crossAxisAlignment: CrossAxisAlignment.start,
                                            children: [
                                              Text(_me!.title, style: theme.textTheme.titleLarge),
                                              Text('@${_me!.username}', style: theme.textTheme.bodyMedium),
                                              Text(
                                                _me!.email,
                                                style: theme.textTheme.bodySmall?.copyWith(
                                                  color: theme.colorScheme.onSurfaceVariant,
                                                ),
                                              ),
                                            ],
                                          ),
                                        ),
                                      ],
                                    ),
                                    if (_me!.bio != null && _me!.bio!.trim().isNotEmpty) ...[
                                      const SizedBox(height: 10),
                                      Text(_me!.bio!),
                                    ],
                                    const SizedBox(height: 12),
                                    OutlinedButton.icon(
                                      onPressed: _editProfile,
                                      icon: const Icon(Icons.edit_outlined, size: 18),
                                      label: const Text('Editar perfil'),
                                    ),
                                  ],
                                ),
                              ),
                            ),
                          const SliverToBoxAdapter(
                            child: TabBar(
                              tabs: [
                                Tab(icon: Icon(Icons.grid_on), text: 'Publicaciones'),
                                Tab(icon: Icon(Icons.history), text: 'Historial GPU'),
                              ],
                            ),
                          ),
                        ],
                        body: TabBarView(
                          children: [
                            _buildPostsTab(theme),
                            _buildHistoryTab(theme),
                          ],
                        ),
                      ),
                    ),
                  ),
      ),
    );
  }

  Widget _buildPostsTab(ThemeData theme) {
    return RefreshIndicator(
      onRefresh: reload,
      child: _myPosts.isEmpty
          ? ListView(
              children: const [
                SizedBox(height: 80),
                Center(child: Text('Aún no has publicado fotos')),
              ],
            )
          : CustomScrollView(
              slivers: [
                SliverPadding(
                  padding: const EdgeInsets.all(4),
                  sliver: SliverGrid(
                    gridDelegate: const SliverGridDelegateWithFixedCrossAxisCount(
                      crossAxisCount: 3,
                      mainAxisSpacing: 4,
                      crossAxisSpacing: 4,
                    ),
                    delegate: SliverChildBuilderDelegate(
                      (_, i) {
                        final post = _myPosts[i];
                        return InkWell(
                          onTap: () async {
                            final changed = await Navigator.push<bool>(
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
                            if (changed == true) reload();
                          },
                          child: CachedNetworkImage(
                            imageUrl: post.imageUrl,
                            fit: BoxFit.cover,
                            placeholder: (_, _) => Container(color: theme.colorScheme.surfaceContainerHighest),
                            errorWidget: (_, _, _) => const Icon(Icons.broken_image_outlined),
                          ),
                        );
                      },
                      childCount: _myPosts.length,
                    ),
                  ),
                ),
                if (_postsCursor != null)
                  SliverToBoxAdapter(
                    child: Padding(
                      padding: const EdgeInsets.all(12),
                      child: OutlinedButton(
                        onPressed: _loadingMorePosts ? null : _loadMorePosts,
                        child: _loadingMorePosts
                            ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                            : const Text('Cargar más'),
                      ),
                    ),
                  ),
              ],
            ),
    );
  }

  Widget _buildHistoryTab(ThemeData theme) {
    return RefreshIndicator(
      onRefresh: reload,
      child: _history.isEmpty
          ? ListView(
              children: const [
                SizedBox(height: 80),
                Center(child: Text('No hay procesamientos en tu historial')),
              ],
            )
          : ListView.builder(
              padding: const EdgeInsets.all(12),
              itemCount: _history.length + (_historyCursor != null ? 1 : 0),
              itemBuilder: (_, i) {
                if (i >= _history.length) {
                  return Padding(
                    padding: const EdgeInsets.symmetric(vertical: 12),
                    child: OutlinedButton(
                      onPressed: _loadingMoreHistory ? null : _loadMoreHistory,
                      child: _loadingMoreHistory
                          ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                          : const Text('Cargar más'),
                    ),
                  );
                }
                final job = _history[i];
                final thumbUrl = job.resultUrl ?? job.originalUrl;
                return Card(
                  child: ListTile(
                    onTap: () => _openJobDetail(job),
                    leading: thumbUrl != null
                        ? ClipRRect(
                            borderRadius: BorderRadius.circular(8),
                            child: CachedNetworkImage(
                              imageUrl: thumbUrl,
                              width: 52,
                              height: 52,
                              fit: BoxFit.cover,
                              errorWidget: (_, _, _) => const Icon(Icons.image_not_supported_outlined),
                            ),
                          )
                        : const Icon(Icons.memory, size: 36),
                    title: Row(
                      children: [
                        Text(job.filter, style: const TextStyle(fontWeight: FontWeight.w600)),
                        const SizedBox(width: 8),
                        _StatusPill(status: job.status),
                      ],
                    ),
                    subtitle: Text(
                      job.isFailed
                          ? (job.errorMessage ?? job.errorCode ?? 'Error')
                          : '${formatRelativeTime(job.createdAt)}'
                              '${job.metrics?.kernelMs != null ? ' · ${job.metrics!.kernelMs!.toStringAsFixed(2)} ms GPU' : ''}',
                      maxLines: 2,
                      overflow: TextOverflow.ellipsis,
                    ),
                    trailing: const Icon(Icons.chevron_right),
                  ),
                );
              },
            ),
    );
  }
}

class _StatusPill extends StatelessWidget {
  final String status;
  const _StatusPill({required this.status});

  @override
  Widget build(BuildContext context) {
    Color bg;
    Color fg;
    switch (status) {
      case 'DONE':
        bg = Colors.green.shade100;
        fg = Colors.green.shade900;
        break;
      case 'FAILED':
      case 'REJECTED':
        bg = Colors.red.shade100;
        fg = Colors.red.shade900;
        break;
      default:
        bg = Colors.amber.shade100;
        fg = Colors.amber.shade900;
    }
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 7, vertical: 2),
      decoration: BoxDecoration(color: bg, borderRadius: BorderRadius.circular(10)),
      child: Text(status, style: TextStyle(fontSize: 10, fontWeight: FontWeight.w700, color: fg)),
    );
  }
}

class _JobHistorySheet extends StatefulWidget {
  final ApiClient api;
  final JobDto job;
  final ScrollController scrollController;
  final void Function(PostDto post) onPostPublished;

  const _JobHistorySheet({
    required this.api,
    required this.job,
    required this.scrollController,
    required this.onPostPublished,
  });

  @override
  State<_JobHistorySheet> createState() => _JobHistorySheetState();
}

class _JobHistorySheetState extends State<_JobHistorySheet> {
  final _caption = TextEditingController();
  bool _saving = false;
  bool _publishing = false;

  @override
  void dispose() {
    _caption.dispose();
    super.dispose();
  }

  Future<void> _save() async {
    final url = widget.job.resultUrl;
    if (url == null || _saving) return;
    setState(() => _saving = true);
    try {
      final bytes = await widget.api.downloadBytes(url);
      await saveImageBytes(bytes, filename: 'upsglam_${widget.job.id}.jpg');
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(
        SnackBar(content: Text(kIsWeb ? 'Imagen descargada' : 'Imagen guardada en galería')),
      );
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
    } finally {
      if (mounted) setState(() => _saving = false);
    }
  }

  Future<void> _publish() async {
    if (_publishing) return;
    setState(() => _publishing = true);
    try {
      final post = await widget.api.createPost(widget.job.id, _caption.text);
      if (!mounted) return;
      widget.onPostPublished(post);
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
    } finally {
      if (mounted) setState(() => _publishing = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final job = widget.job;
    return ListView(
      controller: widget.scrollController,
      padding: const EdgeInsets.fromLTRB(16, 0, 16, 24),
      children: [
        Row(
          children: [
            Text('Filtro: ${job.filter}', style: Theme.of(context).textTheme.titleLarge),
            const SizedBox(width: 10),
            _StatusPill(status: job.status),
          ],
        ),
        const SizedBox(height: 4),
        Text('ID: ${job.id}', style: Theme.of(context).textTheme.bodySmall),
        if (job.params.isNotEmpty) ...[
          const SizedBox(height: 4),
          Text('Parámetros: ${job.params}', style: Theme.of(context).textTheme.bodySmall),
        ],
        const SizedBox(height: 12),
        if (job.originalUrl != null || job.resultUrl != null)
          BeforeAfterView(
            originalUrl: job.originalUrl,
            resultUrl: job.resultUrl,
          ),
        if (job.isFailed) ...[
          const SizedBox(height: 12),
          Container(
            padding: const EdgeInsets.all(12),
            decoration: BoxDecoration(
              color: Theme.of(context).colorScheme.errorContainer,
              borderRadius: BorderRadius.circular(10),
            ),
            child: Text(
              job.errorMessage ?? job.errorCode ?? 'Procesamiento fallido',
              style: TextStyle(color: Theme.of(context).colorScheme.onErrorContainer),
            ),
          ),
        ],
        if (job.metrics != null) ...[
          const SizedBox(height: 12),
          GpuMetricsCard(metrics: job.metrics!),
        ],
        if (job.isDone && job.resultUrl != null) ...[
          const SizedBox(height: 12),
          TextField(
            controller: _caption,
            maxLength: widget.api.effectiveConfig.limits.captionMax,
            decoration: const InputDecoration(
              labelText: 'Descripción (si deseas publicar)',
              border: OutlineInputBorder(),
            ),
          ),
          const SizedBox(height: 8),
          Row(
            children: [
              Expanded(
                child: OutlinedButton.icon(
                  onPressed: _saving ? null : _save,
                  icon: const Icon(Icons.download_outlined),
                  label: Text(kIsWeb ? 'Descargar' : 'Guardar'),
                ),
              ),
              const SizedBox(width: 10),
              Expanded(
                child: FilledButton.icon(
                  onPressed: _publishing ? null : _publish,
                  icon: const Icon(Icons.publish),
                  label: const Text('Publicar'),
                ),
              ),
            ],
          ),
        ],
      ],
    );
  }
}
