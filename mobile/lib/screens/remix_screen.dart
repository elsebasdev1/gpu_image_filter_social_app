import 'dart:async';

import 'package:flutter/material.dart';
import 'package:uuid/uuid.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/realtime_service.dart';
import '../widgets/before_after_view.dart';
import '../widgets/user_avatar.dart';

/// Remix: se aplica un filtro sobre la foto de otra publicación. Sin parámetros técnicos: el usuario solo elige un
/// estilo, ve el antes y el después y publica. Al publicar vuelve con el [PostDto] creado.
class RemixScreen extends StatefulWidget {
  final ApiClient api;
  final RealtimeService realtime;
  final PostDto source;

  const RemixScreen({
    super.key,
    required this.api,
    required this.realtime,
    required this.source,
  });

  @override
  State<RemixScreen> createState() => _RemixScreenState();
}

/// Icono de cada filtro para reconocerlo de un vistazo (los códigos vienen del servidor).
IconData iconForFilter(String code) {
  switch (code) {
    case 'media':
      return Icons.blur_on;
    case 'nitidez':
      return Icons.deblur;
    case 'laplaciano':
      return Icons.border_style;
    case 'sobel':
      return Icons.terrain;
    case 'sepia':
      return Icons.filter_vintage;
    case 'ups':
      return Icons.school_outlined;
    default:
      return Icons.auto_awesome;
  }
}

class _RemixScreenState extends State<RemixScreen> {
  final _caption = TextEditingController();
  final _uuid = const Uuid();

  List<FilterInfo> _filters = [];
  FilterInfo? _selected;
  JobDto? _job;
  String? _idempotencyKey;
  bool _loadingFilters = true;
  bool _processing = false;
  bool _publishing = false;
  String? _status;
  String? _error;

  @override
  void initState() {
    super.initState();
    _loadFilters();
  }

  @override
  void dispose() {
    _caption.dispose();
    super.dispose();
  }

  Future<void> _loadFilters() async {
    setState(() {
      _loadingFilters = true;
      _error = null;
    });
    try {
      final list = await widget.api.getFilters();
      if (!mounted) return;
      setState(() {
        _filters = list;
        _selected = list.isNotEmpty ? list.first : null;
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _error = e.toString());
    } finally {
      if (mounted) setState(() => _loadingFilters = false);
    }
  }

  void _select(FilterInfo f) {
    setState(() {
      _selected = f;
      _job = null;
      _idempotencyKey = null;
      _error = null;
    });
  }

  Future<void> _create() async {
    final filter = _selected;
    if (filter == null || _processing) return;
    _idempotencyKey ??= _uuid.v4();
    final key = _idempotencyKey!;
    setState(() {
      _processing = true;
      _error = null;
      _status = 'Preparando tu remix...';
    });
    try {
      var job = await _submit(filter, key);
      if (!mounted) return;
      if (job.isPending) {
        setState(() => _status = 'La GPU está aplicando "${filter.name}"...');
        job = await _waitForJob(job.id);
      }
      if (!mounted) return;
      setState(() {
        _job = job;
        _status = null;
        _idempotencyKey = null;
        if (!job.isDone) {
          _error = job.errorMessage ?? 'No se pudo crear el remix. Intenta con otro filtro.';
        }
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _status = null;
        _error = e.toString();
      });
    } finally {
      if (mounted) setState(() => _processing = false);
    }
  }

  Future<JobDto> _submit(FilterInfo filter, String key) async {
    const maxRetries = 2;
    for (var attempt = 0; attempt <= maxRetries; attempt++) {
      try {
        return await widget.api.remixJob(widget.source.id, filter.code, filter.defaultParams(), key);
      } on ApiException catch (e) {
        if (e.status == 429 && attempt < maxRetries) {
          final wait = (e.retryAfterSeconds ?? 3).clamp(1, 15);
          for (var s = wait; s > 0; s--) {
            if (!mounted) rethrow;
            setState(() => _status = 'Hay mucha gente usando la GPU. Reintentando en $s s...');
            await Future<void>.delayed(const Duration(seconds: 1));
          }
          continue;
        }
        rethrow;
      }
    }
    throw const ApiException(429, 'cola_llena', 'El servidor está ocupado, intenta de nuevo en unos segundos.');
  }

  Future<JobDto> _waitForJob(String jobId) async {
    final policy = widget.api.effectiveConfig.processing;
    final steps = policy.suggestedPollMs.isNotEmpty ? policy.suggestedPollMs : [100, 150, 250, 500];
    final deadline = DateTime.now().add(Duration(seconds: policy.timeoutSeconds));
    final done = Completer<void>();
    final sub = widget.realtime.events.listen((event) {
      if (event.table != 'processing_jobs' || event.record['id']?.toString() != jobId) return;
      final st = event.record['status']?.toString();
      if ((st == 'DONE' || st == 'FAILED' || st == 'REJECTED') && !done.isCompleted) done.complete();
    });
    try {
      var attempt = 0;
      while (DateTime.now().isBefore(deadline)) {
        final pause = Future<void>.delayed(Duration(milliseconds: attempt < steps.length ? steps[attempt] : steps.last));
        await (done.isCompleted ? pause : Future.any([pause, done.future]));
        attempt++;
        final job = await widget.api.getJob(jobId);
        if (!job.isPending) return job;
      }
      throw const ApiException(504, 'tiempo_agotado', 'El remix tardó demasiado. Intenta de nuevo.');
    } finally {
      await sub.cancel();
    }
  }

  Future<void> _publish() async {
    final job = _job;
    if (job == null || !job.isDone || _publishing) return;
    setState(() => _publishing = true);
    try {
      final post = await widget.api.createPost(job.id, _caption.text);
      if (!mounted) return;
      Navigator.pop(context, post);
    } catch (e) {
      if (!mounted) return;
      setState(() => _publishing = false);
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text(e.toString())));
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    final source = widget.source;
    final job = _job;
    final done = job != null && job.isDone;

    return Scaffold(
      appBar: AppBar(title: const Text('Hacer remix')),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 600),
          child: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              Row(
                children: [
                  UserAvatar(imageUrl: source.author.avatarUrl, label: source.author.title, radius: 16),
                  const SizedBox(width: 10),
                  Expanded(
                    child: Text(
                      'Foto de @${source.author.username}',
                      style: theme.textTheme.titleSmall,
                      overflow: TextOverflow.ellipsis,
                    ),
                  ),
                ],
              ),
              const SizedBox(height: 10),
              BeforeAfterView(
                originalUrl: source.imageUrl,
                resultUrl: done ? job.resultUrl : null,
                aspectRatio: source.aspectRatio,
              ),
              const SizedBox(height: 18),
              Text('Elige un estilo', style: theme.textTheme.titleMedium),
              const SizedBox(height: 10),
              if (_loadingFilters)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 16),
                  child: Center(child: CircularProgressIndicator()),
                )
              else if (_filters.isEmpty)
                TextButton(onPressed: _loadFilters, child: const Text('Reintentar'))
              else
                Wrap(
                  spacing: 8,
                  runSpacing: 8,
                  children: [
                    for (final f in _filters)
                      ChoiceChip(
                        avatar: Icon(iconForFilter(f.code), size: 18),
                        label: Text(f.name),
                        selected: _selected?.code == f.code,
                        onSelected: _processing ? null : (_) => _select(f),
                      ),
                  ],
                ),
              if (_selected != null && _selected!.description.isNotEmpty) ...[
                const SizedBox(height: 8),
                Text(
                  _selected!.description,
                  style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant),
                ),
              ],
              if (_status != null) ...[
                const SizedBox(height: 14),
                Row(
                  children: [
                    const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2)),
                    const SizedBox(width: 10),
                    Expanded(child: Text(_status!)),
                  ],
                ),
              ],
              if (_error != null) ...[
                const SizedBox(height: 14),
                Container(
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: theme.colorScheme.errorContainer,
                    borderRadius: BorderRadius.circular(10),
                  ),
                  child: Text(_error!, style: TextStyle(color: theme.colorScheme.onErrorContainer)),
                ),
              ],
              const SizedBox(height: 16),
              if (!done)
                FilledButton.icon(
                  onPressed: (_processing || _selected == null) ? null : _create,
                  icon: const Icon(Icons.auto_awesome),
                  label: Text(_processing ? 'Creando...' : 'Crear remix'),
                )
              else ...[
                TextField(
                  controller: _caption,
                  maxLength: widget.api.effectiveConfig.limits.captionMax,
                  maxLines: 2,
                  decoration: const InputDecoration(
                    labelText: 'Escribe algo (opcional)',
                    border: OutlineInputBorder(),
                  ),
                ),
                const SizedBox(height: 8),
                FilledButton.icon(
                  onPressed: _publishing ? null : _publish,
                  icon: _publishing
                      ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                      : const Icon(Icons.send),
                  label: Text(_publishing ? 'Publicando...' : 'Publicar remix'),
                ),
                const SizedBox(height: 4),
                Center(
                  child: Text(
                    'Si no te convence, elige otro estilo y vuelve a crearlo.',
                    style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant),
                  ),
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }
}
