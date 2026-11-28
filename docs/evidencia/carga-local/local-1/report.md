# Load, stress and recovery results - run `local-1`

## Environment
- Server: AMD Ryzen 9 6900HS with Radeon Graphics (16 threads), 30Gi RAM, Arch Linux / kernel 7.3.6-arch1-1
- GPU: NVIDIA GeForce RTX 3060 Laptop GPU, 6144 MiB, 620.73.04; Build cuda_13.5.r13.5/compiler.39125733_0
- Docker Docker version 29.10.1, build c48360f51c / 5.8.0; Python Python 3.12.3, PyCUDA 2026.1; openjdk version "21.0.13.1" 2026-11-17 LTS; Spring Boot 3.5.16; nginx version: nginx/1.27.5
- Configuration: {'TAMANO_COLA': '8', 'TIEMPO_MAX_COLA_S': '120', 'MAX_DECODIFICACIONES': '2', 'MAX_CODIFICACIONES': '2', 'MAX_UPLOAD_MB': '16', 'MAX_PIXELES': '16000000', 'MAX_LADO': '6000', 'DB_POOL_MAX_per_replica': '15', 'BACKEND_REPLICAS_running': 2}
- Load generator: same laptop as the server (competes for CPU with the system under test); k6 `k6 v2.4.0 (commit/dd9395906d, go1.26.11, linux/amd64)`; target http://localhost:8080; network: loopback (no physical network); RTT: rtt min/avg/max/mdev = 0.016/0.033/0.046/0.010 ms

## Scenario
- UPS effect on a 1920x1080 JPEG: filter `ups` {'intensity': 0.8}, 1920x1080, JPEG quality 85 (~300 KB), 4 different images (user groups).
- Per iteration (like the app): POST /api/jobs -> poll GET /api/jobs/{id} (100/150/250 ms, then 0.5 s) -> download the result -> verify SHA-256 against the pre-validated result of that user's image. Think time 1 s. Timeout 60 s.
- **Successful processing** = job DONE + complete download + result identical to the pre-validated one. Only these count for latency and processings/s. Rejections (HTTP 429, controlled) and errors/timeouts are counted separately and never as completed.

## Results per level (full processing; windows exclude the ramp between levels)

| segment | users | window s | started | ok | 429 | errors | timeouts | interrupted by abort | e2e p50 ms | p95 ms | p99 ms | ok/s | errors % | 429 % | HTTP req/s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| load1 | warmup | 25 | 110 | 110 | 0 | 0 | 0 | 0 | 138 | 148 | 151 | 4.4 | 0.0 | 0.0 | 13.2 |
| load1 | 10 | 120 | 1053 | 1053 | 0 | 0 | 0 | 0 | 136 | 148 | 297 | 8.8 | 0.0 | 0.0 | 26.5 |
| load1 | 30 | 120 | 2659 | 2659 | 0 | 0 | 0 | 0 | 331 | 660 | 748 | 22.1 | 0.0 | 0.0 | 88.0 |
| load1 | 60 | 120 | 3446 | 3446 | 0 | 0 | 0 | 0 | 1120 | 1723 | 1951 | 28.7 | 0.0 | 0.0 | 151.8 |
| load2 | warmup | 25 | 110 | 110 | 0 | 0 | 0 | 0 | 138 | 148 | 150 | 4.4 | 0.0 | 0.0 | 13.2 |
| load2 | 10 | 120 | 1032 | 1032 | 0 | 0 | 0 | 0 | 138 | 325 | 488 | 8.6 | 0.0 | 0.0 | 26.7 |
| load2 | 30 | 120 | 2501 | 2501 | 0 | 0 | 0 | 0 | 363 | 771 | 1161 | 20.8 | 0.0 | 0.0 | 87.0 |
| load2 | 60 | 120 | 3472 | 3472 | 0 | 0 | 0 | 0 | 1124 | 1836 | 2256 | 28.5 | 0.0 | 0.0 | 152.1 |
| recovery | 10 | 180 | 1564 | 1564 | 0 | 0 | 0 | 0 | 134 | 303 | 393 | 8.7 | 0.0 | 0.0 | 26.8 |
| stress | 20 | 60 | 1032 | 1032 | 0 | 0 | 0 | 0 | 137 | 323 | 357 | 17.2 | 0.0 | 0.0 | 53.9 |
| stress | 40 | 60 | 1470 | 1470 | 0 | 0 | 0 | 0 | 715 | 1230 | 1460 | 24.2 | 0.0 | 0.0 | 113.3 |
| stress | 60 | 60 | 1652 | 1652 | 0 | 0 | 0 | 0 | 1244 | 2425 | 2909 | 26.8 | 0.0 | 0.0 | 147.9 |
| stress | 80 | 60 | 1883 | 1883 | 0 | 0 | 0 | 0 | 1698 | 2755 | 3257 | 30.5 | 0.0 | 0.0 | 179.0 |
| stress | 100 | 60 | 2116 | 2116 | 0 | 0 | 0 | 0 | 1802 | 2688 | 3084 | 34.4 | 0.0 | 0.0 | 213.2 |
| stress | 120 | 60 | 2144 | 2144 | 0 | 0 | 0 | 0 | 2370 | 3681 | 4242 | 34.2 | 0.0 | 0.0 | 235.8 |
| stress | 160 | 7.824 | 50 | 37 | 0 | 13 | 0 | 0 | 3392 | 5748 | 5748 | 4.7 | 26.0 | 0.0 | 51.6 |
| stress | 200 | - | *not reached (the test ended at an earlier level)* | | | | | | | | | | | | |
| stress | 260 | - | *not reached (the test ended at an earlier level)* | | | | | | | | | | | | |
| stress | 320 | - | *not reached (the test ended at an earlier level)* | | | | | | | | | | | | |

HTTP-level latency (not the full processing): submit POST p50/p95 and result download p50, per level, are in `levels.csv` (`submit_http_*`, `download_http_p50_ms`); k6's per-step `http_req_duration{step:...}` is in `summary_*.json`.

**Correctness under load:** 0 results differed from the pre-validated hash (must be 0). 

## Consistency between the two runs of the load scenario

| users | p50 run1 / run2 ms | diff % | p95 run1 / run2 ms | diff % | ok/s run1 / run2 | diff % |
|---|---|---|---|---|---|---|
| warmup | 138 / 138 | +0.0 | 148 / 148 | +0.3 | 4.4 / 4.4 | +0.0 |
| 10 | 136 / 138 | +1.5 | 148 / 325 | +119.9 | 8.8 / 8.6 | -2.3 |
| 30 | 331 / 363 | +9.7 | 660 / 771 | +16.8 | 22.1 / 20.8 | -5.9 |
| 60 | 1120 / 1124 | +0.4 | 1723 / 1836 | +6.6 | 28.7 / 28.5 | -0.7 |

## Stress
- Levels reached: 20, 40, 60, 80, 100, 120, 160 users. Last level: **160** (p95 5748 ms, errors 26.0 %, 429 0.0 %).
- Peak throughput: **34.4 successful processings/s at 100 users**.
- End condition that stopped the test: **e2e_ms{level:160}** crossed its threshold (p95 of the full processing time > limit).
- Conditions declared before the test (`stress.js`): p95 of the full processing time > 5000 ms, or rejections+errors+timeouts > 10 %, both evaluated 25 s into each level; or the last configured level completed.

## Recovery (same level as the initial scenario)

| phase | users | p50 ms | p95 ms | ok/s | errors % | 429 % |
|---|---|---|---|---|---|---|
| load1 | 10 | 136 | 148 | 8.8 | 0.0 | 0.0 |
| load2 | 10 | 138 | 325 | 8.6 | 0.0 | 0.0 |
| recovery | 10 | 134 | 303 | 8.7 | 0.0 | 0.0 |

## Where the time goes (medians per level, from the metrics stored in PostgreSQL correlated by job id)

| segment | users | e2e (k6) | server total | GPU queue wait | GPU (copies+kernels) | kernel only | encode | rest of server | client extra |
|---|---|---|---|---|---|---|---|---|---|
| load1 | 10 | 136 | 75 | 0.2 | 1.86 | 0.177 | 7.0 | 66 | 61 |
| load1 | 30 | 331 | 204 | 0.2 | 2.40 | 0.178 | 9.8 | 188 | 128 |
| load1 | 60 | 1120 | 736 | 0.3 | 3.16 | 0.210 | 11.9 | 719 | 321 |
| load2 | 10 | 138 | 82 | 0.2 | 1.86 | 0.177 | 7.1 | 72 | 58 |
| load2 | 30 | 363 | 265 | 0.2 | 2.65 | 0.178 | 10.3 | 248 | 139 |
| load2 | 60 | 1124 | 736 | 0.3 | 3.16 | 0.206 | 11.7 | 718 | 307 |
| recovery | 10 | 134 | 62 | 0.2 | 1.88 | 0.177 | 7.3 | 52 | 74 |
| stress | 20 | 137 | 69 | 0.2 | 1.87 | 0.177 | 7.2 | 59 | 73 |
| stress | 40 | 715 | 449 | 0.2 | 2.93 | 0.178 | 11.3 | 430 | 194 |
| stress | 60 | 1244 | 822 | 0.3 | 3.25 | 0.210 | 11.9 | 804 | 333 |
| stress | 80 | 1698 | 1071 | 0.3 | 3.28 | 0.211 | 12.2 | 1055 | 414 |
| stress | 100 | 1802 | 1174 | 0.3 | 3.22 | 0.211 | 12.3 | 1155 | 605 |
| stress | 120 | 2370 | 1597 | 0.3 | 3.29 | 0.212 | 12.5 | 1577 | 692 |
| stress | 160 | 3392 | 2797 | 0.2 | 3.20 | 0.178 | 10.5 | 2779 | 509 |

## Stored metrics vs service logs
- DONE processings in k6 records: 29484; found in the database: 29484; missing: 0.
- GPU metrics stored in PostgreSQL vs the GPU service's own log line for the same job (kernel_ms, block, grid, total threads): 29484/29484 identical.

## Resource evidence (average / peak CPU % per level window; 100 % = one core)

| segment | users | gpu-service | interciclo-backend-1 | interciclo-backend-2 | nginx | realtime-dev.supabase-realtime | supabase-auth | supabase-db | supabase-envoy | supabase-meta | supabase-rest | supabase-storage | supabase-studio | GPU % avg/max | PG conn max | host CPU busy % avg |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| load1 | 10 | 28/40 | 5/8 | 5/9 | 2/6 | 0/4 | 1/10 | 10/19 | 4/8 | 2/12 | 1/5 | 32/41 | 2/11 | 3/10 | 61 | 16 |
| load1 | 30 | 78/112 | 14/19 | 14/21 | 6/12 | 0/1 | 1/18 | 24/33 | 12/17 | 3/12 | 1/5 | 62/95 | 2/13 | 8/20 | 76 | 32 |
| load1 | 60 | 106/193 | 22/63 | 21/36 | 9/13 | 1/6 | 1/4 | 33/50 | 17/26 | 2/12 | 1/6 | 73/109 | 3/14 | 10/20 | 76 | 44 |
| load2 | 10 | 29/45 | 4/10 | 5/9 | 2/6 | 0/4 | 1/10 | 10/17 | 4/10 | 2/14 | 1/5 | 24/36 | 3/16 | 3/10 | 64 | 15 |
| load2 | 30 | 79/129 | 13/25 | 14/25 | 6/10 | 0/5 | 1/17 | 24/39 | 12/17 | 3/13 | 1/5 | 53/78 | 2/14 | 7/20 | 77 | 30 |
| load2 | 60 | 109/178 | 22/32 | 22/33 | 9/14 | 0/5 | 1/4 | 34/45 | 16/23 | 2/14 | 1/6 | 72/99 | 2/14 | 10/20 | 77 | 42 |
| recovery | 10 | 28/42 | 4/9 | 4/9 | 2/7 | 0/6 | 1/5 | 11/26 | 4/8 | 2/14 | 1/6 | 26/39 | 2/12 | 3/16 | 76 | 11 |
| stress | 20 | 56/65 | 8/12 | 9/14 | 4/8 | 0/1 | 1/4 | 18/25 | 8/13 | 2/11 | 1/5 | 49/62 | 3/13 | 6/16 | 64 | 17 |
| stress | 40 | 90/149 | 14/24 | 16/30 | 7/11 | 0/5 | 1/6 | 30/73 | 14/19 | 2/13 | 1/5 | 65/106 | 2/11 | 8/20 | 77 | 35 |
| stress | 60 | 103/192 | 19/33 | 20/28 | 8/13 | 0/1 | 1/12 | 31/46 | 16/23 | 2/12 | 1/6 | 67/92 | 2/12 | 9/19 | 77 | 44 |
| stress | 80 | 104/184 | 24/35 | 23/33 | 10/14 | 1/6 | 1/4 | 42/92 | 21/25 | 3/13 | 1/6 | 79/104 | 2/14 | 11/20 | 76 | 48 |
| stress | 100 | 137/187 | 30/38 | 30/44 | 12/15 | 0/1 | 1/6 | 48/99 | 23/27 | 2/14 | 2/6 | 70/104 | 1/15 | 11/20 | 77 | 52 |
| stress | 120 | 142/185 | 30/39 | 32/46 | 12/15 | 1/6 | 2/25 | 48/57 | 25/31 | 3/14 | 1/6 | 79/110 | 1/15 | 12/20 | 77 | 53 |
| stress | 160 | 59/157 | 22/45 | 16/28 | 6/10 | 0/0 | 1/4 | 26/40 | 14/19 | 3/10 | 0/0 | 42/57 | 3/9 | 9/18 | 76 | 61 |

## Load generator and clocks
- Estimated clock offset generator -> server: +5 ms (negligible: same clock or well synchronised).
- The generator host was not monitored (`monitor_generator.sh`); when it is the same laptop as the server, the host CPU in the table above includes k6.

## Files
`levels.csv`, `resources.csv`, `db_jobs.csv`, `gpu_service.log`, `jobrec_*.log` (one JSON line per processing), `summary_*.json` (k6), `mon_*.csv` (resource sampling), `chart_*.png`, `environment.json`.
