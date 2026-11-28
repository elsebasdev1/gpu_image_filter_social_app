#!/bin/sh
# Records the environment of a run (hardware, software versions, configuration, generator location, network) in results/<RUN_ID>/environment.json
#   RUN_ID=... GENERATOR_LOCATION="home server (LAN, wired)" BASE_URL=http://192.168.1.3:8080 sh loadtest/run/environment.sh
# Run it on the SERVER (the laptop). Network/generator fields come from environment variables.
cd "$(dirname "$0")/../.." || exit 1      # raíz del repositorio
RUN=${RUN_ID:-adhoc}; mkdir -p loadtest/results/$RUN
python3 - "$RUN" <<'PY'
import json, os, re, subprocess, sys
run = sys.argv[1]
def sh(c):
    r = subprocess.run(c, shell=True, capture_output=True, text=True); return (r.stdout or r.stderr).strip()
def env(path):
    d = {}
    if os.path.exists(path):
        for l in open(path):
            if "=" in l and not l.startswith("#"):
                k, v = l.strip().split("=", 1); d[k] = v
    return d
e = env(".env")
def ctr(c, v): return sh(f"docker exec {c} printenv {v} 2>/dev/null")
bk = sh("docker ps --filter name=backend --format '{{.Names}}' | head -1")
cfg = {k: (ctr("gpu-service", k) or e.get(k)) for k in ("TAMANO_COLA", "TIEMPO_MAX_COLA_S", "MAX_DECODIFICACIONES", "MAX_CODIFICACIONES", "MAX_UPLOAD_MB", "MAX_PIXELES", "MAX_LADO")}   # values really in force (inside the containers)
cfg["DB_POOL_MAX_per_replica"] = ctr(bk, "DB_POOL_MAX")
cfg["BACKEND_REPLICAS_running"] = len(sh("docker ps --filter name=backend -q").split())
info = {
  "run_id": run, "date": sh("date -Is"),
  "server": {
    "cpu": sh("lscpu | grep 'Model name' | sed 's/.*: *//'"), "threads": sh("nproc"), "ram": sh("free -h | awk '/Mem/{print $2}'"),
    "os": sh("grep PRETTY_NAME /etc/os-release | cut -d= -f2 | tr -d '\"'") + " / kernel " + sh("uname -r"),
    "gpu": sh("nvidia-smi --query-gpu=name,memory.total,driver_version --format=csv,noheader"),
    "cuda_host": sh("nvcc --version 2>/dev/null | tail -1") or sh("nvidia-smi | grep 'CUDA Version' | sed 's/.*CUDA Version: *\\([0-9.]*\\).*/CUDA \\1/'"),
    "docker": sh("docker --version"), "compose": sh("docker compose version --short"),
    "gpu_service": {"python": sh("docker exec gpu-service python --version"), "pycuda": sh("docker exec gpu-service python -c 'import pycuda;print(pycuda.VERSION_TEXT)'"),
                    "cuda_toolkit_in_image": sh("docker exec gpu-service nvcc --version | tail -1")},
    "backend": {"java": sh("docker exec $(docker ps --filter name=backend -q | head -1) java -version 2>&1 | head -1"), "spring_boot": sh("grep -m1 -A1 'spring-boot-starter-parent' backend/pom.xml | grep version | sed 's/.*<version>\\(.*\\)<.*/\\1/'")},
    "nginx": sh("docker exec nginx nginx -v 2>&1"), "postgres": sh("docker exec supabase-db psql -U postgres -tAc 'select version()' | cut -c1-60"),
    "postgres_max_connections": sh("docker exec supabase-db psql -U postgres -tAc 'show max_connections'"),
    "config": cfg,
  },
  "generator": {
    "location": os.environ.get("GENERATOR_LOCATION", "same laptop as the server (competes for CPU with the system under test)"),
    "base_url": os.environ.get("BASE_URL", "http://localhost:8080"),
    "k6": sh("k6 version 2>/dev/null | head -1"),
    "network_note": os.environ.get("NETWORK_NOTE", "loopback (no physical network)"),
    "rtt_ms": sh("ping -c 5 -q %s 2>/dev/null | tail -1" % (os.environ.get("BASE_URL", "http://localhost:8080").split('//')[1].split(':')[0])),
  },
}
json.dump(info, open(f"loadtest/results/{run}/environment.json", "w"), indent=1, ensure_ascii=False)
print(json.dumps(info, indent=1, ensure_ascii=False))
PY
