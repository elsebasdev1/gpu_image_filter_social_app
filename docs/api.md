# API REST del backend (Spring WebFlux)

Base: `http://<host>:8080` (detrás de nginx en el despliegue final). JSON, codificación UTF-8.
Autenticación: `Authorization: Bearer <access_token>` (JWT emitido por Supabase Auth; el backend verifica la firma HS256, `exp` y `aud=authenticated`).
Errores: `{"error": {"code": "...", "message": "..."}}`.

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
Campos: `image` (archivo JPEG/PNG/BMP), `filter` (código), `params` (JSON opcional, p. ej. `{"mask":9}`). Cabecera opcional `Idempotency-Key` (8–80 caracteres).
- **202** `JobDto` en cuanto la GPU acepta el trabajo (estado `PENDING`); `Location: /api/jobs/{id}`.
- **200** si la `Idempotency-Key` ya existe: devuelve el mismo trabajo sin reprocesar (evita envíos duplicados).
- Errores: 415 `formato_no_soportado` · 400 `archivo_invalido` · 413 `archivo_demasiado_grande` / `imagen_demasiado_grande` · 422 `filtro_desconocido` / `parametros_invalidos` / `dimensiones_invalidas` · **429 `cola_llena`** (+`Retry-After`) · 503 `gpu_no_disponible` · 502 `gpu_inaccesible`.
- Todo envío que llega a la GPU deja una fila en el historial: `REJECTED` (no se aceptó: validación, cola llena) o `FAILED` (error del lado servidor), con métricas `launched=false`.

### `GET /api/jobs/{id}`
`JobDto`: `{id, status, filter, params, createdAt, startedAt, finishedAt, error:{code,message}|null, originalUrl, resultUrl, metrics}`.
`status`: `PENDING → DONE | FAILED` (`REJECTED` si no se aceptó). `originalUrl` y `resultUrl` son **URLs firmadas** de Supabase Storage (1 h). Un job ajeno responde 404.

`metrics`: `{launched, width, height, blockX, blockY, gridX, gridY, totalThreads, kernelMs, h2dMs, d2hMs, auxMs, queueWaitMs, encodeMs, gpuName, kernels, unit:"ms"}`. Con `launched=false` los campos de lanzamiento son `null`.

### `GET /api/jobs` y `GET /api/me/history`
Historial del usuario autenticado, del más reciente al más antiguo. Query: `limit` (def. 20, máx. 50), `cursor` (el `nextCursor` anterior). Respuesta: `{items:[JobDto], nextCursor|null}`.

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
