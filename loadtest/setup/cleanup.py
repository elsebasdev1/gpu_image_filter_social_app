#!/usr/bin/env python3
"""Frees disk after load tests: removes the FILES of the load-test users (username 'lt*') from Supabase Storage through the Storage API
(it deletes the object row and the file; deleting storage.objects by SQL is forbidden by Storage itself).
It KEEPS processing_jobs and gpu_metrics, which are the evidence used in the report.
  python3 loadtest/setup/cleanup.py [--dry-run] [--probe]      (--probe: remove the objects created by probe_storage.js instead)"""
import json, os, subprocess, sys, urllib.request

ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..", "..")   # raíz del repositorio
KEY = [l.split("=", 1)[1].strip() for l in open(os.path.join(ROOT, "supabase", ".env")) if l.startswith("SERVICE_ROLE_KEY=")][0]
API = os.environ.get("SUPABASE_LOCAL", "http://localhost:8000")


def psql(q):
    return subprocess.run(["docker", "exec", "-i", "supabase-db", "psql", "-U", "postgres", "-d", "postgres", "-tA", "-c", q], capture_output=True, text=True).stdout.strip()


if "--probe" in sys.argv:    # objects created by probe_storage.js
    rows = psql("select bucket_id || '|' || name from storage.objects where name like 'probe/%'").splitlines()
else:
    rows = psql("select bucket_id || '|' || name from storage.objects where (storage.foldername(name))[1] in (select id::text from profiles where username like 'lt%')").splitlines()
by = {}
for r in rows:
    b, n = r.split("|", 1); by.setdefault(b, []).append(n)
print("storage volume now:", subprocess.run(["du", "-sh", os.path.join(ROOT, "supabase/volumes/storage")], capture_output=True, text=True).stdout.split()[0])
print({b: len(v) for b, v in by.items()}, "objects of load-test users")
if "--dry-run" in sys.argv: sys.exit(0)
for b, names in by.items():
    for i in range(0, len(names), 500):
        req = urllib.request.Request(f"{API}/storage/v1/object/{b}", data=json.dumps({"prefixes": names[i:i + 500]}).encode(), method="DELETE",
                                     headers={"apikey": KEY, "Authorization": "Bearer " + KEY, "Content-Type": "application/json"})
        urllib.request.urlopen(req, timeout=120).read()
    print(f"  {b}: {len(names)} deleted")
FILTRO = "name like 'probe/%'" if "--probe" in sys.argv else "(storage.foldername(name))[1] in (select id::text from profiles where username like 'lt%')"
print("objects left (same filter):", psql(f"select count(*) from storage.objects where {FILTRO}"))
print("storage volume now:", subprocess.run(["du", "-sh", os.path.join(ROOT, "supabase/volumes/storage")], capture_output=True, text=True).stdout.split()[0])
print("processing_jobs rows kept:", psql("select count(*) from processing_jobs j join profiles p on p.id = j.user_id where p.username like 'lt%'"))
