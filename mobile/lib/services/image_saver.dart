import 'dart:typed_data';

import 'image_saver_io.dart' if (dart.library.js_interop) 'image_saver_web.dart' as impl;

Future<void> saveImageBytes(Uint8List bytes, {required String filename}) =>
    impl.saveImageBytes(bytes, filename: filename);
