import 'dart:async';

import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';
import 'package:image_picker/image_picker.dart';
import 'package:uuid/uuid.dart';

import '../models/models.dart';
import '../services/api_client.dart';
import '../services/image_saver.dart';
import '../services/image_utils.dart';
import '../services/realtime_service.dart';
import '../widgets/before_after_view.dart';

class CreateScreen extends StatefulWidget {
  final ApiClient api;
  final RealtimeService realtime;
  final void Function(PostDto post) onPostPublished;

  const CreateScreen({
    super.key,
    required this.api,
    required this.realtime,
    required this.onPostPublished,
  });

  @override
  State<CreateScreen> createState() => _CreateScreenState();
}

class _CreateScreenState extends State<CreateScreen> {
  final _picker = ImagePicker();
  final _caption = TextEditingController();
  final _uuid = const Uuid();

  Uint8List? _imageBytes;
  List<FilterInfo> _filters = [];
  FilterInfo? _selectedFilter;
  Map<String, dynamic> _paramValues = {};

  JobDto? _job;
  String? _idempotencyKey;
  bool _loadingFilters = true;
  bool _processing = false;
  bool _saving = false;
  bool _publishing = false;
  bool _published = false;
  String? _statusText;
  String? _errorText;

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
    setState(() => _loadingFilters = true);
    try {
      final list = await widget.api.getFilters();
      if (!mounted) return;
      setState(() {
        _filters = list;
        if (_filters.isNotEmpty) {
          _selectFilter(_filters.first, resetKey: true);
        }
      });
    } catch (e) {
      if (!mounted) return;
      setState(() => _errorText = e.toString());
    } finally {
      if (mounted) setState(() => _loadingFilters = false);
    }
  }

  void _selectFilter(FilterInfo filter, {bool resetKey = true}) {
    _selectedFilter = filter;
    _paramValues = filter.defaultParams();
    if (resetKey) {
      _idempotencyKey = null;
      _job = null;
      _published = false;
      _errorText = null;
    }
  }

  Future<void> _pickImage(ImageSource source) async {
    try {
      final policy = widget.api.effectiveConfig.images;
      final picked = await _picker.pickImage(
        source: source,
        maxWidth: policy.maxLongSidePx.toDouble(),
        maxHeight: policy.maxLongSidePx.toDouble(),
        imageQuality: policy.jpegQuality,
      );
      if (picked == null) return;
      final raw = await picked.readAsBytes();
      final prepared = await ImageUtils.prepareForUpload(
        raw,
        maxLongSidePx: policy.maxLongSidePx,
        quality: policy.jpegQuality,
      );
      if (!mounted) return;
      setState(() {
        _imageBytes = prepared;
        _job = null;
        _idempotencyKey = null;
        _published = false;
        _errorText = null;
        _statusText = null;
      });
    } catch (e) {
      if (!mounted) return;
      ScaffoldMessenger.of(context).showSnackBar(SnackBar(content: Text('No se pudo cargar la foto: $e')));
    }
  }

  Future<void> _processImage() async {
    final bytes = _imageBytes;
    final filter = _selectedFilter;
    if (bytes == null || filter == null || _processing) return;

    _idempotencyKey ??= _uuid.v4();
    final key = _idempotencyKey!;

    setState(() {
      _processing = true;
      _errorText = null;
      _published = false;
      _statusText = 'Enviando imagen al servidor...';
    });

    try {
      JobDto current = await _submitWithQueueRetry(bytes, filter.code, _paramValues, key);
      if (!mounted) return;
      setState(() {
        _job = current;
        _statusText = current.isPending ? 'Procesando en GPU (${filter.name})...' : null;
      });

      if (current.isPending) {
        current = await _waitForJobCompletion(current.id);
      }

      if (!mounted) return;
      setState(() {
        _job = current;
        _statusText = null;
        _idempotencyKey = null;
        if (!current.isDone) {
          _errorText = current.errorMessage ?? 'El procesamiento terminó con estado ${current.status}.';
        }
      });
    } catch (e) {
      if (!mounted) return;
      setState(() {
        _statusText = null;
        _errorText = e.toString();
      });
    } finally {
      if (mounted) setState(() => _processing = false);
    }
  }

  Future<JobDto> _submitWithQueueRetry(
    Uint8List bytes,
    String filterCode,
    Map<String, dynamic> params,
    String idempotencyKey,
  ) async {
    const maxRetries = 2;
    for (var attempt = 0; attempt <= maxRetries; attempt++) {
      try {
        return await widget.api.uploadJob(bytes, filterCode, params, idempotencyKey);
      } on ApiException catch (e) {
        if (e.status == 429 && attempt < maxRetries) {
          final waitSec = (e.retryAfterSeconds ?? 3).clamp(1, 15);
          for (var s = waitSec; s > 0; s--) {
            if (!mounted) rethrow;
            setState(() => _statusText = 'Cola GPU llena. Reintentando en $s s...');
            await Future<void>.delayed(const Duration(seconds: 1));
          }
          if (!mounted) rethrow;
          setState(() => _statusText = 'Reintentando envío...');
          continue;
        }
        rethrow;
      }
    }
    throw const ApiException(429, 'cola_llena', 'El servidor está ocupado, intenta de nuevo en unos segundos.');
  }

  Future<JobDto> _waitForJobCompletion(String jobId) async {
    final policy = widget.api.effectiveConfig.processing;
    final pollSteps = policy.suggestedPollMs.isNotEmpty ? policy.suggestedPollMs : [100, 150, 250, 500];
    final deadline = DateTime.now().add(Duration(seconds: policy.timeoutSeconds));

    final rtCompleter = Completer<void>();
    final rtSub = widget.realtime.events.listen((event) {
      if (event.table != 'processing_jobs') return;
      if (event.record['id']?.toString() != jobId) return;
      final st = event.record['status']?.toString();
      if (st == 'DONE' || st == 'FAILED' || st == 'REJECTED') {
        if (!rtCompleter.isCompleted) rtCompleter.complete();
      }
    });

    try {
      var attempt = 0;
      while (DateTime.now().isBefore(deadline)) {
        final delayMs = attempt < pollSteps.length ? pollSteps[attempt] : pollSteps.last;
        final pause = Future<void>.delayed(Duration(milliseconds: delayMs));
        // Una vez que Realtime avisó, ya no sirve para acortar la espera: evita un bucle sin pausa.
        await (rtCompleter.isCompleted ? pause : Future.any([pause, rtCompleter.future]));
        attempt++;

        final job = await widget.api.getJob(jobId);
        if (!job.isPending) {
          return job;
        }
      }
      throw const ApiException(504, 'tiempo_agotado', 'El procesamiento excedió el tiempo de espera.');
    } finally {
      await rtSub.cancel();
    }
  }

  Future<void> _saveToDevice() async {
    final resultUrl = _job?.resultUrl;
    if (resultUrl == null || _saving) return;
    setState(() => _saving = true);
    try {
      final bytes = await widget.api.downloadBytes(resultUrl);
      await saveImageBytes(bytes, filename: 'upsglam_${_job!.id}.jpg');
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
    final job = _job;
    if (job == null || !job.isDone || _publishing || _published) return;
    setState(() => _publishing = true);
    try {
      final post = await widget.api.createPost(job.id, _caption.text);
      if (!mounted) return;
      setState(() => _published = true);
      ScaffoldMessenger.of(context).showSnackBar(const SnackBar(content: Text('Publicación creada')));
      _caption.clear();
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
    final theme = Theme.of(context);
    final limits = widget.api.effectiveConfig.limits;
    final job = _job;

    return Scaffold(
      appBar: AppBar(title: const Text('Crear con GPU')),
      body: Center(
        child: ConstrainedBox(
          constraints: const BoxConstraints(maxWidth: 640),
          child: ListView(
            padding: const EdgeInsets.all(16),
            children: [
              BeforeAfterView(
                originalBytes: _imageBytes,
                resultUrl: job?.resultUrl,
              ),
              const SizedBox(height: 12),
              Row(
                children: [
                  Expanded(
                    child: OutlinedButton.icon(
                      onPressed: _processing ? null : () => _pickImage(ImageSource.gallery),
                      icon: const Icon(Icons.photo_library_outlined),
                      label: const Text('Galería'),
                    ),
                  ),
                  if (!kIsWeb) ...[
                    const SizedBox(width: 10),
                    Expanded(
                      child: OutlinedButton.icon(
                        onPressed: _processing ? null : () => _pickImage(ImageSource.camera),
                        icon: const Icon(Icons.photo_camera_outlined),
                        label: const Text('Cámara'),
                      ),
                    ),
                  ],
                ],
              ),
              if (_imageBytes != null)
                Padding(
                  padding: const EdgeInsets.only(top: 6),
                  child: Text(
                    'Imagen lista para subir: ${ImageUtils.formatBytes(_imageBytes!.length)}',
                    textAlign: TextAlign.center,
                    style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant),
                  ),
                ),
              const SizedBox(height: 18),
              Row(
                mainAxisAlignment: MainAxisAlignment.spaceBetween,
                children: [
                  Text('Elige un filtro GPU', style: theme.textTheme.titleMedium),
                  if (!_loadingFilters && _filters.isEmpty)
                    TextButton(onPressed: _loadFilters, child: const Text('Recargar')),
                ],
              ),
              const SizedBox(height: 8),
              if (_loadingFilters)
                const Padding(
                  padding: EdgeInsets.symmetric(vertical: 20),
                  child: Center(child: CircularProgressIndicator()),
                )
              else if (_filters.isNotEmpty) ...[
                SizedBox(
                  height: 92,
                  child: ListView.separated(
                    scrollDirection: Axis.horizontal,
                    itemCount: _filters.length,
                    separatorBuilder: (_, _) => const SizedBox(width: 8),
                    itemBuilder: (_, i) {
                      final f = _filters[i];
                      final selected = _selectedFilter?.code == f.code;
                      return InkWell(
                        onTap: _processing ? null : () => setState(() => _selectFilter(f)),
                        borderRadius: BorderRadius.circular(14),
                        child: AnimatedContainer(
                          duration: const Duration(milliseconds: 160),
                          width: 144,
                          padding: const EdgeInsets.all(10),
                          decoration: BoxDecoration(
                            color: selected ? theme.colorScheme.primaryContainer : theme.colorScheme.surfaceContainerLow,
                            borderRadius: BorderRadius.circular(14),
                            border: Border.all(
                              color: selected ? theme.colorScheme.primary : theme.colorScheme.outlineVariant,
                              width: selected ? 2 : 1,
                            ),
                          ),
                          child: Column(
                            crossAxisAlignment: CrossAxisAlignment.start,
                            mainAxisAlignment: MainAxisAlignment.spaceBetween,
                            children: [
                              Text(
                                f.name,
                                maxLines: 1,
                                overflow: TextOverflow.ellipsis,
                                style: TextStyle(
                                  fontWeight: FontWeight.w700,
                                  color: selected ? theme.colorScheme.onPrimaryContainer : null,
                                ),
                              ),
                              Container(
                                padding: const EdgeInsets.symmetric(horizontal: 6, vertical: 2),
                                decoration: BoxDecoration(
                                  color: selected ? theme.colorScheme.primary.withValues(alpha: 0.14) : theme.colorScheme.surfaceContainerHighest,
                                  borderRadius: BorderRadius.circular(8),
                                ),
                                child: Text(
                                  f.kindLabel,
                                  style: const TextStyle(fontSize: 11, fontWeight: FontWeight.w500),
                                ),
                              ),
                            ],
                          ),
                        ),
                      );
                    },
                  ),
                ),
                if (_selectedFilter != null) ...[
                  const SizedBox(height: 10),
                  Text(
                    _selectedFilter!.description,
                    style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant),
                  ),
                  ..._selectedFilter!.params.map(_buildParamControl),
                ],
              ],
              if (_statusText != null) ...[
                const SizedBox(height: 14),
                Row(
                  children: [
                    const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2)),
                    const SizedBox(width: 10),
                    Expanded(child: Text(_statusText!)),
                  ],
                ),
              ],
              if (_errorText != null) ...[
                const SizedBox(height: 14),
                Container(
                  padding: const EdgeInsets.all(12),
                  decoration: BoxDecoration(
                    color: theme.colorScheme.errorContainer,
                    borderRadius: BorderRadius.circular(10),
                  ),
                  child: Text(_errorText!, style: TextStyle(color: theme.colorScheme.onErrorContainer)),
                ),
              ],
              const SizedBox(height: 16),
              FilledButton.icon(
                onPressed: (_processing || _imageBytes == null || _selectedFilter == null) ? null : _processImage,
                icon: _processing
                    ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                    : const Icon(Icons.auto_awesome),
                label: Text(_processing ? 'Procesando...' : 'Procesar en GPU'),
              ),
              if (job != null && job.isDone) ...[
                const SizedBox(height: 16),
                if (job.metrics != null) GpuMetricsCard(metrics: job.metrics!),
                const SizedBox(height: 12),
                TextField(
                  controller: _caption,
                  maxLength: limits.captionMax,
                  maxLines: 2,
                  decoration: const InputDecoration(
                    labelText: 'Descripción para publicar (opcional)',
                    border: OutlineInputBorder(),
                  ),
                ),
                const SizedBox(height: 8),
                Row(
                  children: [
                    Expanded(
                      child: OutlinedButton.icon(
                        onPressed: _saving ? null : _saveToDevice,
                        icon: _saving
                            ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                            : const Icon(Icons.download_outlined),
                        label: Text(kIsWeb ? 'Descargar' : 'Guardar'),
                      ),
                    ),
                    const SizedBox(width: 10),
                    Expanded(
                      child: FilledButton.icon(
                        onPressed: (_publishing || _published) ? null : _publish,
                        icon: _publishing
                            ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                            : Icon(_published ? Icons.check : Icons.publish),
                        label: Text(_published ? 'Publicado' : 'Publicar'),
                      ),
                    ),
                  ],
                ),
              ],
            ],
          ),
        ),
      ),
    );
  }

  Widget _buildParamControl(FilterParamSchema param) {
    if (param.type == 'enum') {
      final current = _paramValues[param.key] ?? param.defaultValue;
      return Padding(
        padding: const EdgeInsets.only(top: 12),
        child: Column(
          crossAxisAlignment: CrossAxisAlignment.start,
          children: [
            Text(param.label, style: const TextStyle(fontWeight: FontWeight.w600)),
            const SizedBox(height: 6),
            Wrap(
              spacing: 8,
              children: param.values.map((val) {
                final isSelected = current == val;
                return ChoiceChip(
                  label: Text('${val}x$val'),
                  selected: isSelected,
                  onSelected: _processing
                      ? null
                      : (_) => setState(() {
                            _paramValues[param.key] = val;
                            _idempotencyKey = null;
                          }),
                );
              }).toList(),
            ),
          ],
        ),
      );
    }

    final rawVal = (_paramValues[param.key] as num?)?.toDouble() ??
        (param.defaultValue as num?)?.toDouble() ??
        param.min;
    final value = rawVal.clamp(param.min, param.max);
    final divisions = param.step > 0 ? ((param.max - param.min) / param.step).round() : null;

    return Padding(
      padding: const EdgeInsets.only(top: 12),
      child: Column(
        crossAxisAlignment: CrossAxisAlignment.start,
        children: [
          Row(
            mainAxisAlignment: MainAxisAlignment.spaceBetween,
            children: [
              Text(param.label, style: const TextStyle(fontWeight: FontWeight.w600)),
              Text(value.toStringAsFixed(1)),
            ],
          ),
          Slider(
            value: value,
            min: param.min,
            max: param.max,
            divisions: divisions != null && divisions > 0 ? divisions : null,
            label: value.toStringAsFixed(1),
            onChanged: _processing
                ? null
                : (next) => setState(() {
                      _paramValues[param.key] = double.parse(next.toStringAsFixed(2));
                      _idempotencyKey = null;
                    }),
          ),
        ],
      ),
    );
  }
}
