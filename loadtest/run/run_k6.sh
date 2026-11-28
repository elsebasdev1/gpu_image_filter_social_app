#!/bin/sh
# Runs ONE phase of the plan from the LOAD GENERATOR machine (the laptop itself or the home server).
#   RUN_ID=<id> BASE_URL=http://<server-ip>:8080 sh loadtest/run/run_k6.sh load|stress|recovery [suffix]
# Parameters (environment): LOAD_LEVELS LOAD_HOLD_S  STRESS_LEVELS STRESS_HOLD_S  RECOVERY_VUS RECOVERY_HOLD_S  RAMP_S WARMUP_VUS WARMUP_S  P95_LIMIT_MS MAX_NOT_OK  POLL_S THINK_S
# Uses the k6 binary if present (K6=/path/k6) or, if not, Docker (grafana/k6 with host networking).
cd "$(dirname "$0")/.." || exit 1      # loadtest/
PHASE=${1:?phase: load|stress|recovery}; TAG=${2:-}; RUN=${RUN_ID:?set RUN_ID}
mkdir -p "results/$RUN"
K6=${K6:-k6}
# per-phase parameters (load and stress use different levels/durations)
case "$PHASE" in
  load)     [ -n "$LOAD_LEVELS" ] && LEVELS=$LOAD_LEVELS; [ -n "$LOAD_HOLD_S" ] && HOLD_S=$LOAD_HOLD_S ;;
  stress)   [ -n "$STRESS_LEVELS" ] && LEVELS=$STRESS_LEVELS; [ -n "$STRESS_HOLD_S" ] && HOLD_S=$STRESS_HOLD_S ;;
  recovery) [ -n "$RECOVERY_VUS" ] && BASE_VUS=$RECOVERY_VUS; [ -n "$RECOVERY_HOLD_S" ] && HOLD_S=$RECOVERY_HOLD_S ;;
esac
export LEVELS HOLD_S BASE_VUS
ENVS="BASE_URL LEVELS HOLD_S RAMP_S WARMUP_VUS WARMUP_S P95_LIMIT_MS MAX_NOT_OK BASE_VUS POLL_S THINK_S POLL_TIMEOUT_S"
echo ">> phase=$PHASE run=$RUN base=${BASE_URL:-http://localhost:8080} levels=${LEVELS:-default}"
if command -v "$K6" >/dev/null 2>&1; then
  PHASE=$PHASE RUN_ID=$RUN "$K6" run --quiet --console-output="results/$RUN/jobrec_${PHASE}${TAG}.log" "k6/$PHASE.js" > "results/$RUN/k6_${PHASE}${TAG}.out" 2>&1
else
  EA=""; for v in $ENVS; do eval "val=\${$v:-}"; [ -n "$val" ] && EA="$EA -e $v=$val"; done
  docker run --rm --user "$(id -u):$(id -g)" --network host -v "$PWD":/work -w /work -e PHASE="$PHASE" -e RUN_ID="$RUN" $EA grafana/k6 run --quiet \
    --console-output="results/$RUN/jobrec_${PHASE}${TAG}.log" "k6/$PHASE.js" > "results/$RUN/k6_${PHASE}${TAG}.out" 2>&1
fi
RC=$?
echo ">> k6 finished with exit code $RC (99 = a threshold failed; in the stress test that means an end condition was reached)"
exit 0
