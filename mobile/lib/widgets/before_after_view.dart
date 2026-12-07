import 'dart:typed_data';

import 'package:cached_network_image/cached_network_image.dart';
import 'package:flutter/material.dart';

import '../models/models.dart';

enum CompareMode { result, original, split }

class BeforeAfterView extends StatefulWidget {
  final Uint8List? originalBytes;
  final String? originalUrl;
  final String? resultUrl;
  final double aspectRatio;

  const BeforeAfterView({
    super.key,
    this.originalBytes,
    this.originalUrl,
    this.resultUrl,
    this.aspectRatio = 1.0,
  });

  @override
  State<BeforeAfterView> createState() => _BeforeAfterViewState();
}

class _BeforeAfterViewState extends State<BeforeAfterView> {
  CompareMode _mode = CompareMode.result;
  double _split = 0.5;

  bool get _hasResult => widget.resultUrl != null && widget.resultUrl!.isNotEmpty;
  bool get _hasOriginal => widget.originalBytes != null || (widget.originalUrl != null && widget.originalUrl!.isNotEmpty);

  Widget _buildOriginal() {
    if (widget.originalBytes != null) {
      return Image.memory(widget.originalBytes!, fit: BoxFit.contain);
    }
    if (widget.originalUrl != null && widget.originalUrl!.isNotEmpty) {
      return CachedNetworkImage(
        imageUrl: widget.originalUrl!,
        fit: BoxFit.contain,
        placeholder: (_, _) => const Center(child: CircularProgressIndicator()),
        errorWidget: (_, _, _) => const Center(child: Icon(Icons.broken_image_outlined, size: 40)),
      );
    }
    return const Center(child: Icon(Icons.image_outlined, size: 48));
  }

  Widget _buildResult() {
    if (!_hasResult) return _buildOriginal();
    return CachedNetworkImage(
      imageUrl: widget.resultUrl!,
      fit: BoxFit.contain,
      placeholder: (_, _) => const Center(child: CircularProgressIndicator()),
      errorWidget: (_, _, _) => const Center(child: Icon(Icons.broken_image_outlined, size: 40)),
    );
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Column(
      crossAxisAlignment: CrossAxisAlignment.stretch,
      children: [
        AspectRatio(
          aspectRatio: widget.aspectRatio,
          child: Container(
            decoration: BoxDecoration(
              color: theme.colorScheme.surfaceContainerHighest,
              borderRadius: BorderRadius.circular(16),
            ),
            clipBehavior: Clip.antiAlias,
            child: !_hasOriginal && !_hasResult
                ? Center(
                    child: Column(
                      mainAxisSize: MainAxisSize.min,
                      children: [
                        Icon(Icons.add_a_photo_outlined, size: 48, color: theme.colorScheme.onSurfaceVariant),
                        const SizedBox(height: 8),
                        Text(
                          'Elige una foto para aplicar un filtro GPU',
                          style: theme.textTheme.bodyMedium?.copyWith(color: theme.colorScheme.onSurfaceVariant),
                        ),
                      ],
                    ),
                  )
                : !_hasResult
                    ? _buildOriginal()
                    : _buildActiveView(theme),
          ),
        ),
        if (_hasResult && _hasOriginal) ...[
          const SizedBox(height: 10),
          SegmentedButton<CompareMode>(
            segments: const [
              ButtonSegment(value: CompareMode.original, label: Text('Original'), icon: Icon(Icons.photo_outlined)),
              ButtonSegment(value: CompareMode.split, label: Text('Comparar'), icon: Icon(Icons.compare)),
              ButtonSegment(value: CompareMode.result, label: Text('Resultado'), icon: Icon(Icons.auto_awesome)),
            ],
            selected: {_mode},
            showSelectedIcon: false,   // el icono de selección le quita ancho al texto y lo parte en pantallas angostas
            style: const ButtonStyle(
              visualDensity: VisualDensity.compact,
              padding: WidgetStatePropertyAll(EdgeInsets.symmetric(horizontal: 8)),
            ),
            onSelectionChanged: (values) => setState(() => _mode = values.first),
          ),
        ],
      ],
    );
  }

  Widget _buildActiveView(ThemeData theme) {
    switch (_mode) {
      case CompareMode.original:
        return _buildOriginal();
      case CompareMode.result:
        return _buildResult();
      case CompareMode.split:
        return LayoutBuilder(
          builder: (context, constraints) {
            final width = constraints.maxWidth;
            final dividerX = width * _split;
            return GestureDetector(
              onHorizontalDragUpdate: (details) {
                setState(() {
                  _split = (_split + details.delta.dx / width).clamp(0.05, 0.95);
                });
              },
              onTapDown: (details) {
                setState(() {
                  _split = (details.localPosition.dx / width).clamp(0.05, 0.95);
                });
              },
              child: Stack(
                fit: StackFit.expand,
                children: [
                  _buildResult(),
                  ClipRect(
                    child: Align(
                      alignment: Alignment.centerLeft,
                      widthFactor: _split,
                      child: SizedBox(width: width, height: constraints.maxHeight, child: _buildOriginal()),
                    ),
                  ),
                  Positioned(
                    left: dividerX - 1.5,
                    top: 0,
                    bottom: 0,
                    child: Container(width: 3, color: Colors.white),
                  ),
                  Positioned(
                    left: dividerX - 16,
                    top: constraints.maxHeight / 2 - 16,
                    child: Container(
                      width: 32,
                      height: 32,
                      decoration: BoxDecoration(
                        color: theme.colorScheme.primary,
                        shape: BoxShape.circle,
                        border: Border.all(color: Colors.white, width: 2),
                      ),
                      child: const Icon(Icons.drag_handle, color: Colors.white, size: 18),
                    ),
                  ),
                  Positioned(
                    left: 10,
                    top: 10,
                    child: _labelChip('Original'),
                  ),
                  Positioned(
                    right: 10,
                    top: 10,
                    child: _labelChip('GPU'),
                  ),
                ],
              ),
            );
          },
        );
    }
  }

  Widget _labelChip(String text) {
    return Container(
      padding: const EdgeInsets.symmetric(horizontal: 8, vertical: 4),
      decoration: BoxDecoration(
        color: Colors.black54,
        borderRadius: BorderRadius.circular(12),
      ),
      child: Text(text, style: const TextStyle(color: Colors.white, fontSize: 11, fontWeight: FontWeight.w600)),
    );
  }
}

class GpuMetricsCard extends StatelessWidget {
  final GpuMetrics metrics;
  const GpuMetricsCard({super.key, required this.metrics});

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    if (!metrics.launched) {
      return Card(
        child: Padding(
          padding: const EdgeInsets.all(12),
          child: Row(
            children: [
              Icon(Icons.info_outline, color: theme.colorScheme.onSurfaceVariant),
              const SizedBox(width: 10),
              const Expanded(child: Text('No se ejecutó kernel GPU para esta solicitud.')),
            ],
          ),
        ),
      );
    }

    String fmtMs(double? v) => v == null ? '—' : '${v.toStringAsFixed(2)} ${metrics.unit}';

    return Card(
      child: ExpansionTile(
        leading: const Icon(Icons.memory),
        title: Text('Métricas GPU · ${fmtMs(metrics.kernelMs)}'),
        subtitle: Text(
          '${metrics.width ?? '?'}×${metrics.height ?? '?'} px · ${metrics.totalThreads ?? '?'} hilos',
        ),
        childrenPadding: const EdgeInsets.fromLTRB(16, 0, 16, 14),
        children: [
          if (metrics.gpuName != null) _row('Dispositivo', metrics.gpuName!),
          if (metrics.kernels != null) _row('Kernels', metrics.kernels!),
          _row('Bloque', '${metrics.blockX ?? '?'} × ${metrics.blockY ?? '?'}'),
          _row('Grid', '${metrics.gridX ?? '?'} × ${metrics.gridY ?? '?'}'),
          _row('Hilos totales', '${metrics.totalThreads ?? '?'}'),
          _row('Kernel CUDA', fmtMs(metrics.kernelMs)),
          _row('Host → Device', fmtMs(metrics.h2dMs)),
          _row('Device → Host', fmtMs(metrics.d2hMs)),
          if (metrics.auxMs != null) _row('Auxiliar', fmtMs(metrics.auxMs)),
          _row('Espera en cola', fmtMs(metrics.queueWaitMs)),
          _row('Codificación JPEG', fmtMs(metrics.encodeMs)),
        ],
      ),
    );
  }

  Widget _row(String k, String v) {
    return Padding(
      padding: const EdgeInsets.symmetric(vertical: 3),
      child: Row(
        mainAxisAlignment: MainAxisAlignment.spaceBetween,
        children: [
          Text(k, style: const TextStyle(fontWeight: FontWeight.w500)),
          Flexible(child: Text(v, textAlign: TextAlign.end)),
        ],
      ),
    );
  }
}
