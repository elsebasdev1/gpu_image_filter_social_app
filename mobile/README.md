# App UPS Glam (Flutter: Android y Web)

La aplicación soporta **Android** y **Web** e incluye autenticación, configuración de servidor, feed, creación y procesamiento de imágenes en GPU, publicación, likes, comentarios, perfil e historial.

## Ejecutar

```bash
flutter pub get
flutter run            # Android
flutter run -d chrome  # Web
```

- En **emulador Android**, la URL por defecto es `http://10.0.2.2:8080`.
- En **teléfono físico** (misma WiFi), configure `http://<IP-LAPTOP>:8080` desde **Configurar servidor**.
- En **Web**, la URL por defecto es `http://localhost:8080` (configurable también desde la interfaz). Nota: si el navegador accede desde otro origen/puerto durante desarrollo, el backend/nginx debe permitir CORS.

## Compilar

```bash
flutter build apk --release   # Android -> build/app/outputs/flutter-apk/app-release.apk
flutter build web --release   # Web     -> build/web/
```

El contrato completo está en [docs/api.md](../docs/api.md) y la guía de conexión en [docs/pendientes_y_guia_flutter.md](../docs/pendientes_y_guia_flutter.md).
