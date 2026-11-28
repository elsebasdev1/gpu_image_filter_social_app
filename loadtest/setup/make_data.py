#!/usr/bin/env python3
"""Reproducible test data for the k6 plan: 4 deterministic 1920x1080 photos, N authenticated users and pre-validated result hashes.

  python3 loadtest/setup/make_data.py [--users 320] [--base http://localhost:8080] [--force]

Generates (all ignored by git, reproducible from this script):
  data/img_0..3.jpg   deterministic (ImageMagick plasma with a fixed seed)
  data/users.json     N users registered through the real API (email, password, image index)
  data/goldens.json   SHA-256 of the result of each image, computed 3 times on an idle system (must be identical)
"""
import argparse, hashlib, json, os, subprocess, sys, time, urllib.request, urllib.error, uuid
from concurrent.futures import ThreadPoolExecutor

AQUI = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))   # loadtest/
DATA = os.path.join(AQUI, "data")
SC = json.load(open(os.path.join(AQUI, "scenario.json")))
PW = "LoadTest12345!"


def http(base, method, path, tok=None, body=None, ctype=None):
    h = {}
    if tok: h["Authorization"] = "Bearer " + tok
    data = None
    if isinstance(body, bytes): data = body; h["Content-Type"] = ctype
    elif body is not None: data = json.dumps(body).encode(); h["Content-Type"] = "application/json"
    req = urllib.request.Request(path if path.startswith("http") else base + path, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            b = r.read(); return r.status, (json.loads(b) if b and "json" in r.headers.get("Content-Type", "") else b)
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def procesar(base, tok, img):
    b = "----g" + uuid.uuid4().hex
    c = (f'--{b}\r\nContent-Disposition: form-data; name="filter"\r\n\r\n{SC["filter"]}\r\n--{b}\r\nContent-Disposition: form-data; name="params"\r\n\r\n{json.dumps(SC["params"])}\r\n'
         f'--{b}\r\nContent-Disposition: form-data; name="image"; filename="foto.jpg"\r\nContent-Type: image/jpeg\r\n\r\n').encode() + img + f"\r\n--{b}--\r\n".encode()
    s, j = http(base, "POST", "/api/jobs", tok, c, f"multipart/form-data; boundary={b}")
    assert s == 202, (s, j)
    for _ in range(600):
        s, d = http(base, "GET", f"/api/jobs/{j['id']}", tok)
        if d["status"] in ("DONE", "FAILED", "REJECTED"): break
        time.sleep(0.05)
    assert d["status"] == "DONE", d
    return d, http(base, "GET", d["resultUrl"].replace(d["resultUrl"].split("/storage")[0], base + "/supabase"))[1]


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--users", type=int, default=320)
    ap.add_argument("--base", default="http://localhost:8080")
    ap.add_argument("--force", action="store_true")
    a = ap.parse_args()
    os.makedirs(DATA, exist_ok=True)

    print("1/3 images")
    for i, seed in enumerate(SC["image_seeds"]):
        p = os.path.join(DATA, f"img_{i}.jpg")
        if a.force or not os.path.exists(p):
            subprocess.run(["magick", "-seed", str(seed), "-size", SC["resolution"], "plasma:fractal", "-quality", "85", p], check=True)
        print(f"   img_{i}.jpg seed={seed} {os.path.getsize(p)/1000:.0f} KB sha256={hashlib.sha256(open(p,'rb').read()).hexdigest()[:12]}")

    print(f"2/3 users ({a.users})")
    up = os.path.join(DATA, "users.json")
    users = json.load(open(up)) if os.path.exists(up) and not a.force else []
    if len(users) < a.users:
        def crear(i):
            n = uuid.uuid4().hex[:6]
            em = f"lt{i:04d}-{n}@loadtest.local"
            for _ in range(5):
                s, d = http(a.base, "POST", "/api/auth/register", body={"email": em, "password": PW, "username": f"lt{i:04d}{n}"})
                if s == 201: return {"email": em, "password": PW, "img": i % len(SC["image_seeds"])}
                time.sleep(1)
            raise SystemExit(f"cannot create user {i}: {s} {d}")
        with ThreadPoolExecutor(10) as ex: users += list(ex.map(crear, range(len(users), a.users)))
        json.dump(users, open(up, "w"))
    s, d = http(a.base, "POST", "/api/auth/login", body={"email": users[0]["email"], "password": PW})
    assert s == 200, f"login of the first user failed: {s}"
    tok = d["accessToken"]
    print(f"   {len(users)} users, login OK")

    print("3/3 golden hashes (idle system, 3 repetitions per image)")
    gold = {"scenario": SC, "images": []}
    for i, seed in enumerate(SC["image_seeds"]):
        img = open(os.path.join(DATA, f"img_{i}.jpg"), "rb").read()
        hs = []
        for _ in range(3):
            d, res = procesar(a.base, tok, img)
            hs.append(hashlib.sha256(res).hexdigest())
            m = d["metrics"]; assert m["launched"] and m["width"] == 1920 and m["height"] == 1080
        assert len(set(hs)) == 1, f"non-deterministic result for image {i}: {hs}"
        open(os.path.join(DATA, f"golden_{i}.jpg"), "wb").write(res)
        gold["images"].append({"index": i, "seed": seed, "input_sha256": hashlib.sha256(img).hexdigest(), "result_sha256": hs[0], "result_bytes": len(res), "repetitions": 3, "deterministic": True})
        print(f"   image {i}: result {len(res)/1000:.0f} KB sha256={hs[0][:12]} (3/3 identical)")
    json.dump(gold, open(os.path.join(DATA, "goldens.json"), "w"), indent=1)
    print("done. data/ is ready (copy loadtest/ to the load generator machine, data included).")


main()
