import 'dart:async';
import 'dart:convert';

import 'package:web_socket_channel/web_socket_channel.dart';

import '../models/models.dart';

class RealtimeEvent {
  final String table;
  final String type; // INSERT | UPDATE | DELETE
  final Map<String, dynamic> record;
  final Map<String, dynamic> oldRecord;

  const RealtimeEvent({
    required this.table,
    required this.type,
    required this.record,
    required this.oldRecord,
  });

  factory RealtimeEvent.fromPayload(Map<String, dynamic> data) {
    return RealtimeEvent(
      table: data['table']?.toString() ?? '',
      type: data['type']?.toString() ?? '',
      record: data['record'] is Map ? Map<String, dynamic>.from(data['record'] as Map) : <String, dynamic>{},
      oldRecord: data['old_record'] is Map ? Map<String, dynamic>.from(data['old_record'] as Map) : <String, dynamic>{},
    );
  }
}

/// Phoenix WebSocket client for Supabase Realtime (postgres_changes), matching `scripts/e2e_realtime.py`.
class RealtimeService {
  static const _topic = 'realtime:upsglam-app';

  final StreamController<RealtimeEvent> _events = StreamController<RealtimeEvent>.broadcast();
  Stream<RealtimeEvent> get events => _events.stream;

  WebSocketChannel? _channel;
  StreamSubscription<dynamic>? _sub;
  Timer? _heartbeatTimer;
  Timer? _reconnectTimer;

  String? _realtimeUrl;
  String? _anonKey;
  String? _accessToken;
  String? _userId;

  int _ref = 0;
  int _reconnectAttempt = 0;
  bool _disposed = false;
  bool _subscribed = false;

  bool get isSubscribed => _subscribed;

  Future<void> connect({
    required AppConfig config,
    required String accessToken,
    String? userId,
  }) async {
    _disposed = false;
    _realtimeUrl = config.supabase.realtimeUrl;
    _anonKey = config.supabase.anonKey;
    _accessToken = accessToken;
    _userId = userId;
    await _open();
  }

  void updateAccessToken(String newToken) {
    _accessToken = newToken;
    if (_channel != null && _subscribed) {
      _send({
        'topic': _topic,
        'event': 'access_token',
        'payload': {'access_token': newToken},
        'ref': _nextRef(),
      });
    }
  }

  Future<void> _open() async {
    if (_disposed) return;
    _cleanupSocket();

    final base = _realtimeUrl;
    final key = _anonKey;
    final token = _accessToken;
    if (base == null || base.isEmpty || key == null || key.isEmpty || token == null || token.isEmpty) {
      return;
    }

    final separator = base.contains('?') ? '&' : '?';
    final uri = Uri.parse('$base${separator}apikey=${Uri.encodeQueryComponent(key)}&vsn=1.0.0');

    try {
      final channel = WebSocketChannel.connect(uri);
      _channel = channel;
      await channel.ready;

      _sub = channel.stream.listen(
        _onMessage,
        onError: (_) => _scheduleReconnect(),
        onDone: _scheduleReconnect,
        cancelOnError: false,
      );

      final changes = <Map<String, String>>[
        {'event': '*', 'schema': 'public', 'table': 'posts'},
        {'event': '*', 'schema': 'public', 'table': 'likes'},
        {'event': '*', 'schema': 'public', 'table': 'comments'},
        if (_userId != null && _userId!.isNotEmpty)
          {'event': '*', 'schema': 'public', 'table': 'processing_jobs', 'filter': 'user_id=eq.$_userId'},
      ];

      final joinRef = _nextRef();
      _send({
        'topic': _topic,
        'event': 'phx_join',
        'ref': joinRef,
        'join_ref': joinRef,
        'payload': {
          'config': {
            'broadcast': {'ack': false, 'self': false},
            'presence': {'key': ''},
            'postgres_changes': changes,
            'private': false,
          },
          'access_token': token,
        },
      });

      _heartbeatTimer = Timer.periodic(const Duration(seconds: 25), (_) {
        _send({
          'topic': 'phoenix',
          'event': 'heartbeat',
          'payload': <String, dynamic>{},
          'ref': _nextRef(),
        });
      });
    } catch (_) {
      _scheduleReconnect();
    }
  }

  void _onMessage(dynamic raw) {
    if (raw is! String) return;
    try {
      final msg = jsonDecode(raw);
      if (msg is! Map) return;
      final event = msg['event']?.toString();
      final payload = msg['payload'];

      if (event == 'postgres_changes' && payload is Map) {
        final data = payload['data'];
        if (data is Map) {
          _events.add(RealtimeEvent.fromPayload(Map<String, dynamic>.from(data)));
        }
      } else if (event == 'system' && payload is Map) {
        if (payload['extension'] == 'postgres_changes' && payload['status'] == 'ok') {
          _subscribed = true;
          _reconnectAttempt = 0;
        }
      }
    } catch (_) {}
  }

  void _scheduleReconnect() {
    _subscribed = false;
    _cleanupSocket();
    if (_disposed) return;
    _reconnectTimer?.cancel();
    final delaySec = [2, 4, 8, 15, 30][_reconnectAttempt.clamp(0, 4)];
    _reconnectAttempt++;
    _reconnectTimer = Timer(Duration(seconds: delaySec), _open);
  }

  void _send(Map<String, dynamic> payload) {
    try {
      _channel?.sink.add(jsonEncode(payload));
    } catch (_) {}
  }

  String _nextRef() {
    _ref++;
    return _ref.toString();
  }

  void _cleanupSocket() {
    _heartbeatTimer?.cancel();
    _heartbeatTimer = null;
    _sub?.cancel();
    _sub = null;
    try {
      _channel?.sink.close();
    } catch (_) {}
    _channel = null;
  }

  void disconnect() {
    _disposed = true;
    _subscribed = false;
    _reconnectTimer?.cancel();
    _reconnectTimer = null;
    _cleanupSocket();
  }

  void dispose() {
    disconnect();
    _events.close();
  }
}
