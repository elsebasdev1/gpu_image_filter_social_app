#!/bin/sh
# Collects SERVER-side evidence of a run (run it on the laptop after the tests): GPU service logs (one line per request with its GPU metrics),
# backend warnings/errors, nginx access log and an export of the history/metrics stored in PostgreSQL for the load-test users.
#   sh loadtest/run/collect.sh <RUN_ID> <since: epoch seconds | ISO time>
cd "$(dirname "$0")/../.." || exit 1      # raíz del repositorio
RUN=${1:?RUN_ID}; SINCE=${2:?since}; D=loadtest/results/$RUN; mkdir -p "$D"
case "$SINCE" in *[!0-9]*) ISO=$SINCE ;; *) ISO=$(date -u -d "@$SINCE" +%Y-%m-%dT%H:%M:%SZ) ;; esac
docker logs --since "$SINCE" gpu-service 2>&1 | grep -E '^\{' > "$D/gpu_service.log"
for c in $(docker ps --filter name=backend --format '{{.Names}}'); do docker logs --since "$SINCE" "$c" 2>&1 | grep -E ' (WARN|ERROR) ' ; done > "$D/backend_warnings.log"
docker logs --since "$SINCE" nginx 2>&1 | gzip > "$D/nginx_access.log.gz"
docker exec -i supabase-db psql -U postgres -d postgres -v ON_ERROR_STOP=1 <<SQL > "$D/db_jobs.csv"
\copy (select j.id as job_id, p.username, j.filter_code as filter, j.status, j.error_code, j.created_at, j.started_at, j.finished_at, m.launched, m.width, m.height, m.block_x, m.block_y, m.grid_x, m.grid_y, m.total_threads, m.kernel_ms, m.h2d_ms, m.d2h_ms, m.aux_ms, m.queue_wait_ms, m.encode_ms, m.gpu_name from processing_jobs j join profiles p on p.id = j.user_id left join gpu_metrics m on m.job_id = j.id where j.created_at >= '$ISO' and p.username like 'lt%' order by j.created_at) to stdout with csv header
SQL
echo "collected in $D: $(wc -l < "$D/db_jobs.csv") DB rows, $(wc -l < "$D/gpu_service.log") GPU log lines, $(wc -l < "$D/backend_warnings.log") backend warnings"
