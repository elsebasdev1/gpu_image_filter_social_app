#!/usr/bin/env python3
"""Analysis of a k6 campaign: tables per level, repeat consistency, recovery, time decomposition (queue / GPU / encode / rest),
DB-vs-service-log check, resource evidence for bottlenecks, charts and report.md.
  python3 loadtest/analysis/analyze.py <RUN_ID>
Only successful processings (DONE + complete download + result identical to the pre-validated hash) count for latency and throughput.
Rejections (HTTP 429) and errors/timeouts are counted separately and never as completed processings."""
import csv, glob, gzip, json, os, re, sys, time
from collections import defaultdict
from datetime import datetime

import matplotlib
matplotlib.use("Agg")
import matplotlib.pyplot as plt

RUN = sys.argv[1]
D = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), "results", RUN)   # loadtest/results/<RUN>


def pct(v, p):
    if not v: return None
    v = sorted(v); k = (len(v) - 1) * p; f = int(k); c = min(f + 1, len(v) - 1)
    return v[f] + (v[c] - v[f]) * (k - f)


def med(v): return pct(v, 0.5)
def r1(x): return None if x is None else round(x, 1)
def fmt(x, d=0): return "-" if x is None else (f"{x:.{d}f}")


# ---------------------------------------------------------------------------------------------- 1. k6 records
def parse_log(path):
    start, rows = None, []
    for l in open(path, errors="ignore"):
        m = re.search(r'msg="((?:\\.|[^"\\])*)"', l)
        if not m: continue
        s = json.loads('"' + m.group(1) + '"')
        if s.startswith("JOBREC "): rows.append(json.loads(s[7:]))
        elif s.startswith("RUNSTART "): start = json.loads(s[9:])
    return start, rows


SEG = {}
for f in sorted(glob.glob(os.path.join(D, "jobrec*.log"))):
    name = os.path.basename(f)[:-4].replace("jobrec_", "").replace("jobrec", "run")
    st, rows = parse_log(f)
    if st and rows: SEG[name] = (st, rows)
if not SEG: sys.exit("no jobrec logs found in " + D)

levels_rows, win = [], {}
for name, (st, rows) in SEG.items():
    for t in st["timeline"]:
        if t["label"] == "ramp": continue
        w0, w1 = st["start"] + t["from"] * 1000, st["start"] + t["to"] * 1000
        dur = t["to"] - t["from"]
        win[(name, t["label"])] = (w0 / 1000, w1 / 1000)
        rs = [r for r in rows if r["level"] == t["label"]]
        if not rs and name == "stress":                  # level never reached: the test ended before (end condition met)
            win.pop((name, t["label"]), None)
            levels_rows.append({"segment": name, "level": t["label"], "window_s": 0, "started": 0, "completed_ok": 0, "rejected_429": 0, "interrupted": 0, "errors": 0, "timeouts": 0, "hash_mismatch": 0, "not_reached": True}); continue
        # iterations killed by k6 when it aborts the run are NOT failures of the system: separate them
        for r in rs:
            if r["outcome"] not in ("DONE", "REJECTED_429", "TIMEOUT") and re.search(r"cancel|interrupt|abort|terminated", str(r.get("net_error", "")), re.I): r["outcome"] = "INTERRUPTED"
        ok = [r for r in rs if r["outcome"] == "DONE"]
        last_end = max((r["t1"] for r in rs), default=w1)
        if last_end < w1 - 3000 and name == "stress": dur = max(1.0, (last_end - w0) / 1000)   # level cut short by the end condition: rates over the time it really lasted
        win[(name, t["label"])] = (w0 / 1000, min(w1, max(last_end, w0)) / 1000)
        comp = [r for r in ok if w0 <= r["t1"] < w1]                     # completed inside the window
        n429 = sum(1 for r in rs if r["outcome"] == "REJECTED_429")
        tout = sum(1 for r in rs if r["outcome"] == "TIMEOUT")
        intr = sum(1 for r in rs if r["outcome"] == "INTERRUPTED")
        err = sum(1 for r in rs if r["outcome"] not in ("DONE", "REJECTED_429", "TIMEOUT", "INTERRUPTED"))
        mism = sum(1 for r in rs if r["outcome"] == "HASH_MISMATCH")
        e = [r["e2e_ms"] for r in ok]
        a = [r["accept_to_done_ms"] for r in ok]
        reqs = sum(1 + r["polls"] + (1 if r["download_ms"] is not None else 0) for r in rs)
        levels_rows.append({
            "segment": name, "level": t["label"], "window_s": dur, "started": len(rs), "completed_ok": len(ok), "rejected_429": n429, "interrupted": intr, "errors": err, "timeouts": tout,
            "hash_mismatch": mism, "ok_pct": r1(100 * len(ok) / len(rs)) if rs else None, "reject_pct": r1(100 * n429 / len(rs)) if rs else None,
            "error_pct": r1(100 * (err + tout) / max(1, len(rs) - intr)) if rs else None,
            "e2e_p50_ms": r1(med(e)), "e2e_p95_ms": r1(pct(e, .95)), "e2e_p99_ms": r1(pct(e, .99)), "e2e_max_ms": max(e) if e else None,
            "accept_to_done_p50_ms": r1(med(a)), "accept_to_done_p95_ms": r1(pct(a, .95)),
            "submit_http_p50_ms": r1(med([r["submit_ms"] for r in rs if r["submit_ms"] is not None])), "submit_http_p95_ms": r1(pct([r["submit_ms"] for r in rs if r["submit_ms"] is not None], .95)),
            "download_http_p50_ms": r1(med([r["download_ms"] for r in ok])), "polls_per_job_mean": r1(sum(r["polls"] for r in ok) / len(ok)) if ok else None,
            "ok_per_second": r1(len(comp) / dur), "http_requests_per_second": r1(reqs / dur),
        })
cols = []
for r in levels_rows:
    for k in r:
        if k not in cols: cols.append(k)
for r in levels_rows:
    for k in cols: r.setdefault(k, None)
with open(os.path.join(D, "levels.csv"), "w", newline="") as fh:
    w = csv.DictWriter(fh, cols); w.writeheader(); w.writerows(levels_rows)

# ---------------------------------------------------------------------------------------------- 2. DB + service log
db, dbn = {}, 0
p = os.path.join(D, "db_jobs.csv")
if os.path.exists(p):
    for r in csv.DictReader(open(p)): db[r["job_id"]] = r
glog = {}
p = os.path.join(D, "gpu_service.log")
if os.path.exists(p):
    for l in open(p, errors="ignore"):
        try: d = json.loads(l)
        except Exception: continue
        if d.get("evento") == "finished": glog[d["job_id"]] = d["metrics"]


def fl(x):
    try: return float(x)
    except Exception: return None


def parse_ts(s):
    return datetime.fromisoformat(s.replace("Z", "+00:00")).timestamp() if s else None


decomp = defaultdict(lambda: defaultdict(list))
match = {"compared": 0, "same": 0, "diff": []}
done_ids, missing = set(), 0
for name, (st, rows) in SEG.items():
    for r in rows:
        if r["outcome"] != "DONE": continue
        d = db.get(r["job"])
        done_ids.add(r["job"])
        if not d: missing += 1; continue
        key = (name, r["level"])
        qw, kn, h2d, d2h, aux, enc = (fl(d[k]) for k in ("queue_wait_ms", "kernel_ms", "h2d_ms", "d2h_ms", "aux_ms", "encode_ms"))
        c, f = parse_ts(d["created_at"]), parse_ts(d["finished_at"])
        if None in (qw, kn, c, f): continue
        gpu = kn + (h2d or 0) + (d2h or 0) + (aux or 0)
        srv = (f - c) * 1000
        decomp[key]["queue_wait"].append(qw); decomp[key]["gpu"].append(gpu); decomp[key]["kernel"].append(kn); decomp[key]["encode"].append(enc or 0)
        decomp[key]["server_total"].append(srv); decomp[key]["rest_server"].append(max(0, srv - qw - gpu - (enc or 0))); decomp[key]["client_extra"].append(max(0, r["e2e_ms"] - srv))
        g = glog.get(r["job"])
        if g:
            match["compared"] += 1
            if abs((fl(g["kernel_ms"]) or -1) - kn) < 1e-3 and int(g["total_threads"]) == int(d["total_threads"]) and int(g["grid_x"]) == int(d["grid_x"]) and int(g["block_x"]) == int(d["block_x"]): match["same"] += 1
            else: match["diff"].append(r["job"])

# clock offset between the load generator and the server (matters when they are different machines): DB created_at - k6 t0 should be a few ms
offs = []
for name, (st, rows) in SEG.items():
    for r in rows:
        d = db.get(r["job"]) if r.get("job") else None
        if d and d.get("created_at"): offs.append(parse_ts(d["created_at"]) * 1000 - r["t0"])
clock_offset_ms = med(offs) if offs else 0.0
SHIFT = clock_offset_ms / 1000 if abs(clock_offset_ms) > 500 else 0.0     # tolerate normal latency; correct only a real clock skew

# ---------------------------------------------------------------------------------------------- 3. resources per window
def load_mon():
    cont = defaultdict(list)
    p = os.path.join(D, "mon_containers.csv")
    if os.path.exists(p):
        for r in csv.DictReader(open(p)):
            try: cont[r["container"]].append((int(r["ts"]), float(r["cpu_pct"]), float(r["mem_mb"])))
            except Exception: pass
    gpu = []
    p = os.path.join(D, "mon_gpu.csv")
    if os.path.exists(p):
        for l in list(open(p))[1:]:
            x = [c.strip() for c in l.split(",")]
            try: gpu.append((datetime.strptime(x[0], "%Y/%m/%d %H:%M:%S.%f").timestamp(), float(x[1]), float(x[3]), float(x[4])))
            except Exception: pass
    pg = []
    p = os.path.join(D, "mon_postgres.csv")
    if os.path.exists(p):
        for l in list(open(p))[1:]:
            x = l.strip().split(",")
            try: pg.append((int(x[0]), int(x[1]), int(x[2])))
            except Exception: pass
    host = []
    p = os.path.join(D, "mon_host.txt")
    if os.path.exists(p):
        for l in open(p):
            x = l.split()
            if len(x) >= 19 and re.match(r"\d{4}-\d{2}-\d{2}", x[-2]):
                try: host.append((datetime.strptime(x[-2] + " " + x[-1], "%Y-%m-%d %H:%M:%S").timestamp(), 100 - float(x[14])))
                except Exception: pass
    return cont, gpu, pg, host


cont, gpu, pg, host = load_mon()
genhost, genk6 = [], []
p = os.path.join(D, "gen_host.txt")
if os.path.exists(p):
    for l in open(p):
        x = l.split()
        if len(x) >= 19 and re.match(r"\d{4}-\d{2}-\d{2}", x[-2]):
            try: genhost.append((datetime.strptime(x[-2] + " " + x[-1], "%Y-%m-%d %H:%M:%S").timestamp(), 100 - float(x[14])))
            except Exception: pass
p = os.path.join(D, "gen_k6.csv")
if os.path.exists(p):
    for l in list(open(p))[1:]:
        x = l.strip().split(",")
        try: genk6.append((int(x[0]), float(x[1])))
        except Exception: pass
res_rows = []
for (name, label), (a, b) in sorted(win.items(), key=lambda kv: (kv[0][0], int(kv[0][1]) if kv[0][1].isdigit() else -1)):
    a, b = a + SHIFT, b + SHIFT            # k6 timestamps -> server clock
    row = {"segment": name, "level": label}
    tot = defaultdict(list)
    for c, s in cont.items():
        v = [x[1] for x in s if a <= x[0] < b]
        if v: row[f"cpu_avg_{c}"] = r1(sum(v) / len(v)); row[f"cpu_max_{c}"] = r1(max(v))
    be = [sum(x[1] for x in s if t0 <= x[0] < t0 + 2) for t0 in range(int(a), int(b), 2) for c, s in cont.items() if "backend" in c]
    gv = [x[1] for x in gpu if a <= x[0] < b]
    pv = [x[1] for x in pg if a <= x[0] < b]
    hv = [x[1] for x in host if a <= x[0] < b]
    gh = [x[1] for x in genhost if a <= x[0] < b]
    gk = [x[1] for x in genk6 if a <= x[0] < b]
    row.update({"generator_cpu_busy_avg": r1(sum(gh) / len(gh)) if gh else None, "generator_cpu_busy_max": r1(max(gh)) if gh else None, "k6_cpu_max": r1(max(gk)) if gk else None})
    row.update({"gpu_util_avg": r1(sum(gv) / len(gv)) if gv else None, "gpu_util_max": max(gv) if gv else None, "pg_conn_avg": r1(sum(pv) / len(pv)) if pv else None, "pg_conn_max": max(pv) if pv else None,
                "host_cpu_busy_avg": r1(sum(hv) / len(hv)) if hv else None, "host_cpu_busy_max": r1(max(hv)) if hv else None})
    res_rows.append(row)
if res_rows:
    allc = sorted({k for r in res_rows for k in r})
    with open(os.path.join(D, "resources.csv"), "w", newline="") as fh:
        w = csv.DictWriter(fh, allc); w.writeheader(); w.writerows(res_rows)

# ---------------------------------------------------------------------------------------------- 4. charts
def lv(name, key):
    return [(int(r["level"]), r[key]) for r in levels_rows if r["segment"] == name and r["level"].isdigit() and r[key] is not None]


NOM = {"load1": "carga 1", "load2": "carga 2", "stress": "estrés", "recovery": "recuperación"}   # nombres en las gráficas
segs = [n for n in SEG if n != "recovery"]
plt.figure(figsize=(9, 4.5))
for n in segs:
    for key, ls in (("e2e_p50_ms", "-"), ("e2e_p95_ms", "--")):
        d = sorted(lv(n, key))
        if d: plt.plot([x for x, _ in d], [y for _, y in d], ls, marker="o", label=f"{NOM.get(n, n)} {key[4:7]}")
plt.xlabel("usuarios simultáneos"); plt.ylabel("tiempo del procesamiento completo (ms, escala log)"); plt.yscale("log"); plt.grid(alpha=.3); plt.legend(); plt.title("Tiempo del procesamiento completo (envío → resultado verificado)")
plt.tight_layout(); plt.savefig(os.path.join(D, "chart_latency.png"), dpi=130); plt.close()

fig, ax = plt.subplots(figsize=(9, 4.5)); ax2 = ax.twinx()
for n in SEG:
    d = sorted(lv(n, "ok_per_second"))
    if d: ax.plot([x for x, _ in d], [y for _, y in d], marker="o", label=f"{NOM.get(n, n)} proc./s")
    e = sorted(lv(n, "error_pct")); rj = sorted(lv(n, "reject_pct"))
    if e and n == "stress": ax2.plot([x for x, _ in e], [y for _, y in e], "k:", marker="x", label="errores %")
    if rj and n == "stress": ax2.plot([x for x, _ in rj], [y for _, y in rj], "r:", marker="s", label="rechazos 429 %")
ax.set_xlabel("usuarios simultáneos"); ax.set_ylabel("procesamientos exitosos por segundo"); ax2.set_ylabel("%"); ax.grid(alpha=.3)
h1, l1 = ax.get_legend_handles_labels(); h2, l2 = ax2.get_legend_handles_labels(); ax.legend(h1 + h2, l1 + l2, loc="best"); plt.title("Procesamientos por segundo, errores y rechazos")
plt.tight_layout(); plt.savefig(os.path.join(D, "chart_throughput.png"), dpi=130); plt.close()

keys = [k for k in sorted(decomp, key=lambda k: (k[0], int(k[1]) if k[1].isdigit() else -1)) if k[1].isdigit()]
if keys:
    plt.figure(figsize=(max(8, len(keys) * .6), 4.8))
    parts = [("queue_wait", "espera en la cola de la GPU"), ("gpu", "GPU (copias + kernels)"), ("encode", "codificar el resultado"), ("rest_server", "resto del servidor (decodificar, Storage, BD)"), ("client_extra", "cliente (sondeo y descarga)")]
    bottom = [0] * len(keys)
    for k, lab in parts:
        vals = [med(decomp[x][k]) or 0 for x in keys]
        plt.bar(range(len(keys)), vals, bottom=bottom, label=lab); bottom = [a + b for a, b in zip(bottom, vals)]
    plt.xticks(range(len(keys)), [f"{NOM.get(n, n)}\n{l}" for n, l in keys], fontsize=7); plt.ylabel("mediana del tiempo por procesamiento (ms)"); plt.legend(fontsize=7); plt.title("Dónde se va el tiempo (medianas; métricas de la BD + k6)")
    plt.tight_layout(); plt.savefig(os.path.join(D, "chart_decomposition.png"), dpi=130); plt.close()

if "stress" in SEG and cont:
    st, rows = SEG["stress"]; t0 = st["start"] / 1000
    fig, ax = plt.subplots(2, 1, figsize=(10, 6.5), sharex=True)
    for c in ("gpu-service", "supabase-storage", "supabase-db", "nginx"):
        s = cont.get(c, [])
        if s: ax[0].plot([x[0] - t0 for x in s], [x[1] for x in s], label=c)
    bs = defaultdict(float)
    for c, s in cont.items():
        if "backend" in c:
            for x in s: bs[x[0]] += x[1]
    if bs: ax[0].plot([k - t0 for k in sorted(bs)], [bs[k] for k in sorted(bs)], label="backend (suma de réplicas)")
    ax[0].set_ylabel("CPU % (100 = 1 núcleo)"); ax[0].legend(fontsize=7, ncol=3); ax[0].grid(alpha=.3)
    if gpu: ax[1].plot([x[0] - t0 for x in gpu], [x[1] for x in gpu], "g", label="utilización de la GPU %")
    ax[1].set_ylabel("GPU %"); ax[1].set_xlabel("segundos desde el inicio de la prueba de estrés"); ax[1].grid(alpha=.3)
    reached = {r["level"] for r in levels_rows if r["segment"] == "stress" and not r.get("not_reached")}
    end_s = (max(r["t1"] for r in SEG["stress"][1]) - st["start"]) / 1000
    for t in st["timeline"]:
        if t["label"].isdigit() and t["label"] in reached:                # only levels that really ran
            for a_ in ax: a_.axvspan(t["from"], min(t["to"], end_s), alpha=.06, color="C0" if int(t["label"]) % 80 else "C1")
            ax[1].text((t["from"] + min(t["to"], end_s)) / 2, 1, t["label"], ha="center", fontsize=7)
    for a_ in ax: a_.axvline(end_s, color="r", ls="--", lw=1)
    ax[0].text(end_s, ax[0].get_ylim()[1] * .95, " fin del estrés", color="r", fontsize=7, va="top")
    ax[1].set_xlim(-5, end_s + 20)
    ax[1].legend(fontsize=7); ax[0].set_title("Recursos durante el estrés (bandas = niveles de usuarios simultáneos)")
    plt.tight_layout(); plt.savefig(os.path.join(D, "chart_stress_resources.png"), dpi=130); plt.close()

# ---------------------------------------------------------------------------------------------- 5. report.md
env = json.load(open(os.path.join(D, "environment.json"))) if os.path.exists(os.path.join(D, "environment.json")) else {}
L = []
L.append(f"# Load, stress and recovery results - run `{RUN}`\n")
if env:
    s, g = env["server"], env["generator"]
    L += ["## Environment", f"- Server: {s['cpu']} ({s['threads']} threads), {s['ram']} RAM, {s['os']}", f"- GPU: {s['gpu']}; {s['cuda_host']}", f"- Docker {s['docker']} / {s['compose']}; Python {s['gpu_service']['python']}, PyCUDA {s['gpu_service']['pycuda']}; {s['backend']['java']}; Spring Boot {s['backend']['spring_boot']}; {s['nginx']}",
          f"- Configuration: {s['config']}", f"- Load generator: {g['location']}; k6 `{g['k6']}`; target {g['base_url']}; network: {g['network_note']}; RTT: {g['rtt_ms']}", ""]
sc = next(iter(SEG.values()))[0]
L += ["## Scenario", f"- {sc['scenario']['name']}: filter `{sc['scenario']['filter']}` {sc['scenario']['params']}, {sc['scenario']['resolution']}, {sc['scenario']['format']}, 4 different images (user groups).",
      f"- Per iteration (like the app): POST /api/jobs -> poll GET /api/jobs/{{id}} (100/150/250 ms, then {sc['poll_s']} s) -> download the result -> verify SHA-256 against the pre-validated result of that user's image. Think time {sc['think_s']} s. Timeout {sc['poll_timeout_s']} s.",
      "- **Successful processing** = job DONE + complete download + result identical to the pre-validated one. Only these count for latency and processings/s. Rejections (HTTP 429, controlled) and errors/timeouts are counted separately and never as completed.", ""]
L += ["## Results per level (full processing; windows exclude the ramp between levels)", "",
      "| segment | users | window s | started | ok | 429 | errors | timeouts | interrupted by abort | e2e p50 ms | p95 ms | p99 ms | ok/s | errors % | 429 % | HTTP req/s |", "|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
for r in levels_rows:
    if r.get("not_reached"):
        L.append(f"| {r['segment']} | {r['level']} | - | *not reached (the test ended at an earlier level)* | | | | | | | | | | | | |"); continue
    L.append(f"| {r['segment']} | {r['level']} | {r['window_s']} | {r['started']} | {r['completed_ok']} | {r['rejected_429']} | {r['errors']} | {r['timeouts']} | {r['interrupted']} | {fmt(r['e2e_p50_ms'])} | {fmt(r['e2e_p95_ms'])} | {fmt(r['e2e_p99_ms'])} | {fmt(r['ok_per_second'], 1)} | {fmt(r['error_pct'], 1)} | {fmt(r['reject_pct'], 1)} | {fmt(r['http_requests_per_second'], 1)} |")
L += ["", "HTTP-level latency (not the full processing): submit POST p50/p95 and result download p50, per level, are in `levels.csv` (`submit_http_*`, `download_http_p50_ms`); k6's per-step `http_req_duration{step:...}` is in `summary_*.json`.", ""]
tot_mis = sum(r["hash_mismatch"] for r in levels_rows)
L += [f"**Correctness under load:** {tot_mis} results differed from the pre-validated hash (must be 0). ", ""]

# repeat consistency
if "load1" in SEG and "load2" in SEG:
    L += ["## Consistency between the two runs of the load scenario", "", "| users | p50 run1 / run2 ms | diff % | p95 run1 / run2 ms | diff % | ok/s run1 / run2 | diff % |", "|---|---|---|---|---|---|---|"]
    A = {r["level"]: r for r in levels_rows if r["segment"] == "load1"}; B = {r["level"]: r for r in levels_rows if r["segment"] == "load2"}
    for k in A:
        if k in B and A[k]["e2e_p50_ms"] and B[k]["e2e_p50_ms"]:
            d = lambda x, y: 100 * (y - x) / x if x else 0
            L.append(f"| {k} | {fmt(A[k]['e2e_p50_ms'])} / {fmt(B[k]['e2e_p50_ms'])} | {d(A[k]['e2e_p50_ms'], B[k]['e2e_p50_ms']):+.1f} | {fmt(A[k]['e2e_p95_ms'])} / {fmt(B[k]['e2e_p95_ms'])} | {d(A[k]['e2e_p95_ms'], B[k]['e2e_p95_ms']):+.1f} | {fmt(A[k]['ok_per_second'], 1)} / {fmt(B[k]['ok_per_second'], 1)} | {d(A[k]['ok_per_second'], B[k]['ok_per_second']):+.1f} |")
    L.append("")
# stress
if "stress" in SEG:
    S = [r for r in levels_rows if r["segment"] == "stress" and not r.get("not_reached")]
    last = S[-1]
    fired = "none: the last configured level was completed"
    try:
        out = open(os.path.join(D, "k6_stress.out"), errors="ignore").read()
        mm = re.search(r"thresholds on metrics '([^']+)' were crossed", out)
        if mm: fired = "**" + mm.group(1) + "** crossed its threshold (" + ("p95 of the full processing time > limit" if "e2e_ms" in mm.group(1) else "rejections+errors+timeouts > limit" if "job_not_ok" in mm.group(1) else "see k6_stress.out") + ")"
    except Exception: pass
    ok_s = [(int(r["level"]), r["ok_per_second"]) for r in S if r["ok_per_second"] is not None]
    peak = max(ok_s, key=lambda x: x[1]) if ok_s else None
    L += ["## Stress", f"- Levels reached: {', '.join(r['level'] for r in S)} users. Last level: **{last['level']}** (p95 {fmt(last['e2e_p95_ms'])} ms, errors {fmt(last['error_pct'], 1)} %, 429 {fmt(last['reject_pct'], 1)} %).",
          f"- Peak throughput: **{peak[1]} successful processings/s at {peak[0]} users**." if peak else "", f"- End condition that stopped the test: {fired}.", "- Conditions declared before the test (`k6/stress.js`): p95 of the full processing time > 5000 ms, or rejections+errors+timeouts > 10 %, both evaluated 25 s into each level; or the last configured level completed.", ""]
# recovery
if "recovery" in SEG:
    R = [r for r in levels_rows if r["segment"] == "recovery"][0]
    base = [r for r in levels_rows if r["segment"] in ("load1", "load2") and r["level"] == R["level"]]
    L += ["## Recovery (same level as the initial scenario)", "", "| phase | users | p50 ms | p95 ms | ok/s | errors % | 429 % |", "|---|---|---|---|---|---|---|"]
    for r in base + [R]:
        L.append(f"| {r['segment']} | {r['level']} | {fmt(r['e2e_p50_ms'])} | {fmt(r['e2e_p95_ms'])} | {fmt(r['ok_per_second'], 1)} | {fmt(r['error_pct'], 1)} | {fmt(r['reject_pct'], 1)} |")
    L.append("")
# decomposition
if decomp:
    L += ["## Where the time goes (medians per level, from the metrics stored in PostgreSQL correlated by job id)", "", "| segment | users | e2e (k6) | server total | GPU queue wait | GPU (copies+kernels) | kernel only | encode | rest of server | client extra |", "|---|---|---|---|---|---|---|---|---|---|"]
    for k in sorted(decomp, key=lambda k: (k[0], int(k[1]) if k[1].isdigit() else -1)):
        if not k[1].isdigit(): continue
        e = [r["e2e_ms"] for r in SEG[k[0]][1] if r["level"] == k[1] and r["outcome"] == "DONE"]
        d = decomp[k]
        L.append(f"| {k[0]} | {k[1]} | {fmt(med(e))} | {fmt(med(d['server_total']))} | {fmt(med(d['queue_wait']), 1)} | {fmt(med(d['gpu']), 2)} | {fmt(med(d['kernel']), 3)} | {fmt(med(d['encode']), 1)} | {fmt(med(d['rest_server']))} | {fmt(med(d['client_extra']))} |")
    L.append("")
if db:
    L += ["## Stored metrics vs service logs", f"- DONE processings in k6 records: {len(done_ids)}; found in the database: {len(done_ids) - missing}; missing: {missing}.",
          f"- GPU metrics stored in PostgreSQL vs the GPU service's own log line for the same job (kernel_ms, block, grid, total threads): {match['same']}/{match['compared']} identical." + (f" Differences: {match['diff'][:5]}" if match["diff"] else ""), ""]
if res_rows:
    names = sorted({k[8:] for r in res_rows for k in r if k.startswith("cpu_avg_")})
    L += ["## Resource evidence (average / peak CPU % per level window; 100 % = one core)", "", "| segment | users | " + " | ".join(names) + " | GPU % avg/max | PG conn max | host CPU busy % avg |", "|---|---|" + "---|" * (len(names) + 3)]
    for r in res_rows:
        if not r["level"].isdigit(): continue
        L.append(f"| {r['segment']} | {r['level']} | " + " | ".join(f"{fmt(r.get('cpu_avg_' + n))}/{fmt(r.get('cpu_max_' + n))}" for n in names) + f" | {fmt(r.get('gpu_util_avg'))}/{fmt(r.get('gpu_util_max'))} | {fmt(r.get('pg_conn_max'))} | {fmt(r.get('host_cpu_busy_avg'))} |")
    L.append("")
gmax = max([r.get("generator_cpu_busy_max") or 0 for r in res_rows] + [0])
L += ["## Load generator and clocks", f"- Estimated clock offset generator -> server: {clock_offset_ms:+.0f} ms" + (f" (corrected in the resource windows)" if SHIFT else " (negligible: same clock or well synchronised)") + ".",
      (f"- Generator CPU busy peak: {gmax:.0f} % (host) - " + ("**above 80 %: the generator may be limiting the measurement**" if gmax > 80 else "well below saturation, so the generator is not the limit.")) if genhost else "- The generator host was not monitored (`monitor_generator.sh`); when it is the same laptop as the server, the host CPU in the table above includes k6.", ""]
L += ["## Files", "`levels.csv`, `resources.csv`, `db_jobs.csv`, `gpu_service.log`, `jobrec_*.log` (one JSON line per processing), `summary_*.json` (k6), `mon_*.csv` (resource sampling), `chart_*.png`, `environment.json`."]
open(os.path.join(D, "report.md"), "w").write("\n".join(L) + "\n")
print("\n".join(L[: min(len(L), 80)]))
print(f"\nwritten: {D}/report.md, levels.csv, resources.csv, chart_*.png")
