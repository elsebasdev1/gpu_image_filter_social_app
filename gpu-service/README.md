# gpu-service — servicio REST de procesamiento GPU (FastAPI + PyCUDA)

Servicio **interno**: lo consume el backend por el nombre del servicio (`http://gpu-service:8000`), no la app.
Kernels propios en `kernels/*.cu` (compilados por PyCUDA al arrancar). Sin GPU responde con diagnóstico; **nunca** cae a CPU.

## Filtros
| code | tipo | operación | parámetros |
|---|---|---|---|
| `media` | convolución | box blur, máscara k×k de 1/k² | `mask` ∈ {3, 9, 21} (def. 3) |
| `nitidez` | convolución | `[0 -1 0; -1 5 -1; 0 -1 0]` | — |
| `laplaciano` | convolución | `[0 1 0; 1 -4 1; 0 1 0]`, +128 para visualizar | — |
| `sobel` | convolución (2 máscaras + magnitud) | `sqrt(Gx²+Gy²)` | — |
| `sepia` | transformación de color | matriz 3×3 con recorte y mezcla | `intensity` ∈ [0,1] (def. 1) |
| `ups` | composición | duotono azul/amarillo UPS + viñeta + placa y logo oficial (mezcla alfa) | `intensity` ∈ [0,1] (def. 0.8) |

Bordes: extensión con ceros (los vecinos fuera de la imagen no suman). Sepia y UPS no usan vecinos.
Distribución: 1 hilo por píxel, bloque `(threads,1)`, `grid=(ceil(w·h/threads), 3)` en convolución/Sobel (eje Y = canal) y `(…,1)` en sepia/UPS.
Tipos: u8 en los extremos, float32 en el cálculo. Hilos totales = `grid_x·grid_y·block_x·block_y`.
`kernel_ms` = kernel del filtro (eventos CUDA, con sincronización); `h2d_ms`, `d2h_ms` y `aux_ms` (conversiones u8↔f32) van aparte.

## Endpoints
Todas las llamadas llevan `X-User-Id: <uuid>` (lo pone el backend tras validar el JWT). Un trabajo solo es visible para su dueño (si no, 404).

| Método y ruta | Descripción |
|---|---|
| `POST /jobs?wait_s=N` | multipart: `image` (JPEG/PNG/BMP), `filter`, `params` (JSON), `job_id` (UUID, opcional), `threads` ∈ {64,128,256,512,1024}, `output` ∈ {png,jpeg}. `wait_s` (≤60) espera hasta N s: responde **200** si terminó, **202** si sigue en curso. |
| `GET /jobs/{id}` | estado y métricas |
| `GET /jobs/{id}/result` | imagen resultante (409 si no está `DONE`) |
| `DELETE /jobs/{id}` | libera los temporales (204) |
| `GET /health` | 200 con GPU, 503 sin GPU; cola, contadores y límites |
| `GET /monitor/estado` | Uso real de la GPU (`nvidia-smi`), cola, contadores y últimos procesamientos, sin datos de usuarios. Lo consume la página `/monitor` |
| `GET /filters` | catálogo |

Estados: `PENDING → RUNNING → DONE | FAILED`. Respuesta de un trabajo: `job_id, user_id, status, filter, params, width, height, created_at, started_at, finished_at, metrics, error, result_url`.

### Métricas (`metrics`)
`filter, width, height, block_x, block_y, grid_x, grid_y, total_threads, kernel_ms, h2d_ms, d2h_ms, aux_ms, queue_wait_ms, encode_ms, gpu_name, kernels, status, launched, unit:"ms"`.
Si la solicitud falla antes de lanzar el kernel: `launched=false` y `block_*`, `grid_*`, `total_threads`, `kernel_ms` (y h2d/d2h/aux) son `null`.

### Errores `{"error": {"code", "message"}}`
| HTTP | code | cuándo |
|---|---|---|
| 400 | `archivo_invalido` | vacío, no es imagen o está corrupta/truncada (se valida por contenido) |
| 413 | `archivo_demasiado_grande` / `imagen_demasiado_grande` | > `MAX_UPLOAD_MB`, > `MAX_PIXELES` o lado > `MAX_LADO` |
| 415 | `formato_no_soportado` | no es JPEG/PNG/BMP |
| 422 | `dimensiones_invalidas`, `filtro_desconocido`, `parametros_invalidos`, `job_id_invalido`, `user_id_invalido`, `falta_archivo`, `falta_filtro` | entrada inválida |
| 404 | `job_no_encontrado` | no existe, expiró o es de otro usuario |
| 409 | `job_duplicado`, `resultado_no_listo`, `job_en_curso` | |
| 429 | `cola_llena` (+ `Retry-After`) | rechazo controlado; **no** crea trabajo |
| 503 | `gpu_no_disponible` | sin GPU / contexto CUDA no inicializado |

Un trabajo `FAILED` lleva `error.code`: `cola_timeout`, `memoria_gpu_insuficiente`, `error_procesamiento`, `recurso_no_disponible` (logo), `error_interno`.

## Política de solicitudes simultáneas
Se aceptan solicitudes concurrentes, pero **un único hilo trabajador es dueño del contexto CUDA y ejecuta un kernel a la vez**
(la GPU se usa en exclusiva; los kernels no se solapan). Las demás esperan en una **cola FIFO de `TAMANO_COLA` (8) plazas**:
- cola llena → **429** inmediato (antes de gastar CPU/RAM en decodificar);
- un trabajo que espera más de `TIEMPO_MAX_COLA_S` (120 s) se descarta como `FAILED/cola_timeout` sin ocupar la GPU;
- la decodificación de imágenes (CPU) se limita a `MAX_DECODIFICACIONES` (2) a la vez; la codificación del resultado se hace fuera del hilo de la GPU.

Con 6 GB de VRAM y imágenes ≤ 16 Mpx (≈ 0,5 GB por solicitud), serializar evita competir por memoria.

## Archivos temporales y fallos
La imagen original **nunca se escribe en disco** (vive en memoria hasta terminar, con éxito o fallo). El resultado se guarda en
`/tmp/upsglam-resultados/<job_id>/` y se elimina con `DELETE`, al vencer `TTL_RESULTADOS_S` (900 s), al superar `MAX_TRABAJOS` (300; se borran los más antiguos) y al reiniciar el servicio. Un trabajo fallido no deja archivos, solo su registro (estado, error y métricas con `launched=false`) hasta el TTL.

## Registros
Una línea JSON por evento en la salida estándar: `queued`, `started`, `finished`/`failed`, `rejected`, siempre con `job_id` y `user_id`; `finished` incluye filtro, bloque, grid, hilos totales, `kernel_ms` y los kernels lanzados. Es la evidencia de uso real de la GPU y de correlación con el historial del backend.

## Pruebas
```bash
docker compose build gpu-service
docker compose run --rm gpu-service pytest -q     # 97 pruebas, usan la GPU real
```
