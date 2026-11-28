# Load, stress and recovery results - run `local-2`

## Environment
- Server: AMD Ryzen 9 6900HS with Radeon Graphics (16 threads), 30Gi RAM, Arch Linux / kernel 7.3.6-arch1-1
- GPU: NVIDIA GeForce RTX 3060 Laptop GPU, 6144 MiB, 620.73.04; Build cuda_13.5.r13.5/compiler.39125733_0
- Docker Docker version 29.10.1, build c48360f51c / 5.8.0; Python Python 3.12.3, PyCUDA 2026.1; openjdk version "21.0.13.1" 2026-11-17 LTS; Spring Boot 3.5.16; nginx version: nginx/1.27.5
- Configuration: {'TAMANO_COLA': '8', 'TIEMPO_MAX_COLA_S': '120', 'MAX_DECODIFICACIONES': '2', 'MAX_CODIFICACIONES': '2', 'MAX_UPLOAD_MB': '16', 'MAX_PIXELES': '16000000', 'MAX_LADO': '6000', 'DB_POOL_MAX_per_replica': '15', 'BACKEND_REPLICAS_running': 2}
- Load generator: same laptop as the server (competes for CPU with the system under test); k6 `k6 v2.4.0 (commit/dd9395906d, go1.26.11, linux/amd64)`; target http://localhost:8080; network: loopback (no physical network); RTT: rtt min/avg/max/mdev = 0.017/0.034/0.063/0.015 ms

## Scenario
- UPS effect on a 1920x1080 JPEG: filter `ups` {'intensity': 0.8}, 1920x1080, JPEG quality 85 (~300 KB), 4 different images (user groups).
- Per iteration (like the app): POST /api/jobs -> poll GET /api/jobs/{id} (100/150/250 ms, then 0.5 s) -> download the result -> verify SHA-256 against the pre-validated result of that user's image. Think time 1 s. Timeout 60 s.
- **Successful processing** = job DONE + complete download + result identical to the pre-validated one. Only these count for latency and processings/s. Rejections (HTTP 429, controlled) and errors/timeouts are counted separately and never as completed.

## Results per level (full processing; windows exclude the ramp between levels)

| segment | users | window s | started | ok | 429 | errors | timeouts | interrupted by abort | e2e p50 ms | p95 ms | p99 ms | ok/s | errors % | 429 % | HTTP req/s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| load1 | warmup | 25 | 102 | 102 | 0 | 0 | 0 | 0 | 140 | 373 | 1275 | 4.1 | 0.0 | 0.0 | 13.7 |
| load1 | 10 | 120 | 1056 | 1056 | 0 | 0 | 0 | 0 | 133 | 145 | 290 | 8.8 | 0.0 | 0.0 | 26.5 |
| load1 | 30 | 120 | 2557 | 2557 | 0 | 0 | 0 | 0 | 344 | 736 | 1057 | 21.3 | 0.0 | 0.0 | 87.2 |
| load1 | 60 | 120 | 3429 | 3429 | 0 | 0 | 0 | 0 | 1129 | 2067 | 2399 | 28.4 | 0.0 | 0.0 | 150.2 |
| load2 | warmup | 25 | 110 | 110 | 0 | 0 | 0 | 0 | 138 | 145 | 152 | 4.4 | 0.0 | 0.0 | 13.2 |
| load2 | 10 | 120 | 1050 | 1050 | 0 | 0 | 0 | 0 | 135 | 235 | 312 | 8.7 | 0.0 | 0.0 | 26.7 |
| load2 | 30 | 120 | 2681 | 2681 | 0 | 0 | 0 | 0 | 322 | 704 | 771 | 22.2 | 0.0 | 0.0 | 86.9 |
| load2 | 60 | 120 | 3612 | 3612 | 0 | 0 | 0 | 0 | 911 | 1715 | 1823 | 30.0 | 0.0 | 0.0 | 154.8 |
| recovery | 10 | 180 | 1575 | 1575 | 0 | 0 | 0 | 0 | 133 | 152 | 300 | 8.8 | 0.0 | 0.0 | 26.6 |
| stress | 20 | 60 | 1046 | 1046 | 0 | 0 | 0 | 0 | 137 | 294 | 306 | 17.4 | 0.0 | 0.0 | 53.4 |
| stress | 40 | 60 | 1474 | 1474 | 0 | 0 | 0 | 0 | 682 | 1277 | 1486 | 24.6 | 0.0 | 0.0 | 112.3 |
| stress | 60 | 60 | 1832 | 1832 | 0 | 0 | 0 | 0 | 867 | 1648 | 1755 | 29.9 | 0.0 | 0.0 | 157.1 |
| stress | 80 | 60 | 1935 | 1935 | 0 | 0 | 0 | 0 | 1735 | 2516 | 2880 | 31.2 | 0.0 | 0.0 | 183.6 |
| stress | 100 | 60 | 1927 | 1927 | 0 | 0 | 0 | 0 | 2163 | 3345 | 4082 | 31.2 | 0.0 | 0.0 | 202.0 |
| stress | 120 | 60 | 1893 | 1893 | 0 | 0 | 0 | 0 | 2713 | 4307 | 5390 | 30.1 | 0.0 | 0.0 | 215.8 |
| stress | 160 | 25.835 | 645 | 638 | 0 | 0 | 0 | 7 | 4424 | 6221 | 6550 | 24.7 | 0.0 | 0.0 | 192.7 |
| stress | 200 | - | *not reached (the test ended at an earlier level)* | | | | | | | | | | | | |
| stress | 260 | - | *not reached (the test ended at an earlier level)* | | | | | | | | | | | | |
| stress | 320 | - | *not reached (the test ended at an earlier level)* | | | | | | | | | | | | |

HTTP-level latency (not the full processing): submit POST p50/p95 and result download p50, per level, are in `levels.csv` (`submit_http_*`, `download_http_p50_ms`); k6's per-step `http_req_duration{step:...}` is in `summary_*.json`.

**Correctness under load:** 0 results differed from the pre-validated hash (must be 0). 

## Consistency between the two runs of the load scenario

| users | p50 run1 / run2 ms | diff % | p95 run1 / run2 ms | diff % | ok/s run1 / run2 | diff % |
|---|---|---|---|---|---|---|
| warmup | 140 / 138 | -1.4 | 373 / 145 | -61.3 | 4.1 / 4.4 | +7.3 |
| 10 | 133 / 135 | +1.5 | 145 / 235 | +62.3 | 8.8 / 8.7 | -1.1 |
| 30 | 344 / 322 | -6.4 | 736 / 704 | -4.3 | 21.3 / 22.2 | +4.2 |
| 60 | 1129 / 911 | -19.3 | 2067 / 1715 | -17.0 | 28.4 / 30.0 | +5.6 |

## Stress
- Levels reached: 20, 40, 60, 80, 100, 120, 160 users. Last level: **160** (p95 6221 ms, errors 0.0 %, 429 0.0 %).
- Peak throughput: **31.2 successful processings/s at 80 users**.
- End condition that stopped the test: **e2e_ms{level:160}** crossed its threshold (p95 of the full processing time > limit).
- Conditions declared before the test (`stress.js`): p95 of the full processing time > 5000 ms, or rejections+errors+timeouts > 10 %, both evaluated 25 s into each level; or the last configured level completed.

## Recovery (same level as the initial scenario)

| phase | users | p50 ms | p95 ms | ok/s | errors % | 429 % |
|---|---|---|---|---|---|---|
| load1 | 10 | 133 | 145 | 8.8 | 0.0 | 0.0 |
| load2 | 10 | 135 | 235 | 8.7 | 0.0 | 0.0 |
| recovery | 10 | 133 | 152 | 8.8 | 0.0 | 0.0 |

## Where the time goes (medians per level, from the metrics stored in PostgreSQL correlated by job id)

| segment | users | e2e (k6) | server total | GPU queue wait | GPU (copies+kernels) | kernel only | encode | rest of server | client extra |
|---|---|---|---|---|---|---|---|---|---|
| load1 | 10 | 133 | 56 | 0.2 | 1.84 | 0.177 | 7.0 | 47 | 78 |
| load1 | 30 | 344 | 231 | 0.2 | 2.52 | 0.178 | 10.3 | 214 | 138 |
| load1 | 60 | 1129 | 743 | 0.3 | 3.15 | 0.207 | 11.9 | 724 | 291 |
| load2 | 10 | 135 | 62 | 0.2 | 1.86 | 0.177 | 7.1 | 52 | 75 |
| load2 | 30 | 322 | 185 | 0.2 | 2.43 | 0.178 | 9.7 | 171 | 121 |
| load2 | 60 | 911 | 660 | 0.3 | 3.14 | 0.207 | 11.9 | 641 | 267 |
| recovery | 10 | 133 | 59 | 0.2 | 1.83 | 0.177 | 7.2 | 49 | 75 |
| stress | 20 | 137 | 69 | 0.2 | 1.86 | 0.177 | 7.1 | 59 | 70 |
| stress | 40 | 682 | 415 | 0.2 | 2.93 | 0.179 | 11.1 | 397 | 182 |
| stress | 60 | 867 | 650 | 0.3 | 3.18 | 0.211 | 11.9 | 631 | 254 |
| stress | 80 | 1735 | 1064 | 0.3 | 3.26 | 0.213 | 12.2 | 1043 | 423 |
| stress | 100 | 2163 | 1481 | 0.3 | 3.31 | 0.210 | 12.4 | 1460 | 591 |
| stress | 120 | 2713 | 1920 | 0.3 | 3.30 | 0.211 | 12.3 | 1905 | 706 |
| stress | 160 | 4424 | 3128 | 0.3 | 3.17 | 0.179 | 12.2 | 3105 | 1030 |

## Stored metrics vs service logs
- DONE processings in k6 records: 29855; found in the database: 29855; missing: 0.
- GPU metrics stored in PostgreSQL vs the GPU service's own log line for the same job (kernel_ms, block, grid, total threads): 29855/29855 identical.

## Resource evidence (average / peak CPU % per level window; 100 % = one core)

| segment | users | gpu-service | interciclo-backend-1 | interciclo-backend-2 | nginx | realtime-dev.supabase-realtime | supabase-auth | supabase-db | supabase-envoy | supabase-meta | supabase-rest | supabase-storage | supabase-studio | GPU % avg/max | PG conn max | host CPU busy % avg |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| load1 | 10 | 28/40 | 4/10 | 4/9 | 3/8 | 0/5 | 1/14 | 11/17 | 5/9 | 2/13 | 1/5 | 28/41 | 2/12 | 3/7 | 62 | 10 |
| load1 | 30 | 77/111 | 14/25 | 13/20 | 6/10 | 0/5 | 1/11 | 25/49 | 11/19 | 3/13 | 1/5 | 59/88 | 3/13 | 7/20 | 76 | 27 |
| load1 | 60 | 107/176 | 21/39 | 21/35 | 8/13 | 0/5 | 1/5 | 35/78 | 17/22 | 3/14 | 1/6 | 75/107 | 3/14 | 10/20 | 76 | 42 |
| load2 | 10 | 29/41 | 4/8 | 5/11 | 2/7 | 0/4 | 1/10 | 11/54 | 5/8 | 2/12 | 1/4 | 25/34 | 3/13 | 3/13 | 61 | 11 |
| load2 | 30 | 83/108 | 12/22 | 13/21 | 6/10 | 0/5 | 1/20 | 24/39 | 11/15 | 2/12 | 1/5 | 56/82 | 2/13 | 7/19 | 76 | 28 |
| load2 | 60 | 121/182 | 22/42 | 21/33 | 9/14 | 0/6 | 1/5 | 35/66 | 17/24 | 2/14 | 1/6 | 75/110 | 2/14 | 10/21 | 77 | 43 |
| recovery | 10 | 28/47 | 4/9 | 4/9 | 2/6 | 0/6 | 1/5 | 11/40 | 5/10 | 2/12 | 1/6 | 27/40 | 2/14 | 3/12 | 76 | 10 |
| stress | 20 | 55/65 | 8/13 | 8/11 | 5/8 | 1/6 | 1/9 | 17/23 | 8/12 | 2/11 | 1/5 | 50/59 | 2/12 | 6/13 | 61 | 17 |
| stress | 40 | 89/132 | 15/22 | 16/24 | 7/11 | 0/1 | 2/15 | 28/42 | 14/18 | 2/13 | 1/5 | 65/96 | 2/12 | 7/20 | 77 | 32 |
| stress | 60 | 110/175 | 21/31 | 22/37 | 9/14 | 0/1 | 1/4 | 36/55 | 18/22 | 2/13 | 1/6 | 80/111 | 2/13 | 10/19 | 77 | 42 |
| stress | 80 | 133/192 | 27/41 | 26/38 | 10/12 | 1/6 | 1/6 | 39/50 | 19/25 | 2/13 | 1/6 | 80/103 | 3/14 | 10/20 | 77 | 48 |
| stress | 100 | 125/183 | 28/42 | 27/34 | 10/17 | 0/4 | 2/14 | 43/73 | 21/28 | 3/14 | 1/7 | 76/106 | 2/16 | 10/19 | 77 | 54 |
| stress | 120 | 132/184 | 31/44 | 31/44 | 12/16 | 0/2 | 1/4 | 44/56 | 22/30 | 2/15 | 2/6 | 75/111 | 2/15 | 10/20 | 77 | 58 |
| stress | 160 | 118/186 | 26/39 | 26/37 | 10/18 | 0/1 | 1/4 | 35/59 | 19/30 | 3/12 | 1/6 | 66/86 | 0/0 | 10/21 | 76 | 56 |

## Load generator and clocks
- Estimated clock offset generator -> server: +5 ms (negligible: same clock or well synchronised).
- The generator host was not monitored (`monitor_generator.sh`); when it is the same laptop as the server, the host CPU in the table above includes k6.

## Files
`levels.csv`, `resources.csv`, `db_jobs.csv`, `gpu_service.log`, `jobrec_*.log` (one JSON line per processing), `summary_*.json` (k6), `mon_*.csv` (resource sampling), `chart_*.png`, `environment.json`.
