import 'dart:async';
import 'dart:convert';

import 'package:flutter/foundation.dart';
import 'package:flutter_secure_storage/flutter_secure_storage.dart';
import 'package:http/http.dart' as http;
import 'package:shared_preferences/shared_preferences.dart';

import '../models/models.dart';

class ApiException implements Exception {
  final int status;
  final String code;
  final String message;
  final int? retryAfterSeconds;

  const ApiException(
    this.status,
    this.code,
    this.message, {
    this.retryAfterSeconds,
  });

  @override
  String toString() => message;
}

class ApiClient {
  static const storage = FlutterSecureStorage();
  static const _baseUrlKey = 'api_base_url';
  static const _accessKey = 'accessToken';
  static const _refreshKey = 'refreshToken';
  static const _userIdKey = 'userId';

  String baseUrl;
  AppConfig? config;
  VoidCallback? onSessionExpired;
  void Function(String accessToken)? onTokenRefreshed;

  Completer<void>? _refreshLock;

  ApiClient(this.baseUrl);

  static String defaultBaseUrl() => kIsWeb ? 'http://localhost:8080' : 'http://10.0.2.2:8080';

  static Future<String> loadBaseUrl() async {
    final prefs = await SharedPreferences.getInstance();
    return prefs.getString(_baseUrlKey) ?? defaultBaseUrl();
  }

  Future<void> saveBaseUrl(String value) async {
    final trimmed = value.trim();
    baseUrl = trimmed.endsWith('/') ? trimmed.substring(0, trimmed.length - 1) : trimmed;
    final prefs = await SharedPreferences.getInstance();
    await prefs.setString(_baseUrlKey, baseUrl);
  }

  AppConfig get effectiveConfig => config ?? AppConfig.defaults(baseUrl);

  Future<String?> get accessToken => storage.read(key: _accessKey);
  Future<String?> get refreshToken => storage.read(key: _refreshKey);
  Future<String?> get userId => storage.read(key: _userIdKey);

  Future<void> saveSession(Map<String, dynamic> session) async {
    final access = session['accessToken']?.toString();
    final refresh = session['refreshToken']?.toString();
    final user = session['user'];
    final uid = user is Map ? user['id']?.toString() : null;
    if (access != null) await storage.write(key: _accessKey, value: access);
    if (refresh != null) await storage.write(key: _refreshKey, value: refresh);
    if (uid != null) await storage.write(key: _userIdKey, value: uid);
  }

  Future<void> clearSession() async {
    await storage.delete(key: _accessKey);
    await storage.delete(key: _refreshKey);
    await storage.delete(key: _userIdKey);
  }

  Future<AppConfig> getConfig() async {
    final response = await _runHttp(
      () => http.get(Uri.parse('$baseUrl/api/config')).timeout(const Duration(seconds: 12)),
    );
    final data = _decode(response);
    config = AppConfig.fromJson(Map<String, dynamic>.from(data as Map), baseUrl);
    return config!;
  }

  Future<bool> healthCheck() async {
    try {
      final response = await http.get(Uri.parse('$baseUrl/healthz')).timeout(const Duration(seconds: 5));
      return response.statusCode >= 200 && response.statusCode < 300;
    } catch (_) {
      return false;
    }
  }

  // --------------------------------------------------------------------------- Auth
  Future<Map<String, dynamic>> register({
    required String email,
    required String password,
    String? username,
    String? displayName,
  }) async {
    final body = <String, dynamic>{
      'email': email.trim(),
      'password': password,
      if (username != null && username.trim().isNotEmpty) 'username': username.trim(),
      if (displayName != null && displayName.trim().isNotEmpty) 'displayName': displayName.trim(),
    };
    final data = await _authPost('/api/auth/register', body);
    if (data['accessToken'] != null) {
      await saveSession(data);
    }
    return data;
  }

  Future<Map<String, dynamic>> login({required String email, required String password}) async {
    final data = await _authPost('/api/auth/login', {
      'email': email.trim(),
      'password': password,
    });
    await saveSession(data);
    return data;
  }

  Future<void> logout() async {
    try {
      await _authed(() => _send('POST', '/api/auth/logout'));
    } catch (_) {
      // Ignore logout network failure; clear local session regardless.
    }
    await clearSession();
  }

  Future<void> _refreshSession() async {
    if (_refreshLock != null) {
      return _refreshLock!.future;
    }
    final lock = Completer<void>();
    // Si nadie más espera el refresh, el error no debe quedar como excepción sin manejar.
    lock.future.ignore();
    _refreshLock = lock;
    try {
      final rt = await refreshToken;
      if (rt == null || rt.isEmpty) {
        throw const ApiException(401, 'sesion_invalida', 'Tu sesión expiró. Inicia sesión nuevamente.');
      }
      final data = await _authPost('/api/auth/refresh', {'refreshToken': rt});
      await saveSession(data);
      final newAccess = data['accessToken']?.toString();
      if (newAccess != null && newAccess.isNotEmpty) {
        onTokenRefreshed?.call(newAccess);
      }
      lock.complete();
    } catch (e) {
      await clearSession();
      onSessionExpired?.call();
      lock.completeError(e);
      rethrow;
    } finally {
      _refreshLock = null;
    }
  }

  // --------------------------------------------------------------------------- Filters & Jobs
  Future<List<FilterInfo>> getFilters() async {
    final data = await _authed(() => _send('GET', '/api/filters'));
    final list = data is List ? data : (data is Map ? (data['items'] ?? data['filters'] ?? []) : []);
    if (list is! List) return [];
    return list.whereType<Map>().map((e) => FilterInfo.fromJson(Map<String, dynamic>.from(e))).toList();
  }

  Future<JobDto> uploadJob(
    Uint8List bytes,
    String filter,
    Map<String, dynamic> params,
    String idempotencyKey,
  ) async {
    final data = await _authed(() async {
      final token = await accessToken;
      final multipart = http.MultipartRequest('POST', Uri.parse('$baseUrl/api/jobs'))
        ..headers['Idempotency-Key'] = idempotencyKey
        ..fields['filter'] = filter
        ..fields['params'] = jsonEncode(params)
        ..files.add(http.MultipartFile.fromBytes('image', bytes, filename: 'photo.jpg'));
      if (token != null && token.isNotEmpty) {
        multipart.headers['Authorization'] = 'Bearer $token';
      }
      final response = await _runHttp(() async {
        final streamed = await multipart.send().timeout(const Duration(seconds: 60));
        return http.Response.fromStream(streamed);
      });
      return _decode(response);
    });
    return JobDto.fromJson(Map<String, dynamic>.from(data as Map));
  }

  /// Remix: procesa la foto de una publicación existente con el filtro elegido (sin subir archivo).
  Future<JobDto> remixJob(
    String sourcePostId,
    String filter,
    Map<String, dynamic> params,
    String idempotencyKey,
  ) async {
    final data = await _authed(() async {
      final token = await accessToken;
      final multipart = http.MultipartRequest('POST', Uri.parse('$baseUrl/api/jobs'))
        ..headers['Idempotency-Key'] = idempotencyKey
        ..fields['filter'] = filter
        ..fields['params'] = jsonEncode(params)
        ..fields['sourcePostId'] = sourcePostId;
      if (token != null && token.isNotEmpty) {
        multipart.headers['Authorization'] = 'Bearer $token';
      }
      final response = await _runHttp(() async {
        final streamed = await multipart.send().timeout(const Duration(seconds: 30));
        return http.Response.fromStream(streamed);
      });
      return _decode(response);
    });
    return JobDto.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<JobDto> getJob(String id) async {
    final data = await _authed(() => _send('GET', '/api/jobs/$id'));
    return JobDto.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<CursorPage<JobDto>> getHistory({String? cursor, int limit = 20}) async {
    final query = _cursorQuery(cursor: cursor, limit: limit);
    final data = await _authed(() => _send('GET', '/api/me/history$query'));
    return CursorPage.fromJson(Map<String, dynamic>.from(data as Map), JobDto.fromJson);
  }

  // --------------------------------------------------------------------------- Feed & Posts
  Future<CursorPage<PostDto>> getFeed({String? cursor, int limit = 20}) async {
    final query = _cursorQuery(cursor: cursor, limit: limit);
    final data = await _authed(() => _send('GET', '/api/feed$query'));
    return CursorPage.fromJson(Map<String, dynamic>.from(data as Map), PostDto.fromJson);
  }

  Future<PostDto> createPost(String jobId, String caption) async {
    final data = await _authed(() => _send('POST', '/api/posts', body: {
          'jobId': jobId,
          'caption': caption.trim(),
        }));
    return PostDto.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<PostDto> getPost(String id) async {
    final data = await _authed(() => _send('GET', '/api/posts/$id'));
    return PostDto.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<PostDto> updatePost(String id, String caption) async {
    final data = await _authed(() => _send('PATCH', '/api/posts/$id', body: {'caption': caption.trim()}));
    return PostDto.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<void> deletePost(String id) async {
    await _authed(() => _send('DELETE', '/api/posts/$id'));
  }

  // --------------------------------------------------------------------------- Remix
  /// Remixes directos de una publicación (más reciente primero).
  Future<CursorPage<PostDto>> getRemixes(String postId, {String? cursor, int limit = 20}) async {
    final query = _cursorQuery(cursor: cursor, limit: limit);
    final data = await _authed(() => _send('GET', '/api/posts/$postId/remixes$query'));
    return CursorPage.fromJson(Map<String, dynamic>.from(data as Map), PostDto.fromJson);
  }

  /// Linaje de una publicación: de la foto original hasta ella, pasando por cada remix.
  Future<List<PostDto>> getChain(String postId) async {
    final data = await _authed(() => _send('GET', '/api/posts/$postId/chain'));
    if (data is! List) return [];
    return data.whereType<Map>().map((e) => PostDto.fromJson(Map<String, dynamic>.from(e))).toList();
  }

  // --------------------------------------------------------------------------- Likes & Comments
  Future<({bool liked, int likeCount})> likePost(String id) async {
    final data = await _authed(() => _send('PUT', '/api/posts/$id/like'));
    final map = Map<String, dynamic>.from(data as Map);
    return (liked: map['liked'] == true, likeCount: (map['likeCount'] as num?)?.toInt() ?? 0);
  }

  Future<({bool liked, int likeCount})> unlikePost(String id) async {
    final data = await _authed(() => _send('DELETE', '/api/posts/$id/like'));
    final map = Map<String, dynamic>.from(data as Map);
    return (liked: map['liked'] == true, likeCount: (map['likeCount'] as num?)?.toInt() ?? 0);
  }

  Future<CursorPage<LikerDto>> getLikes(String postId, {String? cursor, int limit = 20}) async {
    final query = _cursorQuery(cursor: cursor, limit: limit);
    final data = await _authed(() => _send('GET', '/api/posts/$postId/likes$query'));
    return CursorPage.fromJson(Map<String, dynamic>.from(data as Map), LikerDto.fromJson);
  }

  Future<CursorPage<CommentDto>> getComments(String postId, {String? cursor, int limit = 20}) async {
    final query = _cursorQuery(cursor: cursor, limit: limit);
    final data = await _authed(() => _send('GET', '/api/posts/$postId/comments$query'));
    return CursorPage.fromJson(Map<String, dynamic>.from(data as Map), CommentDto.fromJson);
  }

  Future<CommentDto> addComment(String postId, String body) async {
    final data = await _authed(() => _send('POST', '/api/posts/$postId/comments', body: {'body': body.trim()}));
    return CommentDto.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<void> deleteComment(String postId, String commentId) async {
    await _authed(() => _send('DELETE', '/api/posts/$postId/comments/$commentId'));
  }

  // --------------------------------------------------------------------------- Profile & Users
  Future<UserProfile> getMe() async {
    final data = await _authed(() => _send('GET', '/api/me'));
    return UserProfile.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<UserProfile> updateMe({String? displayName, String? bio}) async {
    final data = await _authed(() => _send('PATCH', '/api/me', body: {
          if (displayName != null) 'displayName': displayName.trim(),
          if (bio != null) 'bio': bio.trim(),
        }));
    return UserProfile.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<UserProfile> putAvatar(Uint8List bytes) async {
    final data = await _authed(() async {
      final token = await accessToken;
      final multipart = http.MultipartRequest('PUT', Uri.parse('$baseUrl/api/me/avatar'))
        ..files.add(http.MultipartFile.fromBytes('image', bytes, filename: 'avatar.jpg'));
      if (token != null && token.isNotEmpty) {
        multipart.headers['Authorization'] = 'Bearer $token';
      }
      final response = await _runHttp(() async {
        final streamed = await multipart.send().timeout(const Duration(seconds: 30));
        return http.Response.fromStream(streamed);
      });
      return _decode(response);
    });
    return UserProfile.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<UserProfile> deleteAvatar() async {
    final data = await _authed(() => _send('DELETE', '/api/me/avatar'));
    return UserProfile.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<List<UserSummary>> searchUsers(String query, {int limit = 20}) async {
    final encoded = Uri.encodeQueryComponent(query.trim());
    final data = await _authed(() => _send('GET', '/api/users?q=$encoded&limit=$limit'));
    if (data is! List) return [];
    return data.whereType<Map>().map((e) => UserSummary.fromJson(Map<String, dynamic>.from(e))).toList();
  }

  Future<PublicProfile> getUserProfile(String username) async {
    final encoded = Uri.encodeComponent(username);
    final data = await _authed(() => _send('GET', '/api/users/$encoded'));
    return PublicProfile.fromJson(Map<String, dynamic>.from(data as Map));
  }

  Future<CursorPage<PostDto>> getUserPosts(String username, {String? cursor, int limit = 20}) async {
    final encoded = Uri.encodeComponent(username);
    final query = _cursorQuery(cursor: cursor, limit: limit);
    final data = await _authed(() => _send('GET', '/api/users/$encoded/posts$query'));
    return CursorPage.fromJson(Map<String, dynamic>.from(data as Map), PostDto.fromJson);
  }

  // --------------------------------------------------------------------------- Download
  Future<Uint8List> downloadBytes(String url) async {
    final response = await _runHttp(() => http.get(Uri.parse(url)).timeout(const Duration(seconds: 30)));
    if (response.statusCode < 200 || response.statusCode >= 300) {
      throw ApiException(response.statusCode, 'descarga_fallida', 'No se pudo descargar la imagen');
    }
    return response.bodyBytes;
  }

  // --------------------------------------------------------------------------- Internals
  String _cursorQuery({String? cursor, int limit = 20}) {
    final params = <String>['limit=$limit'];
    if (cursor != null && cursor.isNotEmpty) {
      params.add('cursor=${Uri.encodeQueryComponent(cursor)}');
    }
    return '?${params.join('&')}';
  }

  Future<Map<String, dynamic>> _authPost(String path, Map<String, dynamic> body) async {
    final response = await _runHttp(
      () => http
          .post(
            Uri.parse('$baseUrl$path'),
            headers: {'Content-Type': 'application/json'},
            body: jsonEncode(body),
          )
          .timeout(const Duration(seconds: 15)),
    );
    final data = _decode(response);
    return data is Map ? Map<String, dynamic>.from(data) : <String, dynamic>{};
  }

  Future<T> _authed<T>(Future<T> Function() operation) async {
    try {
      return await operation();
    } on ApiException catch (e) {
      if (e.status != 401) rethrow;
      await _refreshSession();
      return await operation();
    }
  }

  Future<dynamic> _send(String method, String path, {Object? body}) async {
    final uri = Uri.parse('$baseUrl$path');
    final token = await accessToken;
    final headers = <String, String>{
      'Content-Type': 'application/json',
      if (token != null && token.isNotEmpty) 'Authorization': 'Bearer $token',
    };
    final encodedBody = body == null ? null : jsonEncode(body);
    final response = await _runHttp(() {
      switch (method) {
        case 'POST':
          return http.post(uri, headers: headers, body: encodedBody).timeout(const Duration(seconds: 20));
        case 'PATCH':
          return http.patch(uri, headers: headers, body: encodedBody).timeout(const Duration(seconds: 20));
        case 'PUT':
          return http.put(uri, headers: headers, body: encodedBody).timeout(const Duration(seconds: 20));
        case 'DELETE':
          return http.delete(uri, headers: headers, body: encodedBody).timeout(const Duration(seconds: 20));
        default:
          return http.get(uri, headers: headers).timeout(const Duration(seconds: 20));
      }
    });
    return _decode(response);
  }

  Future<http.Response> _runHttp(Future<http.Response> Function() fn) async {
    try {
      return await fn();
    } on TimeoutException {
      throw const ApiException(504, 'tiempo_agotado', 'El servidor tardó demasiado en responder.');
    } on ApiException {
      rethrow;
    } catch (e) {
      throw ApiException(0, 'red_no_disponible', 'No se pudo conectar con el servidor ($baseUrl).');
    }
  }

  dynamic _decode(http.Response response) {
    dynamic data;
    if (response.bodyBytes.isNotEmpty) {
      final text = utf8.decode(response.bodyBytes, allowMalformed: true);
      if (text.trim().isNotEmpty) {
        try {
          data = jsonDecode(text);
        } catch (_) {
          data = null;
        }
      }
    }
    if (response.statusCode >= 200 && response.statusCode < 300) {
      return data;
    }
    final error = data is Map ? data['error'] : null;
    final retryHeader = response.headers['retry-after'];
    final retryAfter = retryHeader != null ? int.tryParse(retryHeader.trim()) : null;
    throw ApiException(
      response.statusCode,
      error is Map ? (error['code']?.toString() ?? 'error') : 'http_${response.statusCode}',
      error is Map ? (error['message']?.toString() ?? 'Error del servidor') : 'Error del servidor (${response.statusCode})',
      retryAfterSeconds: retryAfter,
    );
  }
}
