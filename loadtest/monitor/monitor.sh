#!/bin/sh
# Resource sampling on the SERVER (the laptop that runs the stack) while a test runs: it is the evidence used to say which component limits the system.
#   sh loadtest/monitor/monitor.sh start <RUN_ID>      (writes loadtest/results/<RUN_ID>/mon_*.csv)
#   sh loadtest/monitor/monitor.sh stop  <RUN_ID>
# Samples every 2 s: CPU/RAM/network per container (docker stats), GPU utilisation/memory/power (nvidia-smi), host CPU and run queue (vmstat),
# PostgreSQL connections, and the accumulated count of requests that nginx has answered.
cd "$(dirname "$0")/.." || exit 1      # loadtest/
CMD=$1; RUN=${2:-adhoc}; D=results/$RUN; mkdir -p "$D"
case "$CMD" in
start)
  echo "ts,container,cpu_pct,mem_mb,net_in_mb,net_out_mb" > "$D/mon_containers.csv"
  ( while :; do T=$(date +%s); docker stats --no-stream --format '{{.Name}},{{.CPUPerc}},{{.MemUsage}},{{.NetIO}}' 2>/dev/null | python3 -c "
import sys,re
t=$T
def mb(x):
    m=re.match(r'([\d.]+)\s*([kKMG]?i?B)',x.strip())
    if not m: return 0
    v=float(m.group(1)); u=m.group(2).lower()
    return v*{'b':1e-6,'kb':1e-3,'kib':1.024e-3,'mb':1,'mib':1.048576,'gb':1e3,'gib':1048.576}.get(u,1)
for l in sys.stdin:
    n,c,mem,net=l.strip().split(',',3)
    used=mem.split('/')[0]; ni,no=net.split('/')
    print('%d,%s,%s,%.1f,%.2f,%.2f'%(t,n,c.rstrip('%'),mb(used),mb(ni),mb(no)))
" >> "$D/mon_containers.csv"; sleep 1; done ) & echo $! > "$D/.pid_containers"
  nvidia-smi --query-gpu=timestamp,utilization.gpu,utilization.memory,memory.used,power.draw,temperature.gpu,clocks.sm --format=csv,nounits -l 1 > "$D/mon_gpu.csv" 2>/dev/null & echo $! > "$D/.pid_gpu"
  vmstat -n -t 1 > "$D/mon_host.txt" & echo $! > "$D/.pid_host"
  ( echo "ts,pg_connections,pg_active"; while :; do echo "$(date +%s),$(docker exec supabase-db psql -U postgres -d postgres -tA -F, -c "select count(*), count(*) filter (where state='active') from pg_stat_activity" 2>/dev/null)"; sleep 2; done ) > "$D/mon_postgres.csv" & echo $! > "$D/.pid_pg"
  echo "monitoring started in $D" ;;
stop)
  for f in "$D"/.pid_*; do [ -f "$f" ] && kill "$(cat "$f")" 2>/dev/null; rm -f "$f"; done
  echo "monitoring stopped" ;;
*) echo "usage: monitor/monitor.sh start|stop <RUN_ID>"; exit 1 ;;
esac
