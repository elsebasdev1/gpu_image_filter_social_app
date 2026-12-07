class AppConfig {
  final String apiVersion;
  final SupabasePublicConfig supabase;
  final ImagePolicy images;
  final ProcessingPolicy processing;
  final AppLimits limits;

  const AppConfig({
    required this.apiVersion,
    required this.supabase,
    required this.images,
    required this.processing,
    required this.limits,
  });

  factory AppConfig.defaults(String baseUrl) {
    final clean = baseUrl.endsWith('/') ? baseUrl.substring(0, baseUrl.length - 1) : baseUrl;
    final wsBase = clean.startsWith('https://')
        ? clean.replaceFirst('https://', 'wss://')
        : clean.replaceFirst('http://', 'ws://');
    return AppConfig(
      apiVersion: '1.0.0',
      supabase: SupabasePublicConfig(
        url: '$clean/supabase',
        anonKey: '',
        realtimeUrl: '$wsBase/supabase/realtime/v1/websocket',
      ),
      images: const ImagePolicy(
        maxLongSidePx: 1920,
        jpegQuality: 85,
        maxUploadBytes: 16777216,
        accepted: ['image/jpeg', 'image/png', 'image/bmp'],
        avatarMaxBytes: 2097152,
      ),
      processing: const ProcessingPolicy(
        suggestedPollMs: [100, 150, 250, 500],
        timeoutSeconds: 180,
      ),
      limits: const AppLimits(
        captionMax: 500,
        commentMax: 500,
        defaultPageSize: 20,
        maxPageSize: 50,
      ),
    );
  }

  factory AppConfig.fromJson(Map<String, dynamic> json, String fallbackBaseUrl) {
    final def = AppConfig.defaults(fallbackBaseUrl);
    final sb = json['supabase'] is Map ? Map<String, dynamic>.from(json['supabase']) : <String, dynamic>{};
    final img = json['images'] is Map ? Map<String, dynamic>.from(json['images']) : <String, dynamic>{};
    final proc = json['processing'] is Map ? Map<String, dynamic>.from(json['processing']) : <String, dynamic>{};
    final lim = json['limits'] is Map ? Map<String, dynamic>.from(json['limits']) : <String, dynamic>{};
    return AppConfig(
      apiVersion: json['apiVersion']?.toString() ?? def.apiVersion,
      supabase: SupabasePublicConfig(
        url: sb['url']?.toString() ?? def.supabase.url,
        anonKey: sb['anonKey']?.toString() ?? def.supabase.anonKey,
        realtimeUrl: sb['realtimeUrl']?.toString() ?? def.supabase.realtimeUrl,
      ),
      images: ImagePolicy(
        maxLongSidePx: (img['maxLongSidePx'] as num?)?.toInt() ?? def.images.maxLongSidePx,
        jpegQuality: (img['jpegQuality'] as num?)?.toInt() ?? def.images.jpegQuality,
        maxUploadBytes: (img['maxUploadBytes'] as num?)?.toInt() ?? def.images.maxUploadBytes,
        accepted: img['accepted'] is List
            ? (img['accepted'] as List).map((e) => e.toString()).toList()
            : def.images.accepted,
        avatarMaxBytes: (img['avatarMaxBytes'] as num?)?.toInt() ?? def.images.avatarMaxBytes,
      ),
      processing: ProcessingPolicy(
        suggestedPollMs: proc['suggestedPollMs'] is List
            ? (proc['suggestedPollMs'] as List).map((e) => (e as num).toInt()).toList()
            : def.processing.suggestedPollMs,
        timeoutSeconds: (proc['timeoutSeconds'] as num?)?.toInt() ?? def.processing.timeoutSeconds,
      ),
      limits: AppLimits(
        captionMax: (lim['captionMax'] as num?)?.toInt() ?? def.limits.captionMax,
        commentMax: (lim['commentMax'] as num?)?.toInt() ?? def.limits.commentMax,
        defaultPageSize: (lim['defaultPageSize'] as num?)?.toInt() ?? def.limits.defaultPageSize,
        maxPageSize: (lim['maxPageSize'] as num?)?.toInt() ?? def.limits.maxPageSize,
      ),
    );
  }
}

class SupabasePublicConfig {
  final String url;
  final String anonKey;
  final String realtimeUrl;
  const SupabasePublicConfig({required this.url, required this.anonKey, required this.realtimeUrl});
}

class ImagePolicy {
  final int maxLongSidePx;
  final int jpegQuality;
  final int maxUploadBytes;
  final List<String> accepted;
  final int avatarMaxBytes;

  const ImagePolicy({
    required this.maxLongSidePx,
    required this.jpegQuality,
    required this.maxUploadBytes,
    required this.accepted,
    required this.avatarMaxBytes,
  });
}

class ProcessingPolicy {
  final List<int> suggestedPollMs;
  final int timeoutSeconds;
  const ProcessingPolicy({required this.suggestedPollMs, required this.timeoutSeconds});
}

class AppLimits {
  final int captionMax;
  final int commentMax;
  final int defaultPageSize;
  final int maxPageSize;
  const AppLimits({
    required this.captionMax,
    required this.commentMax,
    required this.defaultPageSize,
    required this.maxPageSize,
  });
}

class FilterParamSchema {
  final String key;
  final String type; // 'enum' | 'range'
  final String label;
  final dynamic defaultValue;
  final List<dynamic> values;
  final double min;
  final double max;
  final double step;

  const FilterParamSchema({
    required this.key,
    required this.type,
    required this.label,
    required this.defaultValue,
    this.values = const [],
    this.min = 0,
    this.max = 1,
    this.step = 0.1,
  });

  factory FilterParamSchema.fromEntry(String key, Map<String, dynamic> json) {
    return FilterParamSchema(
      key: key,
      type: json['type']?.toString() ?? 'range',
      label: json['label']?.toString() ?? key,
      defaultValue: json['default'],
      values: json['values'] is List ? List<dynamic>.from(json['values'] as List) : const [],
      min: (json['min'] as num?)?.toDouble() ?? 0,
      max: (json['max'] as num?)?.toDouble() ?? 1,
      step: (json['step'] as num?)?.toDouble() ?? 0.1,
    );
  }
}

class FilterInfo {
  final String code;
  final String name;
  final String description;
  final String kind;
  final List<FilterParamSchema> params;

  const FilterInfo({
    required this.code,
    required this.name,
    required this.description,
    required this.kind,
    required this.params,
  });

  factory FilterInfo.fromJson(Map<String, dynamic> json) {
    final rawParams = json['params'];
    final parsed = <FilterParamSchema>[];
    if (rawParams is Map) {
      for (final entry in rawParams.entries) {
        if (entry.value is Map) {
          parsed.add(FilterParamSchema.fromEntry(
            entry.key.toString(),
            Map<String, dynamic>.from(entry.value as Map),
          ));
        }
      }
    }
    return FilterInfo(
      code: json['code']?.toString() ?? '',
      name: json['name']?.toString() ?? json['code']?.toString() ?? '',
      description: json['description']?.toString() ?? '',
      kind: json['kind']?.toString() ?? '',
      params: parsed,
    );
  }

  Map<String, dynamic> defaultParams() {
    final map = <String, dynamic>{};
    for (final p in params) {
      if (p.defaultValue != null) {
        map[p.key] = p.defaultValue;
      } else if (p.values.isNotEmpty) {
        map[p.key] = p.values.first;
      } else {
        map[p.key] = p.min;
      }
    }
    return map;
  }

  String get kindLabel {
    switch (kind) {
      case 'convolution':
        return 'Convolución';
      case 'transform':
        return 'Transformación';
      case 'composition':
        return 'Composición';
      default:
        return kind;
    }
  }
}

class UserSummary {
  final String id;
  final String username;
  final String? displayName;
  final String? avatarUrl;

  const UserSummary({
    required this.id,
    required this.username,
    this.displayName,
    this.avatarUrl,
  });

  factory UserSummary.fromJson(Map<String, dynamic> json) {
    return UserSummary(
      id: json['id']?.toString() ?? '',
      username: json['username']?.toString() ?? 'usuario',
      displayName: json['displayName']?.toString(),
      avatarUrl: json['avatarUrl']?.toString(),
    );
  }

  String get title => (displayName != null && displayName!.trim().isNotEmpty) ? displayName! : username;
}

class UserProfile {
  final String id;
  final String email;
  final String username;
  final String? displayName;
  final String? bio;
  final String? avatarUrl;
  final DateTime? createdAt;

  const UserProfile({
    required this.id,
    required this.email,
    required this.username,
    this.displayName,
    this.bio,
    this.avatarUrl,
    this.createdAt,
  });

  factory UserProfile.fromJson(Map<String, dynamic> json) {
    return UserProfile(
      id: json['id']?.toString() ?? '',
      email: json['email']?.toString() ?? '',
      username: json['username']?.toString() ?? '',
      displayName: json['displayName']?.toString(),
      bio: json['bio']?.toString(),
      avatarUrl: json['avatarUrl']?.toString(),
      createdAt: json['createdAt'] != null ? DateTime.tryParse(json['createdAt'].toString()) : null,
    );
  }

  String get title => (displayName != null && displayName!.trim().isNotEmpty) ? displayName! : username;
}

class PublicProfile {
  final String id;
  final String username;
  final String? displayName;
  final String? bio;
  final String? avatarUrl;
  final int postCount;
  final bool isMe;
  final DateTime? createdAt;

  const PublicProfile({
    required this.id,
    required this.username,
    this.displayName,
    this.bio,
    this.avatarUrl,
    required this.postCount,
    required this.isMe,
    this.createdAt,
  });

  factory PublicProfile.fromJson(Map<String, dynamic> json) {
    return PublicProfile(
      id: json['id']?.toString() ?? '',
      username: json['username']?.toString() ?? '',
      displayName: json['displayName']?.toString(),
      bio: json['bio']?.toString(),
      avatarUrl: json['avatarUrl']?.toString(),
      postCount: (json['postCount'] as num?)?.toInt() ?? 0,
      isMe: json['isMe'] == true,
      createdAt: json['createdAt'] != null ? DateTime.tryParse(json['createdAt'].toString()) : null,
    );
  }

  String get title => (displayName != null && displayName!.trim().isNotEmpty) ? displayName! : username;
}

class GpuMetrics {
  final bool launched;
  final int? width;
  final int? height;
  final int? blockX;
  final int? blockY;
  final int? gridX;
  final int? gridY;
  final int? totalThreads;
  final double? kernelMs;
  final double? h2dMs;
  final double? d2hMs;
  final double? auxMs;
  final double? queueWaitMs;
  final double? encodeMs;
  final String? gpuName;
  final String? kernels;
  final String unit;

  const GpuMetrics({
    required this.launched,
    this.width,
    this.height,
    this.blockX,
    this.blockY,
    this.gridX,
    this.gridY,
    this.totalThreads,
    this.kernelMs,
    this.h2dMs,
    this.d2hMs,
    this.auxMs,
    this.queueWaitMs,
    this.encodeMs,
    this.gpuName,
    this.kernels,
    this.unit = 'ms',
  });

  factory GpuMetrics.fromJson(Map<String, dynamic> json) {
    return GpuMetrics(
      launched: json['launched'] == true,
      width: (json['width'] as num?)?.toInt(),
      height: (json['height'] as num?)?.toInt(),
      blockX: (json['blockX'] as num?)?.toInt(),
      blockY: (json['blockY'] as num?)?.toInt(),
      gridX: (json['gridX'] as num?)?.toInt(),
      gridY: (json['gridY'] as num?)?.toInt(),
      totalThreads: (json['totalThreads'] as num?)?.toInt(),
      kernelMs: (json['kernelMs'] as num?)?.toDouble(),
      h2dMs: (json['h2dMs'] as num?)?.toDouble(),
      d2hMs: (json['d2hMs'] as num?)?.toDouble(),
      auxMs: (json['auxMs'] as num?)?.toDouble(),
      queueWaitMs: (json['queueWaitMs'] as num?)?.toDouble(),
      encodeMs: (json['encodeMs'] as num?)?.toDouble(),
      gpuName: json['gpuName']?.toString(),
      kernels: json['kernels']?.toString(),
      unit: json['unit']?.toString() ?? 'ms',
    );
  }
}

class JobDto {
  final String id;
  final String status;
  final String filter;
  final Map<String, dynamic> params;
  final DateTime? createdAt;
  final DateTime? startedAt;
  final DateTime? finishedAt;
  final String? errorCode;
  final String? errorMessage;
  final String? originalUrl;
  final String? resultUrl;
  final GpuMetrics? metrics;

  const JobDto({
    required this.id,
    required this.status,
    required this.filter,
    required this.params,
    this.createdAt,
    this.startedAt,
    this.finishedAt,
    this.errorCode,
    this.errorMessage,
    this.originalUrl,
    this.resultUrl,
    this.metrics,
  });

  factory JobDto.fromJson(Map<String, dynamic> json) {
    final err = json['error'] is Map ? Map<String, dynamic>.from(json['error'] as Map) : null;
    final met = json['metrics'] is Map ? Map<String, dynamic>.from(json['metrics'] as Map) : null;
    return JobDto(
      id: json['id']?.toString() ?? '',
      status: json['status']?.toString() ?? 'PENDING',
      filter: json['filter']?.toString() ?? '',
      params: json['params'] is Map ? Map<String, dynamic>.from(json['params'] as Map) : <String, dynamic>{},
      createdAt: json['createdAt'] != null ? DateTime.tryParse(json['createdAt'].toString()) : null,
      startedAt: json['startedAt'] != null ? DateTime.tryParse(json['startedAt'].toString()) : null,
      finishedAt: json['finishedAt'] != null ? DateTime.tryParse(json['finishedAt'].toString()) : null,
      errorCode: err?['code']?.toString(),
      errorMessage: err?['message']?.toString(),
      originalUrl: json['originalUrl']?.toString(),
      resultUrl: json['resultUrl']?.toString(),
      metrics: met != null ? GpuMetrics.fromJson(met) : null,
    );
  }

  bool get isPending => status == 'PENDING' || status == 'RUNNING';
  bool get isDone => status == 'DONE';
  bool get isFailed => status == 'FAILED' || status == 'REJECTED';
}

/// Publicación original de la que nace un remix.
class RemixOrigin {
  final String postId;
  final String userId;
  final String username;
  final String? displayName;

  const RemixOrigin({
    required this.postId,
    required this.userId,
    required this.username,
    this.displayName,
  });

  factory RemixOrigin.fromJson(Map<String, dynamic> json) {
    return RemixOrigin(
      postId: json['postId']?.toString() ?? '',
      userId: json['userId']?.toString() ?? '',
      username: json['username']?.toString() ?? 'usuario',
      displayName: json['displayName']?.toString(),
    );
  }

  String get title => (displayName != null && displayName!.trim().isNotEmpty) ? displayName! : username;
}

class PostDto {
  final String id;
  final UserSummary author;
  final String imageUrl;
  final int width;
  final int height;
  final String filter;
  final String caption;
  final int likeCount;
  final int commentCount;
  final bool likedByMe;
  final bool mine;
  final DateTime? createdAt;
  final RemixOrigin? remixOf;
  final int remixCount;

  const PostDto({
    required this.id,
    required this.author,
    required this.imageUrl,
    required this.width,
    required this.height,
    required this.filter,
    required this.caption,
    required this.likeCount,
    required this.commentCount,
    required this.likedByMe,
    required this.mine,
    this.createdAt,
    this.remixOf,
    this.remixCount = 0,
  });

  bool get isRemix => remixOf != null;

  factory PostDto.fromJson(Map<String, dynamic> json) {
    final authorMap = json['author'] is Map ? Map<String, dynamic>.from(json['author'] as Map) : <String, dynamic>{};
    return PostDto(
      id: json['id']?.toString() ?? '',
      author: UserSummary.fromJson(authorMap),
      imageUrl: json['imageUrl']?.toString() ?? '',
      width: (json['width'] as num?)?.toInt() ?? 1,
      height: (json['height'] as num?)?.toInt() ?? 1,
      filter: json['filter']?.toString() ?? '',
      caption: json['caption']?.toString() ?? '',
      likeCount: (json['likeCount'] as num?)?.toInt() ?? 0,
      commentCount: (json['commentCount'] as num?)?.toInt() ?? 0,
      likedByMe: json['likedByMe'] == true,
      mine: json['mine'] == true,
      createdAt: json['createdAt'] != null ? DateTime.tryParse(json['createdAt'].toString()) : null,
      remixOf: json['remixOf'] is Map ? RemixOrigin.fromJson(Map<String, dynamic>.from(json['remixOf'] as Map)) : null,
      remixCount: (json['remixCount'] as num?)?.toInt() ?? 0,
    );
  }

  PostDto copyWith({
    String? caption,
    int? likeCount,
    int? commentCount,
    bool? likedByMe,
    int? remixCount,
  }) {
    return PostDto(
      id: id,
      author: author,
      imageUrl: imageUrl,
      width: width,
      height: height,
      filter: filter,
      caption: caption ?? this.caption,
      likeCount: likeCount ?? this.likeCount,
      commentCount: commentCount ?? this.commentCount,
      likedByMe: likedByMe ?? this.likedByMe,
      mine: mine,
      createdAt: createdAt,
      remixOf: remixOf,
      remixCount: remixCount ?? this.remixCount,
    );
  }

  double get aspectRatio {
    if (width <= 0 || height <= 0) return 1.0;
    return (width / height).clamp(0.5, 2.0);
  }
}

class CommentDto {
  final String id;
  final String postId;
  final UserSummary author;
  final String body;
  final bool mine;
  final DateTime? createdAt;

  const CommentDto({
    required this.id,
    required this.postId,
    required this.author,
    required this.body,
    required this.mine,
    this.createdAt,
  });

  factory CommentDto.fromJson(Map<String, dynamic> json) {
    final authorMap = json['author'] is Map ? Map<String, dynamic>.from(json['author'] as Map) : <String, dynamic>{};
    return CommentDto(
      id: json['id']?.toString() ?? '',
      postId: json['postId']?.toString() ?? '',
      author: UserSummary.fromJson(authorMap),
      body: json['body']?.toString() ?? '',
      mine: json['mine'] == true,
      createdAt: json['createdAt'] != null ? DateTime.tryParse(json['createdAt'].toString()) : null,
    );
  }
}

class LikerDto {
  final UserSummary user;
  final DateTime? likedAt;

  const LikerDto({required this.user, this.likedAt});

  factory LikerDto.fromJson(Map<String, dynamic> json) {
    final userMap = json['user'] is Map ? Map<String, dynamic>.from(json['user'] as Map) : <String, dynamic>{};
    return LikerDto(
      user: UserSummary.fromJson(userMap),
      likedAt: json['likedAt'] != null ? DateTime.tryParse(json['likedAt'].toString()) : null,
    );
  }
}

class CursorPage<T> {
  final List<T> items;
  final String? nextCursor;

  const CursorPage({required this.items, this.nextCursor});

  factory CursorPage.fromJson(Map<String, dynamic> json, T Function(Map<String, dynamic>) mapper) {
    final raw = json['items'] is List ? json['items'] as List : const [];
    return CursorPage(
      items: raw.whereType<Map>().map((e) => mapper(Map<String, dynamic>.from(e))).toList(),
      nextCursor: json['nextCursor']?.toString(),
    );
  }
}
