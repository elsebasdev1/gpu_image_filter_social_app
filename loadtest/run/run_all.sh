#!/bin/sh
# Full campaign with the generator on THIS machine (same laptop as the server). For a remote generator (home server) see loadtest/README.md.
#   sh loadtest/run/run_all.sh [RUN_ID]
# Order: pre-checks -> environment -> monitoring -> LOAD (run 1) -> cool-down -> LOAD (run 2, repeat) -> cool-down -> STRESS -> RECOVERY -> collect -> analysis
cd "$(dirname "$0")/../.." || exit 1      # raíz del repositorio
[ -f "$HOME/dev/tools/env.sh" ] && . "$HOME/dev/tools/env.sh"   # k6 in PATH (otherwise run_k6.sh falls back to Docker)
export RUN_ID=${1:-$(date +%Y%m%d-%H%M)}
COOL=${COOL_S:-60}
export BASE_URL=${BASE_URL:-http://localhost:8080}
echo "=== campaign $RUN_ID  (generator: ${GENERATOR_LOCATION:-same laptop}) ==="
curl -fs "$BASE_URL/healthz" >/dev/null || { echo "nginx is not answering"; exit 1; }
[ "$(docker ps --filter name=backend --filter health=healthy -q | wc -l)" -ge 2 ] || { echo "fewer than 2 healthy backend replicas"; exit 1; }
curl -fs "$BASE_URL/api/filters" >/dev/null 2>&1 || true
[ -f loadtest/data/goldens.json ] || { echo "run: python3 loadtest/setup/make_data.py first"; exit 1; }
echo "PENDING/RUNNING jobs before: $(docker exec supabase-db psql -U postgres -d postgres -tAc "select count(*) from processing_jobs where status in ('PENDING','RUNNING')")"
mkdir -p loadtest/results/$RUN_ID
sh loadtest/run/environment.sh > /dev/null
SINCE=$(date +%s)
echo $SINCE > loadtest/results/$RUN_ID/start_epoch
sh loadtest/monitor/monitor.sh start $RUN_ID
PHASES=${PHASES:-"load:1 load:2 stress recovery"}      # e.g. PHASES="stress" for an A/B experiment
for ph in $PHASES; do
  phase=${ph%%:*}; tag=${ph#*:}; [ "$tag" = "$ph" ] && tag=""
  sh loadtest/run/run_k6.sh "$phase" "$tag"
  case "$phase" in
    stress)   echo ">> pause 15 s (graceful stop) before the recovery phase"; sleep 15 ;;
    recovery) ;;
    *)        echo ">> cool-down $COOL s"; sleep "$COOL" ;;
  esac
done
sh loadtest/monitor/monitor.sh stop $RUN_ID
sh loadtest/run/collect.sh $RUN_ID $SINCE
${PYTHON:-python3} loadtest/analysis/analyze.py $RUN_ID
echo "=== done: loadtest/results/$RUN_ID (report.md, levels.csv, charts) ==="
