# Plan de pruebas de carga, estrés y recuperación (k6)

Mide **el flujo completo que usa la app**, a través del mismo punto de entrada (nginx) y con Supabase, WebFlux y PyCUDA reales:
login → `POST /api/jobs` (imagen) → consultas de estado → descarga del resultado. No se omite la autenticación ni ninguna etapa.

## Estructura de la carpeta
```
loadtest/
├── README.md             este plan
├── scenario.json         definición del escenario fijo (filtro, parámetros, resolución, imágenes)
├── k6/                   escenarios de k6: lib.js (flujo de un usuario y métricas), load.js, stress.js, recovery.js
├── setup/                make_data.py (imágenes, usuarios y hashes de referencia), cleanup.py (borra archivos de prueba de Storage)
├── run/                  run_all.sh (campaña completa), run_k6.sh (una fase), environment.sh (documenta el entorno), collect.sh (evidencias del servidor)
├── monitor/              monitor.sh (recursos del servidor), monitor_generator.sh (recursos del generador de carga)
├── analysis/             analyze.py (tablas, gráficas e informe a partir de los resultados)
├── probes/               probe.sh, probe_gpu.js, probe_storage.js (capacidad de un componente por separado)
├── data/                 generado por make_data.py: imágenes, usuarios y hashes (no se versiona)
└── results/<corrida>/    resultados de cada ejecución (no se versionan; ver docs/evidencia)
```

## 1. Escenario fijo
| | |
|---|---|
| Filtro y parámetros | `ups` (efecto institucional), `intensity=0.8` |
| Imagen | JPEG 1920×1080, calidad 85, ~300 KB (4 imágenes distintas, una por grupo de usuarios) |
| Usuarios | 320 usuarios reales registrados por la API; cada usuario virtual (VU) es un usuario distinto |
| Pausa entre fotos | 1 s (el usuario mira su resultado) |

**Por qué este escenario:** la app reduce toda foto a ≤ 1920 px antes de subirla (ver `docs/api.md`), así que 1920×1080 es la entrada realista más grande; el efecto UPS recorre todo el pipeline (decodificar, copiar a la GPU, kernel propio, codificar, subir a Storage, descargar). Con 4 imágenes distintas cada resultado se compara con un hash pre-validado y **un resultado entregado al usuario equivocado se detecta**. Los seis filtros se validan en las pruebas funcionales (`scripts/e2e_*.py`), no se repite este plan por filtro.

## 2. Qué se mide y cómo se cuenta
Una iteración = una foto procesada. Tiempo `e2e_ms` = desde el envío hasta tener **el resultado completo descargado y verificado**.
- **Procesamiento exitoso:** el job termina `DONE` + descarga completa (HTTP 200) + SHA-256 idéntico al resultado validado de esa imagen + el job pertenece al usuario, usa el filtro pedido y tiene métricas GPU `launched=true`. **Solo estos cuentan** para latencia y procesamientos/s.
- **Rechazo (HTTP 429, cola llena):** respuesta controlada; se cuenta aparte, no es error ni éxito.
- **Error:** cualquier otro caso (HTTP 4xx/5xx, estado `FAILED/REJECTED`, descarga mala, hash distinto, errores de consulta). **Timeout:** 60 s sin resultado.
- **Métricas HTTP vs procesamiento completo** (se reportan por separado): HTTP = `http_req_duration` por tipo de petición (`submit`, `poll`, `download`, `login`; en `summary_*.json`) y las columnas `submit_http_*`, `download_http_*`, `http_requests_per_second` de `levels.csv`; procesamiento = `e2e_ms`, `ok_per_second`. Una consulta de estado **no** es un procesamiento.
- **Consultas de estado:** a los 100, 250 y 500 ms y luego cada 500 ms (un primer intervalo fijo de 500 ms taparía la latencia real; la app puede usar Realtime, aquí se usa HTTP).
- Cada procesamiento queda en una línea `JOBREC` con su `jobId`; el análisis lo une con las métricas GPU guardadas en PostgreSQL (`gpu_metrics`) y con la línea de log del servicio GPU del mismo `jobId`.

## 3. Plan
| Fase | Usuarios simultáneos | Duración | Notas |
|---|---|---|---|
| Calentamiento | 5 | 30 s (5 s de subida + 25 s) | se etiqueta `warmup` y **no se mezcla** con las mediciones |
| **Carga** (×2, repetida) | **10 → 30 → 60** | por nivel: 10 s de subida + **120 s sostenidos** (≈ 7 min); 60 s de enfriamiento entre repeticiones | tres niveles crecientes; la repetición comprueba consistencia |
| **Estrés** | 20, 40, 60, 80, 100, 120, 160, 200, 260, 320 | por nivel: 10 s + 60 s | se aborta al cumplirse una **condición declarada antes** (abajo) |
| **Recuperación** | 10 | 180 s, 15 s después de terminar el estrés | se compara con el nivel 10 de la carga inicial |

**Condiciones de fin del estrés** (en `k6/stress.js`; k6 aborta si en el nivel actual, con ≥ 20 s de datos, ocurre alguna): (1) p95 de `e2e_ms` > **5000 ms**; (2) rechazos + errores + timeouts > **10 %** de los procesamientos iniciados; (3) se completó el último nivel (**320**: límite documentado = usuarios provisionados y capacidad del generador). No se busca provocar una caída: se registran los límites tal como aparecen.

**Elección de niveles (calibración previa en la misma laptop):** con 20 usuarios ≈ 16 procesamientos/s y p50 ≈ 180 ms; a partir de ~60 usuarios el rendimiento se aplana en ≈ 30/s y el tiempo crece de forma lineal (p50 1,5 s con 60, 4,7 s con 200). Por eso 10 = carga ligera, 30 = zona de rodilla, 60 = saturación.

## 4. Condiciones que se documentan solas
`run/environment.sh` guarda en `environment.json`: hardware, SO, GPU/driver/CUDA, versiones (Docker, Python, PyCUDA, Java, Spring Boot, nginx, PostgreSQL), configuración **efectiva** dentro de los contenedores (cola, hilos de decodificación/codificación, pool de BD, réplicas), ubicación del generador, red y RTT. El análisis registra además el desfase de reloj entre generador y servidor.

## 5. Cómo ejecutar
Preparación (una vez, en la laptop): `python3 loadtest/setup/make_data.py` (genera las 4 imágenes deterministas, 320 usuarios y los hashes de referencia; comprueba que cada resultado es idéntico en 3 ejecuciones). Los datos quedan en `loadtest/data/` (no se versionan; se reproducen con el script).

**A. Todo en la laptop** (el generador compite por CPU con el sistema: declararlo como limitación):
```bash
sh loadtest/run/run_all.sh [RUN_ID]      # ≈ 30 min: entorno, monitoreo, carga×2, estrés, recuperación, recolección y análisis
```
Para una prueba rápida de humo: `LOAD_LEVELS=5,10,15 LOAD_HOLD_S=10 STRESS_LEVELS=10,30,60 STRESS_HOLD_S=15 RECOVERY_VUS=5 RECOVERY_HOLD_S=15 RAMP_S=3 WARMUP_S=8 COOL_S=5 sh loadtest/run/run_all.sh humo`.

**B. Generador en el home server (LAN)** — separa el generador del sistema medido:
```bash
# laptop (servidor)
export RUN=$(date +%Y%m%d-%H%M); GENERATOR_LOCATION="home server (LAN, cable)" BASE_URL=http://<IP-laptop>:8080 NETWORK_NOTE="Gigabit LAN" RUN_ID=$RUN sh loadtest/run/environment.sh >/dev/null
sh loadtest/monitor/monitor.sh start $RUN; date +%s > /tmp/since
rsync -a --exclude results loadtest/ <usuario>@<home-server>:~/upsglam-loadtest/
# home server (generador): k6 instalado o Docker (grafana/k6)
cd ~/upsglam-loadtest && export RUN_ID=<RUN> BASE_URL=http://<IP-laptop>:8080
sh monitor/monitor_generator.sh start $RUN_ID
sh run/run_k6.sh load 1; sleep 60; sh run/run_k6.sh load 2; sleep 60; sh run/run_k6.sh stress; sleep 15; sh run/run_k6.sh recovery
sh monitor/monitor_generator.sh stop $RUN_ID
# de vuelta en la laptop
rsync -a <usuario>@<home-server>:~/upsglam-loadtest/results/$RUN/ loadtest/results/$RUN/
sh loadtest/monitor/monitor.sh stop $RUN; sh loadtest/run/collect.sh $RUN $(cat /tmp/since)
python3 loadtest/analysis/analyze.py $RUN
```
Requisitos: la laptop acepta conexiones al 8080 (firewall) y los relojes de ambos equipos están sincronizados (NTP). Las URLs firmadas se reescriben hacia `BASE_URL`, no hace falta cambiar `SUPABASE_PUBLIC_URL`.

**Salidas** en `loadtest/results/<RUN>/`: `report.md` (tablas y análisis automático), `levels.csv`, `resources.csv`, `db_jobs.csv`, `gpu_service.log`, `jobrec_*.log` (un JSON por procesamiento), `summary_*.json` (k6), `mon_*.csv`, `gen_*`, `chart_latency.png`, `chart_throughput.png`, `chart_decomposition.png`, `chart_stress_resources.png`, `environment.json`.

**Sondas de diagnóstico** (capacidad de un componente por separado, para sustentar el cuello de botella): `sh loadtest/probes/probe.sh gpu 16` mide el servicio GPU solo (dentro de la red de Docker) y `sh loadtest/probes/probe.sh storage 16` mide Supabase Storage solo con el patrón de un procesamiento (limpieza: `python3 loadtest/setup/cleanup.py --probe`). Para un experimento A/B de una fase: `PHASES="stress" sh loadtest/run/run_all.sh <RUN_ID>` (con `STRESS_LEVELS`, `P95_LIMIT_MS=1000000` y `MAX_NOT_OK=1` para no abortar).

**Resultados de la campaña local y su análisis:** [docs/pruebas_carga.md](../docs/pruebas_carga.md).

**Después:** `python3 loadtest/setup/cleanup.py` borra los archivos de los usuarios de prueba en Storage (≈ 0,7 MB por procesamiento) y **conserva** las filas de historial y métricas, que son la evidencia.

## 6. Verificaciones automáticas
- Cada resultado descargado se compara con el hash pre-validado de **la imagen de ese usuario** (`result_hash_mismatch` debe ser 0; es un umbral de k6).
- El job devuelto pertenece al usuario, usa el filtro pedido y tiene `launched=true`.
- Los trabajos `DONE` de k6 existen en la base con sus métricas; las métricas guardadas coinciden con la línea de log del servicio GPU (`kernel_ms`, bloque, grid, hilos totales).
- Recuperación: tras el estrés se envían solicitudes válidas y se comparan con el mismo nivel inicial.

## 7. Cómo responde esto a las preguntas del informe
| Pregunta | Evidencia |
|---|---|
| Cómo cambian tiempos, p95, procesamientos/s y errores con la carga | `report.md` (tabla por nivel), `chart_latency.png`, `chart_throughput.png` |
| Qué límite se observó y qué componente lo explica | `resources.csv` / `chart_stress_resources.png` (CPU por contenedor, GPU, conexiones a BD, CPU del generador) y qué condición de fin se cumplió |
| Relación del tiempo GPU con el tiempo total y la cola | tabla «Where the time goes» y `chart_decomposition.png` (cola GPU, GPU, codificación, resto del servidor, cliente) |
| Recuperación y correspondencia usuario–solicitud–resultado | tabla de recuperación; 0 hashes distintos; coincidencia BD ↔ logs |
| Mejora concreta y limitaciones | las del apartado siguiente |

Distinguir límites: la **aplicación** (CPU de `gpu-service`/backend, cola, 429), **Supabase** (CPU de `supabase-storage`, `supabase-db`, conexiones a Postgres) y el **generador** (`gen_host.txt`, `gen_k6.csv`: si su CPU pasa de ~80 % la medición está limitada por él).

## 8. Limitaciones
- Con el generador en la misma laptop, k6 consume CPU del equipo medido; por eso se recomienda el home server (LAN) para la ejecución oficial.
- El modelo es de **usuarios simultáneos con pausa** (sistema cerrado): al saturarse, los usuarios esperan más y generan menos carga; no se mide una tasa de llegada fija.
- Las consultas de estado usan HTTP; la app real puede usar Realtime, con menos tráfico y menor latencia.
- Un nivel de carga de ~30 procesamientos/s de 1920×1080 equivale a ~22 MB/s de subida+descarga: la red de la LAN no es el límite, pero el disco y Storage sí cuentan.
