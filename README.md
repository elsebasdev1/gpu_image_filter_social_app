# UPSGlam

Plataforma móvil de imágenes con procesamiento paralelo en GPU (proyecto interciclo, Computación Paralela, UPS).
Los usuarios suben una foto, le aplican un filtro ejecutado en GPU (PyCUDA) y la comparten en un feed con likes y comentarios.

| Componente | Tecnología | Estado |
|---|---|---|
| App móvil | Flutter (Android) | pendiente |
| Backend integrador | Java 21, Spring WebFlux, R2DBC | auth, perfil, procesamiento, historial y módulo social listos |
| Servicio GPU | Python, FastAPI, PyCUDA | listo (ver [gpu-service/README.md](gpu-service/README.md)) |
| Datos, auth, storage, realtime | Supabase (self-hosted) | listo |
| Balanceador y puerta de entrada | nginx + réplicas del backend | listo |
| Pruebas de carga | k6 | plan y herramientas listos ([loadtest/README.md](loadtest/README.md)) |

## Arquitectura

```
                           ┌─► backend (réplica 1) ─┐
App ──► nginx :8080 ───────┼─► backend (réplica N) ─┼─► gpu-service (cola acotada, 1 contexto CUDA) ─► GPU NVIDIA
        (único publicado)  │                        └─► Supabase: Auth · PostgreSQL · Storage (red interna)
                           └─► Supabase (solo Realtime por WebSocket + URLs de imágenes)
```
- **nginx es lo único publicado en el anfitrión** (`NGINX_PORT`, 8080). Balancea las réplicas del backend (round-robin sobre las IPs que resuelve Docker, con reintento en otra si una falla) y expone de Supabase solo `/supabase/realtime/v1/` y la lectura de imágenes (`/object/public`, `/object/sign`). Auth, REST, Studio y el resto quedan dentro de la red.
- El backend **no guarda estado** (todo está en PostgreSQL y Storage): cualquier réplica atiende cualquier solicitud, y se escala sin tocar nginx.
- Los contenedores propios se hablan por nombre de servicio en la red `upsglam-net` (`gpu-service`, `backend`, `supabase-gateway`).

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
docker compose up -d --build            # gpu-service + backend (2 réplicas) + nginx en :8080
bash scripts/e2e_backend.sh             # prueba de extremo a extremo con el stack real
```
**Escalar el backend** (sin tocar nginx, que re-resuelve el DNS de Docker cada 5 s):
```bash
docker compose up -d --scale backend=3 --no-recreate backend      # o BACKEND_REPLICAS=3 en .env
```
Presupuesto de conexiones: Postgres admite 100; cada réplica usa hasta `DB_POOL_MAX` (15). 4 réplicas ≈ 60 más ~25 de los servicios de Supabase.

## Acceso desde otro dispositivo (demo y pruebas)
1. Averigua la IP de la laptop en la LAN (`ip -4 addr`) o usa tu IP pública con el puerto 8080 reenviado en el router (TCP 8080 → laptop).
2. Indica la base pública que verá la app y regenera el `.env`: `SUPABASE_PUBLIC_URL=http://<IP>:8080/supabase sh scripts/sync-env.sh --force` y `docker compose up -d`.
3. En la app, la URL de la API es `http://<IP>:8080`. (HTTP sin TLS: la APK habilita tráfico en claro para este entorno académico.)
4. Si hay firewall: abrir solo el 8080/TCP. El gateway de Supabase (8000) y Postgres quedan en `127.0.0.1`.
API: [docs/api.md](docs/api.md) · servicio GPU: [gpu-service/README.md](gpu-service/README.md).

## Pruebas
| Qué | Comando | Cubre |
|---|---|---|
| JUnit del backend (224) | `sh scripts/test_backend.sh` | clientes (Auth, Storage, GPU) con servidor simulado, `JobService`, módulo social, seguridad JWT, controladores y 34 pruebas de repositorios contra el Postgres real (con rollback). Cobertura JaCoCo ≈ 96 % |
| Servicio GPU (96) | `docker compose run --rm gpu-service pytest -q` | filtros contra referencia numpy, API, cola, aislamiento, fallos |
| Base de datos (35) | `bash supabase/tests/smoke.sh` | restricciones, RLS y Storage |
| API de extremo a extremo | `bash scripts/e2e_backend.sh` | auth, 6 filtros, historial, idempotencia, errores |
| Carga, estrés y recuperación | `sh loadtest/run_all.sh` | plan k6 completo (≈ 30 min) con análisis y gráficas; ver [loadtest/README.md](loadtest/README.md) y los resultados en [docs/pruebas_carga.md](docs/pruebas_carga.md) |
| Balanceo y réplicas | `~/dev/tools/pyenv/bin/python scripts/e2e_lb.py` | reparto, estado compartido, exposición, límites, escalado 2→3→2, `kill -9` bajo carga, apagado ordenado, WebSocket de 80 s, recuperación (cambia temporalmente las réplicas) |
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
