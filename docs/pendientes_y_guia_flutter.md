# Pendientes del proyecto y guía para la app Flutter

Estado actual: **el backend, el servicio GPU, la base de datos, el despliegue, las pruebas y la app Flutter están completos y verificados. Quedan los entregables de cierre: APK final, informe y presentación en PDF, y la demostración desde otro dispositivo en red local.**
Este archivo es el punto de partida para quien desarrolle la app: qué falta, cómo conectarse al servidor, el contrato de la API y qué verificar.

Documentación relacionada: [README](../README.md) (arquitectura y puesta en marcha) · [docs/api.md](api.md) (contrato REST completo) · [modelo relacional](modelo_relacional.md) · [resultados de carga](pruebas_carga.md) · [servicio GPU](../gpu-service/README.md).

---

## 1. Estado frente a lo que pide `tarea.md`

| Requisito | Estado | Dónde está la evidencia |
|---|---|---|
| 6 filtros/efectos propios en PyCUDA (media, nitidez, laplaciano + Sobel, sepia y efecto **UPS** con logo, duotono y viñeta) | ✅ | `gpu-service/kernels/*.cu`, 97 pruebas en GPU real contra referencia numpy |
| Documentar cada filtro (operación, parámetros, coeficientes, bordes, convolución vs transformación), distribución en bloques/hilos, tipos, memoria y transferencias | ✅ (hay que llevarlo al informe) | [gpu-service/README.md](../gpu-service/README.md), cabeceras de los `.cu` y de `app/gpu/motor.py` |
| Servicio REST GPU: id por solicitud, estado, métricas (filtro, tamaño, bloque, grid, hilos totales, tiempo con eventos CUDA), validación por contenido, política de concurrencia, diagnóstico sin GPU | ✅ | [gpu-service/README.md](../gpu-service/README.md), `gpu-service/tests/` |
| Backend WebFlux: Supabase Auth, perfil, publicaciones (CRUD con dueño), feed cronológico, likes y comentarios, historial y métricas, no bloqueo | ✅ | [docs/api.md](api.md), 243 pruebas JUnit (96 % de cobertura), e2e |
| Modelo relacional con claves y restricciones, RLS, SQL reproducible | ✅ | `supabase/migrations/001…010`, [modelo_relacional.md](modelo_relacional.md), `supabase/tests/smoke.sh` |
| Storage: originales y resultados, URLs públicas/firmadas, permisos coherentes, temporales y fallos | ✅ | migración 006, [docs/api.md](api.md#archivos-temporales-y-resultados-fallidos) |
| Docker Compose (backend + PyCUDA + nginx), red por nombre de servicio, GPU, `.env.example`, README con versiones | ✅ | `docker-compose.yml`, [README](../README.md) |
| App Flutter (Android y web) | ✅ hecha; **hay que compilar la APK final** con el código actual (incluye Remix) | `mobile/`, [mobile/README.md](../mobile/README.md) |
| **Demostración desde un dispositivo distinto al servidor, con la APK** | ⚪ por ensayar en red local (WiFi o punto de acceso del celular) | guía de la §4 y README |
| Pruebas funcionales (6 filtros, uso real de GPU, aislamiento, entradas inválidas, social, historial/métricas, recuperación) | ✅ por API; ⚪ falta la evidencia del flujo completo desde la APK (capturas o video) | scripts `scripts/e2e_*.py`, `supabase/tests/smoke.sh` |
| Pruebas de carga, estrés y recuperación con k6, métricas pedidas, análisis y límites | ✅ en local; ⚪ opcional repetir desde el home server | [pruebas_carga.md](pruebas_carga.md), `loadtest/`, [evidencia](evidencia/carga-local/) |
| Informe PDF | ✅ redactado (en revisión); no se versiona | §5 |
| Presentación (diapositivas) y defensa | ✅ presentación HTML lista (no se versiona); falta el PDF y ensayar la defensa | §6 |
| Repositorio con todo el código | ✅ listo para subir (local, historial limpio, sin secretos) | §7 |

Nota: la app ya se probó con un teléfono Android real contra este servidor (Android y web sincronizados en vivo). Falta ensayar la demostración completa en red local y dejar la evidencia del flujo cargar → procesar → guardar → publicar desde la APK.

---

## 2. Lo que falta por hacer (priorizado)

### A. App Flutter (obligatorio, lo hace otro integrante)
Pantallas y funciones que exige la tarea:
1. Registro, inicio y cierre de sesión.
2. Carga de una imagen, elección de uno de los **6 filtros** y sus parámetros permitidos (se arman con `GET /api/filters`).
3. Estado de la solicitud, mensajes de error claros y **prevención de envíos duplicados** (cabecera `Idempotency-Key`).
4. Mostrar **original y resultado**, con opción de **descargar/guardar** en la galería.
5. **Publicar** el resultado, ver el **feed cronológico** y gestionar las publicaciones propias (editar descripción, borrar).
6. **Likes y comentarios con actualización en tiempo real** (Supabase Realtime, §3.8).
7. **Perfil** (ver y editar nombre/bio/foto) e **historial** de procesamientos con filtro, resultado y estado.
8. La URL de la API **configurable** (pantalla de ajustes o variable de compilación), para cambiar de entorno sin recompilar.
9. Generar la **APK** (`flutter build apk`) y documentar cómo configurar la API.

Orientación de UX (el profesor pidió «algo como Instagram», simple y con buena UI): tres pestañas — **Feed**, **Crear**, **Perfil**. «Crear» en una sola pantalla: elegir foto → carrusel de filtros con sus parámetros → **Procesar** → comparar antes/después → **Publicar** o **Guardar**. El historial vive dentro de Perfil. Scroll infinito con `nextCursor`, *pull to refresh*, y reservar el espacio de cada foto con `width`/`height` que ya entrega la API (sin saltos de diseño).

### B. Pruebas con el servidor desde el celular
Ver la §4 (conexión) y la §4.3 (lista de comprobación para la demostración y la evidencia).

### C. Validación funcional documentada (para el informe)
La tarea pide «entradas, pasos, resultado esperado, resultado obtenido y evidencia». Hoy esa evidencia existe **en forma de pruebas automáticas** (salida PASS/FAIL en `scripts/e2e_*.py`, `supabase/tests/smoke.sh`, JUnit y pytest). Falta armar la tabla del informe con capturas y agregar:
- imágenes representativas antes/después de cada filtro y del efecto UPS (región afectada y regla de mezcla: ver `gpu-service/tests/test_efectos.py`);
- la ruta de ejecución y los **registros vinculados a una solicitud identificable** que demuestran el uso real de la GPU: `docker logs gpu-service | grep <job_id>` (eventos `queued`, `started`, `finished` con bloque, grid, hilos y `kernel_ms`) y la misma fila en `gpu_metrics`;
- el flujo completo **desde la APK** (inicio de sesión → cargar → procesar → ver → guardar → publicar → ver en el feed) y el de **dos usuarios en dos sesiones** con likes y comentarios en vivo.

### D. Opcional pero recomendable
- Repetir la campaña de k6 **desde el home server por la LAN** (el plan ya lo soporta: [loadtest/README.md](../loadtest/README.md#5-cómo-ejecutar)); separa el generador del sistema medido.
- Una prueba de despliegue **desde cero en otra máquina** siguiendo solo el README (ver §7).

---

## 3. Guía para el desarrollo de la app

### 3.1 Levantar el backend para desarrollar
Requiere Docker, NVIDIA Container Toolkit y GPU NVIDIA (ver el [README](../README.md)). Con el stack ya instalado en la laptop servidor:
```bash
docker compose up -d                       # gpu-service + backend (2 réplicas) + nginx en :8080
python3 scripts/seed_feed.py --limpiar        # opcional: 5 usuarios demo y 10 fotos reales con likes y comentarios (demo_ana@demo.local / Demo12345!)
curl http://localhost:8080/api/config      # comprobación
```
Quien desarrolle la app **no necesita la GPU en su equipo**: solo necesita llegar al servidor (§4).

### 3.2 Configuración: solo la URL de la API
La app solo guarda la **URL base de la API** (p. ej. `http://192.168.1.3:8080`). Al arrancar llama a `GET /api/config` (sin token), que devuelve la dirección del WebSocket de Realtime, la `anonKey` pública de Supabase, la política de imágenes y los límites. **No hay que copiar claves a la APK.** Los secretos de servidor nunca viajan a la app.

### 3.3 Convenciones de la API
- JSON UTF-8; autenticación con `Authorization: Bearer <accessToken>` (JWT de Supabase Auth).
- Errores siempre como `{"error": {"code": "...", "message": "..."}}`; mostrar `message` al usuario (está en español) y usar `code` para la lógica.
- Paginación por **cursor opaco**: pedir `?limit=20`, y para la siguiente página repetir con `&cursor=<nextCursor>` hasta que `nextCursor` sea `null`.
- Fechas ISO-8601 con zona horaria.
- Referencia completa de endpoints, campos y errores: [docs/api.md](api.md).

Códigos de error más frecuentes y qué hacer en la app:

| HTTP | `code` | Qué mostrar / hacer |
|---|---|---|
| 401 | `no_autenticado` | token vencido: intentar `POST /api/auth/refresh`; si falla, ir a inicio de sesión |
| 401 | `credenciales_invalidas` | «Correo o contraseña incorrectos» |
| 409 | `usuario_existente` | «Ya existe una cuenta con ese correo» |
| 422 | `validacion`, `password_debil` | mostrar `message` junto al campo |
| 415 / 400 / 413 | `formato_no_soportado`, `archivo_invalido`, `imagen_demasiado_grande`, `archivo_demasiado_grande` | la foto no es válida o es demasiado grande (no debería pasar si la app la reduce antes) |
| 422 | `parametros_invalidos`, `filtro_desconocido` | no debería pasar si la UI usa `GET /api/filters` |
| **429** | `cola_llena` (+ `Retry-After`) | «El servidor está ocupado, reintenta en unos segundos»; reintentar tras `Retry-After` |
| 503 / 502 | `gpu_no_disponible`, `gpu_inaccesible`, `backend_no_disponible` | «Servicio no disponible, intenta más tarde» |
| 409 | `ya_publicado`, `job_no_listo` | el resultado ya está publicado / aún no termina |
| 403 | `prohibido` | acción no permitida (no es tu publicación o comentario) |

### 3.4 Autenticación
Todo pasa por el backend (`/api/auth/register`, `login`, `refresh`, `logout`); el backend habla con Supabase Auth.
- **No usar `supabase_flutter` para iniciar sesión**: nginx **no expone** `/auth/v1` ni `/rest/v1` (solo Realtime e imágenes). El token se obtiene del backend.
- Guardar `accessToken` y `refreshToken` con `flutter_secure_storage`. El access token dura ~1 h: ante un 401 llamar a `refresh` una vez y repetir la petición; si falla, cerrar sesión.
- El registro devuelve la sesión directamente (la confirmación por correo está desactivada en este entorno).

### 3.5 Política de imágenes (comprimir antes de subir, como hacen las plataformas grandes)
La app **no debe subir la foto original** de la cámara. Antes de enviar:
- reducir el **lado mayor a ≤ 1920 px** (`images.maxLongSidePx`), conservando la proporción;
- codificar como **JPEG calidad 85** (`images.jpegQuality`);
- aplicar la **orientación EXIF** y eliminar los metadatos (ubicación GPS);
- foto de perfil: ~320 px, ≤ 2 MB (`images.avatarMaxBytes`), JPEG o PNG.

Esto convierte una foto de 12 MP (~5 MB) en ~0,4–0,8 MB. Con `image_picker` basta `maxWidth`/`maxHeight: 1920` e `imageQuality: 85`; para más control, `flutter_image_compress`. El backend acepta hasta `maxUploadBytes` (16 MB) y el servicio GPU rechaza imágenes de más de 16 Mpx o 6000 px de lado, pero **no confiar en esos límites**: son una red de seguridad.

### 3.6 Procesar una imagen (flujo y estados)
1. `POST /api/jobs` (multipart: `image`, `filter`, `params` como JSON) con una cabecera **`Idempotency-Key`** nueva por cada toque del botón (UUID). Si hay que reintentar la misma petición (red caída), **reutilizar la misma clave**: el servidor devuelve el mismo trabajo (200) en vez de procesarlo dos veces. Deshabilitar el botón mientras se envía.
2. Respuesta **202** con el trabajo en estado `PENDING`. Consultar `GET /api/jobs/{id}` con *backoff* (100, 150, 250 ms y luego cada 500 ms; `processing.suggestedPollMs`) hasta `DONE`, `FAILED` o `REJECTED`, con un tiempo máximo de `processing.timeoutSeconds` (180 s). Alternativa: suscribirse por Realtime a `processing_jobs` (§3.8), **siempre con el sondeo como respaldo**.
3. En `DONE`, el trabajo trae `originalUrl` y `resultUrl` (URLs firmadas válidas ~1 h) y `metrics` (tiempo de kernel, hilos, etc., por si se quieren mostrar). Descargar la imagen con una petición GET normal para mostrarla o **guardarla en la galería** (`gal`, `image_gallery_saver` u otro).
4. Si `FAILED`/`REJECTED`, mostrar `error.message`. Estados: `PENDING → DONE | FAILED`; `REJECTED` = no se aceptó (validación o cola llena).
5. Publicar: `POST /api/posts` con `{jobId, caption}`.

El historial (`GET /api/jobs` o `/api/me/history`, paginado) trae por cada procesamiento el filtro, estado, URLs firmadas y métricas.

### 3.7 Feed, likes, comentarios, perfil y búsqueda
- Feed: `GET /api/feed` (cronológico global). Cada `PostDto` trae `author`, `imageUrl` (pública, se puede cachear), `width`/`height`, `likeCount`, `commentCount`, `likedByMe` y `mine` (para mostrar editar/borrar solo en lo propio).
- Likes: `PUT /api/posts/{id}/like` y `DELETE` son **idempotentes** (se puede hacer *optimistic update* y reconciliar con el `likeCount` de la respuesta).
- Comentarios: `GET/POST /api/posts/{id}/comments`; borrar con `DELETE …/comments/{commentId}` (lo puede hacer su autor o el dueño de la publicación).
- Perfil: `GET /api/me`, `PATCH /api/me`, `PUT/DELETE /api/me/avatar`; público: `GET /api/users/{username}` y `…/posts`; búsqueda: `GET /api/users?q=`.

### 3.8 Tiempo real (Supabase Realtime)
La app **escribe siempre por el backend** y **lee en vivo** por WebSocket. Datos de conexión desde `GET /api/config`: `supabase.realtimeUrl` y `supabase.anonKey`.

Protocolo (Phoenix) — probado de extremo a extremo con `scripts/e2e_realtime.py`:
1. Abrir `realtimeUrl + "?apikey=" + anonKey + "&vsn=1.0.0"`.
2. Enviar `phx_join` al tópico `realtime:<nombre>` con `config.postgres_changes = [{event:"*", schema:"public", table:"likes", filter:"post_id=eq.<id>"}, …]` y `access_token = <accessToken del backend>`.
3. **Esperar el mensaje `system` «Subscribed to PostgreSQL» antes de contar con recibir cambios** (llega *después* de responder al `join`; sin esperar se pierden eventos).
4. Mandar un `heartbeat` cada ~25 s. Si se renueva el token, enviar el evento `access_token`. Si se cae la conexión, reconectar y volver a pedir la primera página (los eventos perdidos no se reenvían).

Qué se puede escuchar (RLS filtra por usuario): `posts` (INSERT/UPDATE/DELETE), `likes` y `comments` (con `post_id=eq.<id>`; los DELETE traen `old_record` completo), `processing_jobs` (solo los del propio usuario). Latencia medida: ~0,1–0,5 s desde la acción hasta el evento.

Notas para Flutter (**sin probar aún en Dart**; la referencia que sí pasa es el script de Python):
- Con `supabase_flutter`, no usar su módulo de autenticación (nginx no expone `/auth/v1`): crear el cliente con el token propio, p. ej. `SupabaseClient(url, anonKey, accessToken: () async => tokenDelBackend)` con `url` = `supabase.url` de `/api/config` (termina en `/supabase`); o usar directamente el paquete `realtime_client`. Si algo no encaja, el protocolo de arriba se puede implementar con `web_socket_channel`.
- Los eventos de `likes`/`comments` sirven para actualizar contadores y listas; confirmar con la respuesta del backend.

### 3.9 Android: tráfico HTTP sin TLS
El entorno académico usa HTTP. En `android/app/src/main/AndroidManifest.xml`, dentro de `<application>`: `android:usesCleartextTraffic="true"`, y el permiso `INTERNET`. (Si se añade HTTPS con un certificado en nginx, quitar el cleartext.)

---

## 4. Probar contra el servidor

### 4.1 Cómo llegar al servidor
| Situación | URL de la API | Qué hacer |
|---|---|---|
| Teléfono por **USB** (depuración activa) | `http://localhost:8080` | `adb reverse tcp:8080 tcp:8080` (no usa red) |
| **Emulador** Android | `http://10.0.2.2:8080` | `SUPABASE_PUBLIC_URL=http://10.0.2.2:8080/supabase sh scripts/sync-env.sh --force` y `docker compose up -d` |
| Teléfono en la **misma WiFi** | `http://<IP-de-la-laptop>:8080` | `SUPABASE_PUBLIC_URL=http://<IP>:8080/supabase sh scripts/sync-env.sh --force` y `docker compose up -d`; abrir el 8080/TCP en el firewall |
| **Internet** (demo remota) | `http://<IP-pública>:8080` | reenviar el TCP 8080 del router a la laptop y usar esa IP en `SUPABASE_PUBLIC_URL` |

Importante: `SUPABASE_PUBLIC_URL` es la base de las URLs de imágenes que recibe la app; debe ser **la misma dirección que usa el teléfono** más `/supabase`. Solo el puerto 8080 de nginx se publica; Supabase (8000) y Postgres quedan en `127.0.0.1`.

### 4.2 Comprobaciones rápidas antes de empezar
```bash
curl http://<host>:8080/healthz                       # ok
curl http://<host>:8080/api/config                    # JSON con supabase, images, limits…
docker compose ps                                     # gpu-service, 2 backend y nginx "healthy"
```

### 4.3 Lista de comprobación del flujo completo desde la APK (sirve como evidencia)
1. Registro e inicio de sesión; cierre de sesión; sesión que se renueva sola.
2. Cargar una foto de la cámara/galería (verificar que sube reducida a ≤ 1920 px y que una foto vertical sale bien orientada).
3. Aplicar **cada uno de los 6 filtros**, incluido el **efecto UPS** (el logo debe aparecer abajo a la derecha); ver original y resultado; guardar en la galería.
4. Doble toque rápido en «Procesar»: debe crearse **un solo** procesamiento.
5. Publicar; ver la publicación en el feed y en el perfil; editar la descripción; borrarla.
6. **Dos teléfonos/sesiones**: A publica → B la ve aparecer sin recargar; B da like y comenta → A lo ve en vivo; B no puede editar ni borrar lo de A.
7. Historial de procesamientos con filtro, resultado y estado; un procesamiento fallido o rechazado debe verse como tal.
8. Errores: foto inválida (archivo que no es imagen), servidor apagado (mensaje claro y la app sigue usable), cola llena (429 con reintento).
9. Dispositivo **distinto al servidor** (requisito de la demostración): repetir los pasos 1–6 por la LAN o por Internet.

---

## 5. Informe PDF: contenidos y de dónde sacarlos

| Sección del informe | Fuente |
|---|---|
| Objetivo y descripción | `tarea.md`, [README](../README.md) |
| Arquitectura y responsabilidades de cada componente | [README](../README.md#arquitectura) (diagrama), [docs/api.md](api.md) |
| Modelo relacional | [modelo_relacional.md](modelo_relacional.md) (diagrama Mermaid: exportarlo a imagen) |
| Filtros y efecto UPS | [gpu-service/README.md](../gpu-service/README.md), `gpu-service/kernels/*.cu` |
| Paralelización (bloques, hilos, límites de acceso, tipos, memoria, transferencias) | cabeceras de `gpu-service/kernels/*.cu` y `gpu-service/app/gpu/motor.py` |
| Entorno (GPU, CPU, RAM, SO, controlador, CUDA, Python, PyCUDA, Java, Docker) | [README](../README.md#requisitos-y-entorno-de-referencia) |
| Pruebas funcionales | §2.C de este archivo, scripts `scripts/e2e_*`, resultados de JUnit/pytest |
| Metodología y resultados de carga, estrés y recuperación, tablas, gráficas, análisis, límites | [pruebas_carga.md](pruebas_carga.md), `loadtest/results/<corrida>/chart_*.png` |
| Limitaciones y conclusiones | §10 de [pruebas_carga.md](pruebas_carga.md) y la §8 de este archivo |
| **Contribuciones de cada integrante** | completar |

## 6. Presentación y defensa
- Cada integrante debe poder explicar: la **distribución del trabajo en la GPU**, el **flujo completo de una solicitud**, la **gestión de recursos y errores** y la **interpretación de las mediciones** (incluido el escenario automatizado, el límite observado y qué evidencia sustenta el cuello de botella). Respuestas de referencia: [gpu-service/README.md](../gpu-service/README.md), [docs/api.md](api.md) («Flujo de una solicitud»), [pruebas_carga.md](pruebas_carga.md) (§6 y §7).
- La demostración debe incluir procesamiento real, el efecto UPS y la interacción entre usuarios (§4.3).

## 7. Subir a GitHub (todavía no se subió)
Estado: repositorio local con historial limpio de un único autor, sin remoto, sin secretos ni imágenes (revisado), con `.env`, `supabase/.env`, datos de pruebas y resultados fuera del control de versiones. Para subirlo:
```bash
git remote add origin git@github.com:<usuario>/<repositorio>.git
git push -u origin main
```
Antes de dar por cerrado el repositorio:
- Pedir a quien lo clone que **levante todo siguiendo solo el README** (`docker network create upsglam-net` → Supabase → `supabase/migrate.sh` → `scripts/sync-env.sh` → `docker compose up -d --build`). Esa prueba **desde cero en otra máquina** todavía no se hizo (sí se verificó el repositorio y todas las pruebas en esta máquina).
- La imagen del servicio GPU **descarga el logo oficial de la UPS al construirse** (necesita Internet; si la URL cambiara, la construcción falla con un error claro).
- Las imágenes de la app Flutter **sí se versionan** dentro de `mobile/` (el `.gitignore` lo permite); el resto de imágenes del repositorio, no.
- Subir al AVAC: informe PDF, presentación y APK (el informe debe incluir el enlace al repositorio y a las evidencias).

## 8. Limitaciones y riesgos conocidos
- Ningún cliente Android real se ha probado todavía (§1).
- Realtime no se ha probado desde Dart (§3.8).
- El sistema procesa **~30 imágenes de 1920×1080 por segundo** como máximo en esta laptop; con varios teléfonos en la demo hay margen de sobra. El límite está en Supabase Storage, no en la GPU ([pruebas_carga.md](pruebas_carga.md)).
- Un `kill -9` del backend con trabajos en vuelo deja esos trabajos `PENDING` hasta que el barrido los marca `FAILED` (~3,5 min); un apagado ordenado sí espera a que terminen.
- HTTP sin TLS (decisión académica; ver §3.9).
- La API está en la versión 1.0.0 y se considera estable para la app; cualquier cambio de contrato debe actualizarse en [docs/api.md](api.md) y `GET /api/config` (`apiVersion`).
