#!/usr/bin/env python3
"""Populates the running stack with demo data so the app has something to show from day one:
3 demo users, one processed-and-published photo per filter, likes and comments. Uses the real API (real GPU processing).
Needs ImageMagick (`magick`) and the stack up.      python3 scripts/seed_demo.py [URL_API]
Demo credentials (password for all): Demo12345!   users: demo_ana, demo_beto, demo_carla   (re-running reuses them and adds more posts)"""
import json, subprocess, sys, time, urllib.request, urllib.error, uuid

API = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
PW = "Demo12345!"


def call(method, path, tok=None, body=None, ctype=None):
    h = {}
    if tok: h["Authorization"] = "Bearer " + tok
    data = None
    if isinstance(body, bytes): data = body; h["Content-Type"] = ctype
    elif body is not None: data = json.dumps(body).encode(); h["Content-Type"] = "application/json"
    try:
        with urllib.request.urlopen(urllib.request.Request(API + path, data=data, method=method, headers=h), timeout=60) as r:
            b = r.read(); return r.status, (json.loads(b) if b and "json" in r.headers.get("Content-Type", "") else b)
    except urllib.error.HTTPError as e:
        b = e.read()
        try: return e.code, json.loads(b)
        except Exception: return e.code, b


def user(name):
    email = f"{name}@demo.local"
    s, d = call("POST", "/api/auth/register", body={"email": email, "password": PW, "username": name, "displayName": name.replace("demo_", "").capitalize()})
    if s != 201: s, d = call("POST", "/api/auth/login", body={"email": email, "password": PW})
    assert s in (200, 201), (s, d)
    return d["accessToken"]


def photo(seed, w=1280, h=720):
    return subprocess.run(["magick", "-seed", str(seed), "-size", f"{w}x{h}", "plasma:fractal", "-quality", "85", "jpg:-"], capture_output=True, check=True).stdout


def process(tok, filtro, img, params=None):
    b = "----d" + uuid.uuid4().hex
    campos = {"filter": filtro, **({"params": json.dumps(params)} if params else {})}
    body = b"".join(f'--{b}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode() for k, v in campos.items())
    body += (f'--{b}\r\nContent-Disposition: form-data; name="image"; filename="foto.jpg"\r\nContent-Type: image/jpeg\r\n\r\n').encode() + img + f"\r\n--{b}--\r\n".encode()
    s, j = call("POST", "/api/jobs", tok, body, f"multipart/form-data; boundary={b}")
    assert s == 202, (s, j)
    for _ in range(200):
        s, d = call("GET", f"/api/jobs/{j['id']}", tok)
        if d["status"] in ("DONE", "FAILED", "REJECTED"): return d
        time.sleep(0.1)


names = ["demo_ana", "demo_beto", "demo_carla"]
toks = {n: user(n) for n in names}
plan = [("demo_ana", "ups", {"intensity": 0.8}, "Efecto UPS en GPU 💙💛"), ("demo_beto", "sepia", {"intensity": 1}, "Modo vintage"),
        ("demo_carla", "sobel", None, "Bordes con Sobel"), ("demo_ana", "media", {"mask": 9}, "Suavizado 9x9"),
        ("demo_beto", "nitidez", None, "Más nitidez"), ("demo_carla", "laplaciano", None, "Laplaciano"),
        ("demo_ana", "sepia", {"intensity": 0.5}, "Sepia suave"), ("demo_beto", "ups", {"intensity": 1}, "UPS a tope"),
        ("demo_carla", "media", {"mask": 3}, "Un toque de suavizado")]
posts = []
for i, (u, f, p, cap) in enumerate(plan):
    d = process(toks[u], f, photo(100 + i), p)
    assert d["status"] == "DONE", d
    s, post = call("POST", "/api/posts", toks[u], {"jobId": d["id"], "caption": cap})
    assert s == 201, (s, post)
    posts.append(post["id"]); print(f"  {u:<11} {f:<10} -> post {post['id'][:8]}  \"{cap}\"")
for i, pid in enumerate(posts):
    for n in names:
        if n != plan[i][0] and (i + names.index(n)) % 3 != 0: call("PUT", f"/api/posts/{pid}/like", toks[n])
    commenter = names[(i + 1) % 3]
    call("POST", f"/api/posts/{pid}/comments", toks[commenter], {"body": ["¡Qué buen efecto!", "Me encanta cómo quedó", "Probaré ese filtro 😍"][i % 3]})
s, feed = call("GET", "/api/feed?limit=5", toks["demo_ana"])
print(f"\nready: {len(posts)} posts published; feed first page has {len(feed['items'])} items. Log in with demo_ana@demo.local / {PW}")
