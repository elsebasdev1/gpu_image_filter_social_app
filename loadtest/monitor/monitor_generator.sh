#!/bin/sh
# Resource sampling on the LOAD GENERATOR (home server or the laptop itself) to tell apart limits of the generator from limits of the system under test.
#   sh loadtest/monitor/monitor_generator.sh start <RUN_ID>  |  stop <RUN_ID>      -> results/<RUN_ID>/gen_host.txt (vmstat -t) and gen_k6.csv (k6 CPU/RAM every 2 s)
cd "$(dirname "$0")/.." || exit 1      # loadtest/
CMD=$1; RUN=${2:-adhoc}; D=results/$RUN; mkdir -p "$D"
case "$CMD" in
start)
  vmstat -n -t 1 > "$D/gen_host.txt" & echo $! > "$D/.gpid_host"
  ( echo "ts,k6_cpu_pct,k6_mem_mb"; while :; do echo "$(date +%s),$(ps -C k6 -o %cpu=,rss= 2>/dev/null | awk '{c+=$1; m+=$2} END{printf "%.1f,%.0f", c, m/1024}')"; sleep 2; done ) > "$D/gen_k6.csv" & echo $! > "$D/.gpid_k6"
  echo "generator monitoring started in $D" ;;
stop)
  for f in "$D"/.gpid_*; do [ -f "$f" ] && kill "$(cat "$f")" 2>/dev/null; rm -f "$f"; done; echo "generator monitoring stopped" ;;
*) echo "usage: monitor_generator.sh start|stop <RUN_ID>"; exit 1 ;;
esac
