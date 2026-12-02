import 'dart:convert';
import 'dart:js_interop';
import 'dart:typed_data';

@JS('document.createElement')
external _JSAnchor _createElement(String tag);

extension type _JSAnchor(JSObject _) implements JSObject {
  external set href(String value);
  external set download(String value);
  external void click();
}

Future<void> saveImageBytes(Uint8List bytes, {required String filename}) async {
  final anchor = _createElement('a')
    ..href = 'data:image/jpeg;base64,${base64Encode(bytes)}'
    ..download = filename;
  anchor.click();
}
