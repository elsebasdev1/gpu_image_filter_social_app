# API REST del backend (Spring WebFlux)

Base: `http://<host>:8080` (detrás de nginx en el despliegue final). JSON, codificación UTF-8.
Autenticación: `Authorization: Bearer <access_token>` (JWT emitido por Supabase Auth; el backend verifica la firma HS256, `exp` y `aud=authenticated`).
Errores: `{"error": {"code": "...", "message": "..."}}`.

## Configuración pública (la app solo necesita la URL de la API)
`GET /api/config` (sin token) devuelve lo que la app necesita para arrancar, de modo que **la única configuración de la APK es la URL de la API**:
```json
{"apiVersion":"1.0.0",
 "supabase":{"url":"http://<host>:8080/supabase","anonKey":"<clave pública>","realtimeUrl":"ws://<host>:8080/supabase/realtime/v1/websocket"},
 "images":{"maxLongSidePx":1920,"jpegQuality":85,"maxUploadBytes":16777216,"accepted":["image/jpeg","image/png","image/bmp"],"avatarMaxBytes":2097152},
 "processing":{"suggestedPollMs":[100,150,250,500],"timeoutSeconds":180},
 "limits":{"captionMax":500,"commentMax":500,"defaultPageSize":20,"maxPageSize":50}}
```
La `anonKey` es pública por diseño (solo permite lo que las políticas RLS autorizan); los secretos de servidor nunca se exponen.

## Autenticación (Supabase Auth)
| Método y ruta | Cuerpo | Respuesta |
|---|---|---|
| `POST /api/auth/register` | `{email, password (8-72), username? (3-30 [A-Za-z0-9_.]), displayName?}` | 201 `{accessToken, refreshToken, expiresIn, tokenType, user:{id,email}}` · 409 `usuario_existente` · 422 `validacion`/`password_debil` |
| `POST /api/auth/login` | `{email, password}` | 200 sesión · 401 `credenciales_invalidas` |
| `POST /api/auth/refresh` | `{refreshToken}` | 200 sesión · 401 `sesion_invalida` |
| `POST /api/auth/logout` | — (con Bearer) | 204 |

El perfil (`profiles`) se crea con un trigger sobre `auth.users` (relación 1:1). El backend no guarda contraseñas.

## Perfil y catálogo
| Método y ruta | Descripción |
|---|---|
| `GET /api/me` | `{id, email, username, displayName, bio, createdAt}` |
| `PATCH /api/me` | `{displayName?, bio?}` (solo los campos enviados) |
| `GET /api/filters` | los 6 filtros: `[{code, name, description, kind, params}]`; `params` describe los parámetros permitidos |

## Procesamiento
### `POST /api/jobs` — multipart/form-data
Campos: `image` (archivo JPEG/PNG/BMP) **o** `sourcePostId` (UUID de una publicación: **remix**, se procesa la foto de esa publicación sin subir archivo; exactamente uno de los dos), `filter` (código), `params` (JSON opcional, p. ej. `{"mask":9}`). Cabecera opcional `Idempotency-Key` (8–80 caracteres).
- **202** `JobDto` en cuanto la GPU acepta el trabajo (estado `PENDING`); `Location: /api/jobs/{id}`.
- **200** si la `Idempotency-Key` ya existe: devuelve el mismo trabajo sin reprocesar (evita envíos duplicados).
- Errores: 422 `origen_ambiguo` (se enviaron `image` y `sourcePostId`) / `entrada_invalida` (no se envió ninguno) / `post_invalido` · 404 `post_no_encontrado` (remix de una publicación que no existe) · 415 `formato_no_soportado` · 400 `archivo_invalido` · 413 `archivo_demasiado_grande` / `imagen_demasiado_grande` · 422 `filtro_desconocido` / `parametros_invalidos` / `dimensiones_invalidas` · **429 `cola_llena`** (+`Retry-After`) · 503 `gpu_no_disponible` · 502 `gpu_inaccesible`.
- Todo envío que llega a la GPU deja una fila en el historial: `REJECTED` (no se aceptó: validación, cola llena) o `FAILED` (error del lado servidor), con métricas `launched=false`.

### `GET /api/jobs/{id}`
`JobDto`: `{id, status, filter, params, createdAt, startedAt, finishedAt, error:{code,message}|null, originalUrl, resultUrl, metrics}`.
`status`: `PENDING → DONE | FAILED` (`REJECTED` si no se aceptó). `originalUrl` y `resultUrl` son **URLs firmadas** de Supabase Storage (1 h). Un job ajeno responde 404.

`metrics`: `{launched, width, height, blockX, blockY, gridX, gridY, totalThreads, kernelMs, h2dMs, d2hMs, auxMs, queueWaitMs, encodeMs, gpuName, kernels, unit:"ms"}`. Con `launched=false` los campos de lanzamiento son `null`.

### `GET /api/jobs` y `GET /api/me/history`
Historial del usuario autenticado, del más reciente al más antiguo. Query: `limit` (def. 20, máx. 50), `cursor` (el `nextCursor` anterior). Respuesta: `{items:[JobDto], nextCursor|null}`.

## Publicaciones, feed, "me gusta" y comentarios (estilo Instagram)
Todas las rutas exigen `Authorization: Bearer`. El usuario sale siempre del JWT. Las páginas usan un **cursor opaco** (`nextCursor`, `null` al final): paginación por clave `(created_at, id)`, sin repetir ni omitir elementos aunque se publique algo mientras se hace scroll. `limit`: por defecto 20, mínimo 1, máximo 50.

`PostDto`: `{id, author:{id,username,displayName,avatarUrl}, imageUrl, width, height, filter, caption, likeCount, commentCount, likedByMe, mine, createdAt, remixOf, remixCount}`. `remixOf` es `{postId, userId, username, displayName}` si la publicación es un **remix** (nació de la foto de otra) y `null` si no lo es o si la original se borró; `remixCount` es cuántos remixes directos tiene. `imageUrl` es una URL **pública** del bucket `posts`; `width`/`height` permiten reservar el espacio antes de descargar la foto.

| Método y ruta | Descripción | Respuestas |
|---|---|---|
| `GET /api/feed?cursor&limit` | feed **cronológico** global (lo más reciente primero) | 200 `{items:[PostDto], nextCursor}` · 422 `cursor_invalido` |
| `POST /api/posts` `{jobId, caption?}` | publica el resultado de un procesamiento **propio y terminado** (caption ≤ 500) | 201 `PostDto` + `Location` · 404 `job_no_encontrado` · 409 `job_no_listo` / `ya_publicado` · 422 |
| `GET /api/posts/{id}/remixes?cursor&limit` | remixes **directos** de una publicación (más reciente primero) | 200 `{items:[PostDto], nextCursor}` · 404 |
| `GET /api/posts/{id}/chain` | linaje: de la foto original a esta publicación, pasando por cada remix (hasta 25 niveles) | 200 `[PostDto]` (raíz primero) · 404 |
| `GET /api/posts/{id}` | una publicación | 200 · 404 `post_no_encontrado` |
| `PATCH /api/posts/{id}` `{caption}` | edita la descripción (solo el autor) | 200 · 403 `prohibido` · 404 |
| `DELETE /api/posts/{id}` | borra la publicación, su archivo, sus likes y comentarios (solo el autor); el historial de procesamiento se conserva | 204 · 403 · 404 |
| `PUT /api/posts/{id}/like` | da "me gusta" (idempotente) | 200 `{liked:true, likeCount}` · 404 |
| `DELETE /api/posts/{id}/like` | quita el "me gusta" (idempotente) | 200 `{liked:false, likeCount}` |
| `GET /api/posts/{id}/likes?cursor&limit` | quién dio "me gusta" (más reciente primero) | 200 `{items:[{user, likedAt}], nextCursor}` |
| `GET /api/posts/{id}/comments?cursor&limit` | comentarios en orden cronológico | 200 `{items:[ComentarioDto], nextCursor}` |
| `POST /api/posts/{id}/comments` `{body}` | comenta (1–500 caracteres, sin espacios sobrantes) | 201 `ComentarioDto` · 422 |
| `DELETE /api/posts/{id}/comments/{commentId}` | borra un comentario: su autor **o el dueño de la publicación** | 204 · 403 `prohibido` · 404 `comentario_no_encontrado` |

`ComentarioDto`: `{id, postId, author, body, mine, createdAt}`.

### Usuarios y foto de perfil
| Método y ruta | Descripción |
|---|---|
| `GET /api/users?q=&limit=` | búsqueda por prefijo de usuario o nombre visible (1–30 caracteres; máx. 20 resultados; los comodines de LIKE se escapan) |
| `GET /api/users/{username}` | perfil público `{id, username, displayName, bio, avatarUrl, postCount, isMe, createdAt}` (no distingue mayúsculas) · 404 `usuario_no_encontrado` |
| `GET /api/users/{username}/posts?cursor&limit` | cuadrícula del perfil (`PostDto`, más reciente primero) |
| `PUT /api/me/avatar` | multipart `image` (JPEG/PNG ≤ 2 MB; la app la reduce a ~320 px). Reemplaza y borra la anterior · 413 / 415 |
| `DELETE /api/me/avatar` | quita la foto de perfil |

### Tiempo real
La app escribe siempre por el backend y **lee en vivo** suscribiéndose a Supabase Realtime (`postgres_changes`, con su JWT; RLS filtra lo que cada usuario puede recibir): `posts` (publicaciones nuevas, ediciones, borrados), `likes` y `comments` (filtro `post_id=eq.<id>`; los DELETE traen `old_record` completo) y `processing_jobs` (estado de sus procesamientos; solo los propios). Esperar el mensaje `system` «Subscribed to PostgreSQL» antes de contar con recibir eventos.

## Archivos temporales y resultados fallidos
- El servicio GPU nunca escribe la imagen original en disco; su resultado temporal se borra al terminar el procesamiento (el backend lo mueve a Storage y pide la limpieza), por `DELETE`, por TTL de 15 min o al reiniciar (detalle en [gpu-service/README.md](../gpu-service/README.md)).
- En Storage, el original se sube al aceptarse el trabajo y se conserva como parte del historial; un procesamiento `FAILED` o `REJECTED` **no deja resultado**: solo su fila en el historial (estado, error y métricas con `launched=false`). Un original sin resultado puede quedar en `originals` tras un `FAILED`; el barrido de huérfanos marca `FAILED` los trabajos que quedaron sin terminar.
- Al borrar una publicación se borra su copia pública; los archivos del procesamiento (`originals`, `results`) permanecen mientras exista su historial.

## Flujo de una solicitud (resumen)
1. La app envía la imagen **ya redimensionada y comprimida** (ver política más abajo) con su JWT.
2. El backend valida el JWT, el formato por cabecera y el filtro; inserta el job (`PENDING`) y llama al servicio GPU por `http://gpu-service:8000`.
3. Si la GPU acepta → **202**; si rechaza → se registra `REJECTED`/`FAILED` y se responde el error.
4. Sin bloquear hilos: sube el original a Storage (`originals`), espera con una consulta larga al servicio GPU, descarga el resultado, lo sube a `results` y, en una transacción, guarda las métricas y marca `DONE`.
5. La app consulta `GET /api/jobs/{id}` (o se suscribe por Realtime a `processing_jobs`).

## Política de imágenes (compresión y tamaños)
Las plataformas grandes no suben la foto original: el cliente la **redimensiona y recomprime antes de subir** (Instagram limita el ancho a 1080 px y re-codifica), y el servidor genera las versiones que sirve. Aquí:
- **App (cliente):** lado mayor ≤ 1920 px, JPEG calidad 85, orientación EXIF aplicada y metadatos eliminados. Una foto de 12 MP (~5 MB) sube como ~0,4–0,8 MB.
- **Backend:** acepta hasta `MAX_UPLOAD_MB` (16 MB) y verifica el formato por cabecera. Los límites duros (≤ 16 Mpx y lado ≤ 6000 px) los impone el servicio GPU, de modo que las pruebas pueden usar imágenes grandes.
- **Resultado:** el servicio GPU entrega JPEG (calidad 95) y se guarda tal cual en Storage; así el bucket `results` (32 MB) nunca se desborda.
- **Privacidad:** la decodificación y recodificación en la GPU eliminan EXIF (p. ej. ubicación GPS).

## Remix
Un remix es una publicación que nace de la foto de otra: el usuario toca **Remix**, elige un filtro y la GPU lo aplica sobre la foto de esa publicación.
1. `POST /api/jobs` con `sourcePostId` y `filter` (sin archivo) → 202 `JobDto`; se consulta con `GET /api/jobs/{id}` como cualquier procesamiento.
2. `POST /api/posts {jobId, caption?}` publica el resultado. El **servidor** guarda de qué publicación viene (`parent_post_id`), copiándolo del procesamiento: el cliente no puede falsificarlo.
3. La publicación original muestra `remixCount`; el remix muestra `remixOf`. Con `GET /api/posts/{id}/chain` se obtiene la cadena completa y con `/remixes` los remixes de una publicación.
- Se puede remixear cualquier publicación (son públicas). Si el autor borra la original, los remixes se conservan como publicaciones propias (`remixOf: null`).
- Tiempo real: al publicarse un remix llega un `INSERT` en `posts` con `parent_post_id`; la app puede avisar al autor de la original.
