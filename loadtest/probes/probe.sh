#!/bin/sh
# Runs a diagnostic probe and reports iterations/s plus the CPU peak of the components while it runs.   sh loadtest/probes/probe.sh gpu|storage <VUS> [DUR]
cd "$(dirname "$0")/.." || exit 1      # loadtest/ (data/ y results/ viven aquí)
KIND=$1; VUS=${2:-16}; DUR=${3:-20s}
[ -f "$HOME/dev/tools/env.sh" ] && . "$HOME/dev/tools/env.sh"
( sleep 6; for i in 1 2 3 4 5 6; do docker stats --no-stream --format '{{.Name}} {{.CPUPerc}}' gpu-service $(docker ps --filter name=storage --format '{{.Names}}') supabase-db interciclo-backend-1 2>/dev/null; sleep 1; done ) > /tmp/probe_cpu.txt &
if [ "$KIND" = gpu ]; then
  OUT=$(docker run --rm --user "$(id -u):$(id -g)" --network upsglam-net -v "$PWD":/work -w /work -e VUS=$VUS -e DUR=$DUR grafana/k6 run --quiet probes/probe_gpu.js 2>&1)
else
  KEY=$(grep -E '^SERVICE_ROLE_KEY=' ../supabase/.env | cut -d= -f2)
  OUT=$(SERVICE_KEY=$KEY VUS=$VUS DUR=$DUR k6 run --quiet probes/probe_storage.js 2>&1)
fi
wait
IT=$(echo "$OUT" | grep -E 'iterations\.+:' | sed 's/.*: *\([0-9]*\) *\([0-9.]*\)\/s.*/\1 iterations, \2 iterations\/s/')
CK=$(echo "$OUT" | grep -E 'checks_(succeeded|failed)' | head -1 | sed 's/ *checks_[a-z]*\.*: *//')
CPU=$(awk '{gsub("%","",$2); if($2>m[$1]) m[$1]=$2} END{for(k in m) printf "%s=%.0f%% ", k, m[k]}' /tmp/probe_cpu.txt)
echo "$KIND vus=$VUS: $IT | checks: $CK | CPU peak: $CPU"
