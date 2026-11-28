# Load, stress and recovery results - run `improve-6x6`

## Environment
- Server: AMD Ryzen 9 6900HS with Radeon Graphics (16 threads), 30Gi RAM, Arch Linux / kernel 7.3.6-arch1-1
- GPU: NVIDIA GeForce RTX 3060 Laptop GPU, 6144 MiB, 620.73.04; Build cuda_13.5.r13.5/compiler.39125733_0
- Docker Docker version 29.10.1, build c48360f51c / 5.8.0; Python Python 3.12.3, PyCUDA 2026.1; openjdk version "21.0.13.1" 2026-11-17 LTS; Spring Boot 3.5.16; nginx version: nginx/1.27.5
- Configuration: {'TAMANO_COLA': '8', 'TIEMPO_MAX_COLA_S': '120', 'MAX_DECODIFICACIONES': '6', 'MAX_CODIFICACIONES': '6', 'MAX_UPLOAD_MB': '16', 'MAX_PIXELES': '16000000', 'MAX_LADO': '6000', 'DB_POOL_MAX_per_replica': '15', 'BACKEND_REPLICAS_running': 2}
- Load generator: same laptop as the server (competes for CPU with the system under test); k6 `k6 v2.4.0 (commit/dd9395906d, go1.26.11, linux/amd64)`; target http://localhost:8080; network: loopback (no physical network); RTT: rtt min/avg/max/mdev = 0.018/0.032/0.053/0.011 ms

## Scenario
- UPS effect on a 1920x1080 JPEG: filter `ups` {'intensity': 0.8}, 1920x1080, JPEG quality 85 (~300 KB), 4 different images (user groups).
- Per iteration (like the app): POST /api/jobs -> poll GET /api/jobs/{id} (100/150/250 ms, then 0.5 s) -> download the result -> verify SHA-256 against the pre-validated result of that user's image. Think time 1 s. Timeout 60 s.
- **Successful processing** = job DONE + complete download + result identical to the pre-validated one. Only these count for latency and processings/s. Rejections (HTTP 429, controlled) and errors/timeouts are counted separately and never as completed.

## Results per level (full processing; windows exclude the ramp between levels)

| segment | users | window s | started | ok | 429 | errors | timeouts | interrupted by abort | e2e p50 ms | p95 ms | p99 ms | ok/s | errors % | 429 % | HTTP req/s |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stress | 60 | 60 | 1371 | 1371 | 0 | 0 | 0 | 0 | 1876 | 2462 | 2740 | 22.0 | 0.0 | 0.0 | 140.7 |
| stress | 100 | 60 | 1651 | 1651 | 0 | 0 | 0 | 0 | 3031 | 3611 | 3856 | 26.3 | 0.0 | 0.0 | 189.4 |
| stress | 120 | 60 | 1778 | 1778 | 0 | 0 | 0 | 0 | 3495 | 4219 | 4478 | 27.6 | 0.0 | 0.0 | 212.8 |
| stress | 160 | 60 | 1823 | 1819 | 4 | 0 | 0 | 0 | 4668 | 5772 | 6098 | 27.8 | 0.0 | 0.2 | 247.6 |
| stress | 200 | 60 | 1968 | 1964 | 4 | 0 | 0 | 0 | 5492 | 7666 | 8156 | 29.5 | 0.0 | 0.2 | 293.0 |

HTTP-level latency (not the full processing): submit POST p50/p95 and result download p50, per level, are in `levels.csv` (`submit_http_*`, `download_http_p50_ms`); k6's per-step `http_req_duration{step:...}` is in `summary_*.json`.

**Correctness under load:** 0 results differed from the pre-validated hash (must be 0). 

## Stress
- Levels reached: 60, 100, 120, 160, 200 users. Last level: **200** (p95 7666 ms, errors 0.0 %, 429 0.2 %).
- Peak throughput: **29.5 successful processings/s at 200 users**.
- End condition that stopped the test: none: the last configured level was completed.
- Conditions declared before the test (`stress.js`): p95 of the full processing time > 5000 ms, or rejections+errors+timeouts > 10 %, both evaluated 25 s into each level; or the last configured level completed.

## Where the time goes (medians per level, from the metrics stored in PostgreSQL correlated by job id)

| segment | users | e2e (k6) | server total | GPU queue wait | GPU (copies+kernels) | kernel only | encode | rest of server | client extra |
|---|---|---|---|---|---|---|---|---|---|
| stress | 60 | 1876 | 1420 | 5.5 | 5.25 | 0.219 | 15.6 | 1380 | 462 |
| stress | 100 | 3031 | 2418 | 5.2 | 4.82 | 0.223 | 16.2 | 2382 | 491 |
| stress | 120 | 3495 | 2595 | 4.7 | 4.69 | 0.221 | 16.0 | 2568 | 550 |
| stress | 160 | 4668 | 3546 | 6.2 | 5.10 | 0.225 | 17.6 | 3505 | 811 |
| stress | 200 | 5492 | 4100 | 6.3 | 5.12 | 0.225 | 17.6 | 4060 | 1027 |

## Stored metrics vs service logs
- DONE processings in k6 records: 10027; found in the database: 10027; missing: 0.
- GPU metrics stored in PostgreSQL vs the GPU service's own log line for the same job (kernel_ms, block, grid, total threads): 10027/10027 identical.

## Resource evidence (average / peak CPU % per level window; 100 % = one core)

| segment | users | gpu-service | interciclo-backend-1 | interciclo-backend-2 | nginx | realtime-dev.supabase-realtime | supabase-auth | supabase-db | supabase-envoy | supabase-meta | supabase-rest | supabase-storage | supabase-studio | GPU % avg/max | PG conn max | host CPU busy % avg |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| stress | 60 | 128/196 | 23/33 | 22/38 | 8/12 | 0/1 | 2/27 | 26/44 | 11/18 | 3/13 | 1/6 | 52/86 | 2/12 | 8/23 | 76 | 32 |
| stress | 100 | 124/199 | 26/40 | 25/36 | 9/17 | 1/6 | 1/6 | 38/57 | 19/28 | 2/13 | 1/6 | 65/105 | 2/13 | 8/20 | 77 | 40 |
| stress | 120 | 117/194 | 30/46 | 26/39 | 10/17 | 1/6 | 2/23 | 38/58 | 20/28 | 2/14 | 1/5 | 64/96 | 3/15 | 10/20 | 77 | 45 |
| stress | 160 | 129/203 | 35/68 | 39/69 | 12/23 | 0/1 | 1/5 | 45/64 | 25/40 | 3/16 | 1/6 | 64/91 | 4/15 | 11/25 | 77 | 52 |
| stress | 200 | 127/194 | 36/59 | 34/49 | 13/22 | 1/6 | 1/5 | 49/76 | 28/42 | 3/14 | 1/6 | 72/113 | 1/14 | 11/20 | 76 | 53 |

## Load generator and clocks
- Estimated clock offset generator -> server: +6 ms (negligible: same clock or well synchronised).
- The generator host was not monitored (`monitor_generator.sh`); when it is the same laptop as the server, the host CPU in the table above includes k6.

## Files
`levels.csv`, `resources.csv`, `db_jobs.csv`, `gpu_service.log`, `jobrec_*.log` (one JSON line per processing), `summary_*.json` (k6), `mon_*.csv` (resource sampling), `chart_*.png`, `environment.json`.
