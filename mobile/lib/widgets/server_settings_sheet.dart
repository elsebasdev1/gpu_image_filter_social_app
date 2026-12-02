import 'package:flutter/foundation.dart';
import 'package:flutter/material.dart';

import '../services/api_client.dart';

Future<bool?> showServerSettingsSheet(BuildContext context, ApiClient api) {
  return showModalBottomSheet<bool>(
    context: context,
    isScrollControlled: true,
    showDragHandle: true,
    builder: (_) => ServerSettingsSheet(api: api),
  );
}

class ServerSettingsSheet extends StatefulWidget {
  final ApiClient api;
  const ServerSettingsSheet({super.key, required this.api});

  @override
  State<ServerSettingsSheet> createState() => _ServerSettingsSheetState();
}

class _ServerSettingsSheetState extends State<ServerSettingsSheet> {
  late final TextEditingController _controller;
  bool _busy = false;
  String? _statusMessage;
  bool _isError = false;

  @override
  void initState() {
    super.initState();
    _controller = TextEditingController(text: widget.api.baseUrl);
  }

  @override
  void dispose() {
    _controller.dispose();
    super.dispose();
  }

  Future<void> _saveAndVerify() async {
    final raw = _controller.text.trim();
    if (raw.isEmpty || (!raw.startsWith('http://') && !raw.startsWith('https://'))) {
      setState(() {
        _isError = true;
        _statusMessage = 'Ingresa una URL válida que comience con http:// o https://';
      });
      return;
    }

    setState(() {
      _busy = true;
      _statusMessage = null;
      _isError = false;
    });

    final previous = widget.api.baseUrl;
    try {
      await widget.api.saveBaseUrl(raw);
      final cfg = await widget.api.getConfig();
      if (!mounted) return;
      setState(() {
        _isError = false;
        _statusMessage = 'Conectado · API v${cfg.apiVersion} · máx ${cfg.images.maxLongSidePx}px';
      });
      await Future<void>.delayed(const Duration(milliseconds: 550));
      if (mounted) Navigator.pop(context, true);
    } catch (e) {
      await widget.api.saveBaseUrl(previous);
      if (!mounted) return;
      setState(() {
        _isError = true;
        _statusMessage = e.toString();
      });
    } finally {
      if (mounted) setState(() => _busy = false);
    }
  }

  @override
  Widget build(BuildContext context) {
    final theme = Theme.of(context);
    return Padding(
      padding: EdgeInsets.only(
        left: 24,
        right: 24,
        top: 8,
        bottom: MediaQuery.of(context).viewInsets.bottom + 24,
      ),
      child: Column(
        mainAxisSize: MainAxisSize.min,
        crossAxisAlignment: CrossAxisAlignment.stretch,
        children: [
          Text('Servidor API', style: theme.textTheme.titleLarge),
          const SizedBox(height: 6),
          Text(
            'La app obtiene la configuración pública, Realtime y límites automáticamente desde /api/config.',
            style: theme.textTheme.bodySmall?.copyWith(color: theme.colorScheme.onSurfaceVariant),
          ),
          const SizedBox(height: 16),
          TextField(
            controller: _controller,
            keyboardType: TextInputType.url,
            autocorrect: false,
            decoration: InputDecoration(
              labelText: 'URL base del servidor',
              hintText: kIsWeb ? 'http://localhost:8080' : 'http://192.168.1.3:8080',
              border: const OutlineInputBorder(),
              prefixIcon: const Icon(Icons.dns_outlined),
            ),
          ),
          const SizedBox(height: 10),
          Wrap(
            spacing: 8,
            runSpacing: 6,
            children: [
              ActionChip(
                label: const Text('Localhost :8080'),
                onPressed: _busy ? null : () => _controller.text = 'http://localhost:8080',
              ),
              if (!kIsWeb)
                ActionChip(
                  label: const Text('Emulador Android'),
                  onPressed: _busy ? null : () => _controller.text = 'http://10.0.2.2:8080',
                ),
            ],
          ),
          if (_statusMessage != null) ...[
            const SizedBox(height: 12),
            Container(
              padding: const EdgeInsets.all(10),
              decoration: BoxDecoration(
                color: _isError ? theme.colorScheme.errorContainer : theme.colorScheme.primaryContainer,
                borderRadius: BorderRadius.circular(10),
              ),
              child: Text(
                _statusMessage!,
                style: TextStyle(
                  color: _isError ? theme.colorScheme.onErrorContainer : theme.colorScheme.onPrimaryContainer,
                  fontSize: 13,
                ),
              ),
            ),
          ],
          const SizedBox(height: 16),
          FilledButton.icon(
            onPressed: _busy ? null : _saveAndVerify,
            icon: _busy
                ? const SizedBox(width: 18, height: 18, child: CircularProgressIndicator(strokeWidth: 2))
                : const Icon(Icons.check_circle_outline),
            label: const Text('Guardar y verificar'),
          ),
        ],
      ),
    );
  }
}
