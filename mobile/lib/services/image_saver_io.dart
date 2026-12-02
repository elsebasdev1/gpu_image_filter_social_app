import 'dart:typed_data';

import 'package:gal/gal.dart';

Future<void> saveImageBytes(Uint8List bytes, {required String filename}) async {
  await Gal.putImageBytes(bytes, album: 'UPS Glam', name: filename);
}
