# UPSGlam

Plataforma móvil de imágenes con procesamiento paralelo en GPU (proyecto interciclo, Computación Paralela, UPS).
Los usuarios suben una foto, le aplican un filtro ejecutado en GPU (PyCUDA) y la comparten en un feed con likes y comentarios.

| Componente | Tecnología | Estado |
|---|---|---|
| App móvil | Flutter (Android) | pendiente |
| Backend integrador | Java 21, Spring WebFlux, R2DBC | auth, perfil, procesamiento, historial y módulo social listos |
| Servicio GPU | Python, FastAPI, PyCUDA | listo (ver [gpu-service/README.md](gpu-service/README.md)) |
| Datos, auth, storage, realtime | Supabase (self-hosted) | listo |
| Balanceador | nginx | pendiente |
| Pruebas de carga | k6 | pendiente |

## Arquitectura

```
App ──► nginx ─┬─► backend-1 ─┐
               ├─► backend-2 ─┼─► gpu-service (cola acotada, 1 contexto CUDA) ─► GPU NVIDIA
               └─► Supabase (Auth · Postgres · Storage · Realtime)
```
Los contenedores propios se comunican por nombre de servicio sobre la red `upsglam-net`.

## Requisitos
Docker + Compose, NVIDIA Container Toolkit y una GPU NVIDIA con controlador compatible con CUDA 12+.
Verificar: `docker run --rm --gpus all nvidia/cuda:12.6.3-base-ubuntu24.04 nvidia-smi -L`.

## Puesta en marcha de Supabase (listo)
```bash
docker network create upsglam-net                 # una sola vez
cd supabase
cp .env.example .env && sh utils/generate-keys.sh --update-env   # genera secretos
docker compose up -d                              # 8 contenedores, gateway en :8000
cd .. && sh supabase/migrate.sh                   # tablas, RLS, buckets, realtime, filtros
bash supabase/tests/smoke.sh                      # 35 comprobaciones de modelo, permisos y Storage
```
Panel de administración: http://localhost:8000 (credenciales `DASHBOARD_*` de `supabase/.env`).
Modelo relacional: [docs/modelo_relacional.md](docs/modelo_relacional.md).

## Backend y servicio GPU
```bash
sh scripts/sync-env.sh                  # genera .env desde supabase/.env (no se versiona)
docker compose up -d --build            # gpu-service + backend (puerto 8080 solo en localhost)
bash scripts/e2e_backend.sh             # prueba de extremo a extremo con el stack real
```
API: [docs/api.md](docs/api.md) · servicio GPU: [gpu-service/README.md](gpu-service/README.md).

## Pruebas
| Qué | Comando | Cubre |
|---|---|---|
| JUnit del backend (217) | `sh scripts/test_backend.sh` | clientes (Auth, Storage, GPU) con servidor simulado, `JobService`, módulo social, seguridad JWT, controladores y 34 pruebas de repositorios contra el Postgres real (con rollback). Cobertura JaCoCo ≈ 96 % |
| Servicio GPU (96) | `docker compose run --rm gpu-service pytest -q` | filtros contra referencia numpy, API, cola, aislamiento, fallos |
| Base de datos (35) | `bash supabase/tests/smoke.sh` | restricciones, RLS y Storage |
| API de extremo a extremo | `bash scripts/e2e_backend.sh` | auth, 6 filtros, historial, idempotencia, errores |
| Social estilo Instagram | `python3 scripts/e2e_social.py` | publicar, feed paginado, likes (concurrentes), comentarios y permisos, perfiles, búsqueda, avatar |
| Carga de imágenes | `python3 scripts/e2e_uploads.py` | tamaños hasta 16 Mpx, 10 formatos/variantes, EXIF, límites, exactitud, 24 trabajos de 2 usuarios, saturación |
| Realtime | `~/dev/tools/pyenv/bin/python scripts/e2e_realtime.py` | eventos en vivo de jobs, publicaciones, likes, comentarios; RLS; reconexión (`pip install websockets`) |

## Variables de entorno
Ver [.env.example](.env.example). Los secretos de servidor nunca van en el código ni en la APK
(la APK solo incluye la URL de la API y la `anon key`, que es pública).

## Estructura
```
supabase/      compose recortado, migraciones SQL, seed, pruebas
gpu-service/   servicio REST PyCUDA y kernels propios
backend/       Spring WebFlux
mobile/        app Flutter
nginx/         balanceador y proxy
loadtest/      escenarios k6
docs/          modelo relacional, API, informe
```
