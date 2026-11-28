# Load, stress and recovery results - run `improve-storage2`

## Environment
- Server: AMD Ryzen 9 6900HS with Radeon Graphics (16 threads), 30Gi RAM, Arch Linux / kernel 7.3.6-arch1-1
- GPU: NVIDIA GeForce RTX 3060 Laptop GPU, 6144 MiB, 620.73.04; Build cuda_13.5.r13.5/compiler.39125733_0
- Docker Docker version 29.10.1, build c48360f51c / 5.8.0; Python Python 3.12.3, PyCUDA 2026.1; openjdk version "21.0.13.1" 2026-11-17 LTS; Spring Boot 3.5.16; nginx version: nginx/1.27.5
- Configuration: {'TAMANO_COLA': '8', 'TIEMPO_MAX_COLA_S': '120', 'MAX_DECODIFICACIONES': '2', 'MAX_CODIFICACIONES': '2', 'MAX_UPLOAD_MB': '16', 'MAX_PIXELES': '16000000', 'MAX_LADO': '6000', 'DB_POOL_MAX_per_replica': '15', 'BACKEND_REPLICAS_running': 2}
- Load generator: same laptop as the server (competes for CPU with the system under test); k6 `k6 v2.4.0 (commit/dd9395906d, go1.26.11, linux/amd64)`; target http://localhost:8080; network: loopback (no physical network); RTT: rtt min/avg/max/mdev = 0.013/0.032/0.060/0.016 ms

## Scenario
- UPS effect on a 1920x1080 JPEG: filter `ups` {'intensity': 0.8}, 1920x1080, JPEG quality 85 (~300 KB), 4 different images (user groups).
- Per iteration (like the app): POST /api/jobs -> poll GET /api/jobs/{id} (100/150/250 ms, then 0.5 s) -> download the result -> verify SHA-256 against the pre-validated result of that user's image. Think time 1 s. Timeout 60 s.
- **Successful processing** = job DONE + complete download + result identical to the pre-validated one. Only these count for latency and processings/s. Rejections (HTTP 429, controlled) and errors/timeouts are counted separately and never as completed.

## Results per level (full processing; windows exclude the ramp between levels)

| segment | users | window s | started | ok | 429 | errors | timeouts | interrupted by abort | e2e p50 ms | p95 ms | p99 ms | ok/s | errors % | 429 % | HTTP req/s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stress | 60 | 60 | 1741 | 1741 | 0 | 0 | 0 | 0 | 1120 | 1866 | 2349 | 28.2 | 0.0 | 0.0 | 155.0 |
| stress | 100 | 60 | 2078 | 2078 | 0 | 0 | 0 | 0 | 1821 | 3037 | 3462 | 34.2 | 0.0 | 0.0 | 213.4 |
| stress | 120 | 60 | 2008 | 2008 | 0 | 0 | 0 | 0 | 2560 | 4516 | 5004 | 32.0 | 0.0 | 0.0 | 224.6 |
| stress | 160 | 60 | 2186 | 2186 | 0 | 0 | 0 | 0 | 3367 | 4834 | 5232 | 35.0 | 0.0 | 0.0 | 267.2 |

HTTP-level latency (not the full processing): submit POST p50/p95 and result download p50, per level, are in `levels.csv` (`submit_http_*`, `download_http_p50_ms`); k6's per-step `http_req_duration{step:...}` is in `summary_*.json`.

**Correctness under load:** 0 results differed from the pre-validated hash (must be 0). 

## Stress
- Levels reached: 60, 100, 120, 160 users. Last level: **160** (p95 4834 ms, errors 0.0 %, 429 0.0 %).
- Peak throughput: **35.0 successful processings/s at 160 users**.
- End condition that stopped the test: none: the last configured level was completed.
- Conditions declared before the test (`stress.js`): p95 of the full processing time > 5000 ms, or rejections+errors+timeouts > 10 %, both evaluated 25 s into each level; or the last configured level completed.

## Where the time goes (medians per level, from the metrics stored in PostgreSQL correlated by job id)

| segment | users | e2e (k6) | server total | GPU queue wait | GPU (copies+kernels) | kernel only | encode | rest of server | client extra |
|---|---|---|---|---|---|---|---|---|---|
| stress | 60 | 1120 | 726 | 0.3 | 3.22 | 0.210 | 11.7 | 708 | 277 |
| stress | 100 | 1821 | 1239 | 0.3 | 3.20 | 0.210 | 12.1 | 1218 | 534 |
| stress | 120 | 2560 | 1843 | 0.3 | 3.23 | 0.213 | 12.2 | 1824 | 662 |
| stress | 160 | 3367 | 2280 | 0.3 | 3.25 | 0.214 | 13.2 | 2260 | 944 |

## Stored metrics vs service logs
- DONE processings in k6 records: 9383; found in the database: 9383; missing: 0.
- GPU metrics stored in PostgreSQL vs the GPU service's own log line for the same job (kernel_ms, block, grid, total threads): 9383/9383 identical.

## Resource evidence (average / peak CPU % per level window; 100 % = one core)

| segment | users | gpu-service | interciclo-backend-1 | interciclo-backend-2 | nginx | realtime-dev.supabase-realtime | supabase-auth | supabase-db | supabase-envoy | supabase-meta | supabase-rest | supabase-storage-1 | supabase-storage-2 | supabase-studio | GPU % avg/max | PG conn max | host CPU busy % avg |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stress | 60 | 97/170 | 21/39 | 21/35 | 9/15 | 1/5 | 1/4 | 37/49 | 18/22 | 3/12 | 1/5 | 56/82 | 54/77 | 3/14 | 9/20 | 98 | 55 |
| stress | 100 | 126/180 | 29/40 | 32/44 | 12/18 | 0/5 | 1/12 | 47/57 | 25/28 | 3/14 | 1/6 | 61/81 | 67/86 | 2/14 | 11/21 | 97 | 65 |
| stress | 120 | 133/184 | 32/40 | 31/41 | 12/17 | 0/1 | 2/22 | 48/76 | 23/31 | 3/14 | 1/5 | 53/89 | 52/71 | 4/16 | 11/20 | 98 | 64 |
| stress | 160 | 148/186 | 37/52 | 37/52 | 13/17 | 1/6 | 1/5 | 56/104 | 28/35 | 4/14 | 1/6 | 50/77 | 47/83 | 1/14 | 11/20 | 98 | 69 |

## Load generator and clocks
- Estimated clock offset generator -> server: +5 ms (negligible: same clock or well synchronised).
- The generator host was not monitored (`monitor_generator.sh`); when it is the same laptop as the server, the host CPU in the table above includes k6.

## Files
`levels.csv`, `resources.csv`, `db_jobs.csv`, `gpu_service.log`, `jobrec_*.log` (one JSON line per processing), `summary_*.json` (k6), `mon_*.csv` (resource sampling), `chart_*.png`, `environment.json`.
