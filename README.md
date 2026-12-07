# UPSGlam

Plataforma móvil de imágenes con procesamiento paralelo en GPU (proyecto interciclo, Computación Paralela, UPS).
Los usuarios suben una foto, le aplican un filtro ejecutado en GPU (PyCUDA) y la comparten en un feed con likes y comentarios en tiempo real. Extra propio: **Remix** (aplicar un filtro sobre la foto de otra persona y ver la cadena).

| Componente | Tecnología | Estado |
|---|---|---|
| App móvil y web | Flutter (Android y web) | lista: sesión, perfil, historial GPU, crear con filtros, feed, likes y comentarios en vivo, Remix ([mobile/README.md](mobile/README.md)) |
| Backend integrador | Java 21, Spring WebFlux, R2DBC | listo: auth, perfil, procesamiento, historial, módulo social y Remix |
| Servicio GPU | Python, FastAPI, PyCUDA | listo, con página de monitor en vivo (ver [gpu-service/README.md](gpu-service/README.md)) |
| Datos, auth, storage, realtime | Supabase (self-hosted) | listo |
| Balanceador y puerta de entrada | nginx + réplicas del backend | listo |
| Pruebas de carga | k6 | ejecutadas: carga, estrés y recuperación ([loadtest/README.md](loadtest/README.md), resultados en [docs/pruebas_carga.md](docs/pruebas_carga.md)) |

## Arquitectura

```
                           ┌─► backend (réplica 1) ─┐
App ──► nginx :8080 ───────┼─► backend (réplica N) ─┼─► gpu-service (cola acotada, 1 contexto CUDA) ─► GPU NVIDIA
        (único publicado)  │                        └─► Supabase: Auth · PostgreSQL · Storage (red interna)
                           └─► Supabase (solo Realtime por WebSocket + URLs de imágenes)
```
- **nginx es lo único publicado en el anfitrión** (`NGINX_PORT`, 8080). Además sirve la **web de la app** (`mobile/build/web`, ver «App móvil») y la página `/monitor/`. Balancea las réplicas del backend (round-robin sobre las IPs que resuelve Docker, con reintento en otra si una falla) y expone de Supabase solo `/supabase/realtime/v1/` y la lectura de imágenes (`/object/public`, `/object/sign`). Auth, REST, Studio y el resto quedan dentro de la red.
- El backend **no guarda estado** (todo está en PostgreSQL y Storage): cualquier réplica atiende cualquier solicitud, y se escala sin tocar nginx.
- Los contenedores propios se hablan por nombre de servicio en la red `upsglam-net` (`gpu-service`, `backend`, `supabase-gateway`).

## Requisitos y entorno de referencia
Docker + Compose, NVIDIA Container Toolkit y una GPU NVIDIA con controlador compatible con CUDA 12+.
Verificar: `docker run --rm --gpus all nvidia/cuda:12.6.3-base-ubuntu24.04 nvidia-smi -L`.

Entorno con el que se desarrolló y midió (detalle completo y generado automáticamente en [docs/evidencia/carga-local/local-2/environment.json](docs/evidencia/carga-local/local-2/environment.json)):

| | |
|---|---|
| CPU / RAM | AMD Ryzen 9 6900HS (16 hilos) / 30 GB |
| Sistema operativo | Arch Linux, kernel 7.3.6 |
| GPU y controlador | NVIDIA GeForce RTX 3060 Laptop 6 GB, controlador 620.73.04 (CUDA 13.5) |
| CUDA en la imagen del servicio GPU | toolkit 13.4 (`nvidia/cuda:13.4.3-devel-ubuntu24.04`); requiere un controlador con soporte CUDA ≥ 13.4 (cambiar la imagen base en `gpu-service/Dockerfile` si el controlador es más antiguo) |
| Python / PyCUDA | 3.12.3 / 2026.1 (versiones fijadas en `gpu-service/requirements.txt`) |
| Java / Spring Boot | OpenJDK 21 / 3.5.16 (se compila dentro de Docker; no hace falta JDK en el anfitrión) |
| Docker / Compose | 29.10.1 / 5.8.0; nginx 1.27; Supabase self-hosted con PostgreSQL 17 |
| App móvil | Flutter 3.50.1 (Dart ≥ 3.14), JDK 17 para Gradle, Android SDK 36 (solo para compilar la APK) |
| Pruebas de carga | k6 2.4.0 |

**Scripts de prueba en Python** (e2e de Realtime y balanceo, análisis de k6): `python3 -m venv .venv && . .venv/bin/activate && pip install -r scripts/requirements.txt`. Los scripts `e2e_social.py`, `e2e_uploads.py` y `e2e_backend.sh` solo usan la biblioteca estándar e ImageMagick (`magick`).

## Puesta en marcha de Supabase (listo)
```bash
docker network create upsglam-net                 # una sola vez
cd supabase
cp .env.example .env && sh utils/generate-keys.sh --update-env   # genera secretos
docker compose up -d                              # 8 contenedores, gateway en :8000
cd .. && sh supabase/migrate.sh                   # migraciones 001…010: tablas, RLS, buckets, realtime, filtros, Remix
bash supabase/tests/smoke.sh                      # 36 comprobaciones de modelo, permisos y Storage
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

## App móvil (Flutter)
```bash
cd mobile && flutter pub get
flutter test                           # 12 pruebas de modelos y widgets
flutter build apk --release            # APK -> mobile/build/app/outputs/flutter-apk/app-release.apk
flutter build web --release            # web -> mobile/build/web (nginx la sirve en http://<servidor>:8080/)
```
- Compila la web **antes** de `docker compose up`: nginx monta `mobile/build/web`; sin ella, `/` responde el 404 JSON. Si la recompilas con nginx ya levantado, reinícialo (`docker restart nginx`): Flutter borra y recrea la carpeta y el contenedor sigue viendo la versión anterior.
- La URL de la API se cambia dentro de la app (icono de servidor, arriba a la derecha). Por defecto: `http://10.0.2.2:8080` (emulador) y `http://localhost:8080` (web).
- La APK habilita tráfico HTTP en claro (entorno académico, sin TLS). No lleva secretos: solo la URL de la API y la `anon key` pública que entrega `GET /api/config`.
- Cada vez que se cambie el código de la app hay que recompilar la APK para que incluya los cambios.

## Acceso desde otro dispositivo (demo y pruebas)
1. Averigua la IP de la laptop en la LAN (`ip -4 addr`) o usa tu IP pública con el puerto 8080 reenviado en el router (TCP 8080 → laptop).
2. Indica la base pública que verá la app y regenera el `.env`: `SUPABASE_PUBLIC_URL=http://<IP>:8080/supabase sh scripts/sync-env.sh --force` y `docker compose up -d`.
3. En la app, la URL de la API es `http://<IP>:8080`. (HTTP sin TLS: la APK habilita tráfico en claro para este entorno académico.)
4. Si hay firewall: abrir solo el 8080/TCP. El gateway de Supabase (8000) y Postgres quedan en `127.0.0.1`.
5. Alternativa sin red, con el teléfono por USB y depuración activada: `adb reverse tcp:8080 tcp:8080` y en la app `http://localhost:8080` (no hace falta cambiar `SUPABASE_PUBLIC_URL`). Para una demostración «desde otro dispositivo», usa la red local (WiFi o punto de acceso del celular); el USB es el plan B.
API: [docs/api.md](docs/api.md) · servicio GPU: [gpu-service/README.md](gpu-service/README.md).

## Pruebas
| Qué | Comando | Cubre |
|---|---|---|
| JUnit del backend (243) | `sh scripts/test_backend.sh` | clientes (Auth, Storage, GPU) con servidor simulado, `JobService`, módulo social y Remix, seguridad JWT, controladores y 39 pruebas de repositorios contra el Postgres real (con rollback). Cobertura JaCoCo ≈ 96 % |
| Servicio GPU (97) | `docker compose run --rm gpu-service pytest -q` | filtros contra referencia numpy, API, cola, aislamiento, fallos |
| Base de datos (36) | `bash supabase/tests/smoke.sh` | restricciones, RLS y Storage |
| API de extremo a extremo | `bash scripts/e2e_backend.sh` | auth, 6 filtros, historial, idempotencia, errores |
| Carga, estrés y recuperación | `sh loadtest/run/run_all.sh` | plan k6 completo (≈ 30 min) con análisis y gráficas; ver [loadtest/README.md](loadtest/README.md) y los resultados en [docs/pruebas_carga.md](docs/pruebas_carga.md) |
| Balanceo y réplicas | `python3 scripts/e2e_lb.py` | reparto, estado compartido, exposición, límites, escalado 2→3→2, `kill -9` bajo carga, apagado ordenado, WebSocket de 80 s, recuperación (cambia temporalmente las réplicas) |
| Social estilo Instagram | `python3 scripts/e2e_social.py` | publicar, feed paginado, likes (concurrentes), comentarios y permisos, perfiles, búsqueda, avatar y Remix (cadena, paginación, origen no falsificable) |
| Carga de imágenes | `python3 scripts/e2e_uploads.py` | tamaños hasta 16 Mpx, 10 formatos/variantes, EXIF, límites, exactitud, 24 trabajos de 2 usuarios, saturación |
| Realtime | `python3 scripts/e2e_realtime.py` | eventos en vivo de jobs, publicaciones, likes, comentarios; RLS; reconexión (requiere el venv de arriba) |
| App Flutter (12) | `cd mobile && flutter test` | modelos (incluido Remix) y widgets principales |

## Variables de entorno
Hay dos archivos de ejemplo, ambos comentados en español (qué controla cada variable, para qué sirve y cómo se genera):
- [supabase/.env.example](supabase/.env.example): configuración de Supabase. `cp .env.example .env && sh utils/generate-keys.sh --update-env` genera todos los secretos.
- [.env.example](.env.example): configuración de UPSGlam (backend, servicio GPU, nginx). `sh scripts/sync-env.sh` crea el `.env` a partir de este ejemplo y rellena los secretos con los de `supabase/.env` (`--force` lo regenera).

Los `.env` reales **no se versionan**. Los secretos de servidor nunca van en el código ni en la APK (la APK solo necesita la URL de la API: la `anon key`, que es pública, se la entrega `GET /api/config`).

## Estructura
```
supabase/      compose recortado, migraciones SQL, seed, pruebas
gpu-service/   servicio REST PyCUDA y kernels propios
backend/       Spring WebFlux
mobile/        app Flutter (Android y web)
nginx/         balanceador y proxy
loadtest/      plan k6 (escenarios, ejecución, monitoreo, análisis y sondas)
scripts/       pruebas de extremo a extremo, feed de demostración (seed_feed.py), carga para demos (demo_carga.py) y utilidades
docs/          API, modelo relacional, resultados de carga y evidencias, créditos de las fotos, guía de conexión de la app
```

## Monitor de la GPU (para demostraciones)

Con el stack levantado, abre **http://localhost:8080/monitor/**: muestra en vivo la utilización y memoria de la GPU,
temperatura, consumo, la cola de procesamiento y los últimos procesamientos con sus tiempos (kernel, copias, espera).
Para verla trabajar sin usar la app: `python3 scripts/demo_carga.py --segundos 30 --hilos 6`.

## Remix

Cada publicación tiene un botón **Remix**: el usuario elige un estilo (sin parámetros técnicos), la GPU lo aplica sobre la foto de esa
publicación y se publica como un remix. La publicación nueva muestra «Remix de @usuario», la original cuenta sus remixes y una pantalla
muestra la **cadena** (foto original → remix → remix del remix). El autor de la original recibe un aviso en vivo por Realtime.
Detalles de la API en `docs/api.md` (sección Remix).

## Feed de demostración

`python3 scripts/seed_feed.py --limpiar` deja el sistema con el mismo feed en cualquier equipo: 5 usuarios (`demo_ana`, `demo_beto`, `demo_carla`,
`demo_diego`, `demo_elena`; contraseña `Demo12345!`) y 10 fotos reales de edificios, personas, animales y paisaje, cada una con el filtro que mejor le queda,
con likes y comentarios. Las fotos se descargan de Wikimedia Commons (licencias libres, créditos en `docs/creditos_fotos.md`) y se procesan de verdad en la GPU.
Sin `--limpiar` solo agrega lo que falte. Con `--limpiar` se borran usuarios, publicaciones, historial y archivos (salvo los de las pruebas de carga).
Después de limpiar, las sesiones abiertas en la app ya no sirven: hay que volver a iniciar sesión.
