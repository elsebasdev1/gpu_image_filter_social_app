import 'dart:typed_data';

import 'package:flutter_image_compress/flutter_image_compress.dart';

class ImageUtils {
  /// Compresses and normalizes EXIF orientation so uploads stay under policy limits.
  static Future<Uint8List> prepareForUpload(
    Uint8List raw, {
    int maxLongSidePx = 1920,
    int quality = 85,
  }) async {
    try {
      final compressed = await FlutterImageCompress.compressWithList(
        raw,
        minWidth: maxLongSidePx,
        minHeight: maxLongSidePx,
        quality: quality,
        format: CompressFormat.jpeg,
        keepExif: false,
        autoCorrectionAngle: true,
      );
      if (compressed.isNotEmpty) return compressed;
    } catch (_) {
      // Fallback to raw bytes if codec/web environment rejects re-encoding.
    }
    return raw;
  }

  static Future<Uint8List> prepareAvatar(Uint8List raw) {
    return prepareForUpload(raw, maxLongSidePx: 320, quality: 85);
  }

  static String formatBytes(int bytes) {
    if (bytes < 1024) return '$bytes B';
    final kb = bytes / 1024;
    if (kb < 1024) return '${kb.toStringAsFixed(1)} KB';
    return '${(kb / 1024).toStringAsFixed(2)} MB';
  }
}
