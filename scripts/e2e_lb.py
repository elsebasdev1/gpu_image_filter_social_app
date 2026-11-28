#!/usr/bin/env python3
"""E2E del balanceo de carga (nginx + réplicas del backend). Requiere el stack arriba y docker. Solo biblioteca estándar + ImageMagick.
Uso: python3 scripts/e2e_lb.py [URL_NGINX]      (modifica temporalmente el número de réplicas y las deja como estaban: 2)"""
import json, os, subprocess, sys, tempfile, threading, time, urllib.request, urllib.error, uuid
from collections import Counter
from concurrent.futures import ThreadPoolExecutor

URL = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
FAILS = 0


def ok(m, d=""): print("PASS ", m)


def bad(m, d=""):
    global FAILS
    FAILS += 1
    print("FAIL ", m, "->", str(d)[:300])


def chk(c, m, d=""): (ok if c else bad)(m, d)


def http(method, path, tok=None, body=None, ctype=None, timeout=30):
    h = {}
    if tok: h["Authorization"] = "Bearer " + tok
    data = None
    if isinstance(body, (bytes, bytearray)): data = bytes(body); h["Content-Type"] = ctype
    elif body is not None: data = json.dumps(body).encode(); h["Content-Type"] = "application/json"
    req = urllib.request.Request(URL + path if path.startswith("/") else path, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            b = r.read(); return r.status, (json.loads(b) if b and "json" in r.headers.get("Content-Type", "") else b), r.headers
    except urllib.error.HTTPError as e:
        b = e.read()
        try: return e.code, json.loads(b), e.headers
        except Exception: return e.code, b, e.headers
    except Exception as e:
        return 0, str(e), {}


def sh(*a): return subprocess.run(a, capture_output=True, text=True, cwd=ROOT).stdout.strip()


def replicas(): return sorted(sh("docker", "ps", "--filter", "name=backend", "--format", "{{.Names}}").split())


def esperar_replicas(n, limite=90):
    t0 = time.time()
    while time.time() - t0 < limite:
        if len(sh("docker", "ps", "--filter", "name=backend", "--filter", "health=healthy", "-q").split()) == n: return True
        time.sleep(1)
    return False


def instancias(headers_list): return Counter(h.get("X-Instance") for h in headers_list if h)


def multipart(campos, archivo):
    b = "----lb" + uuid.uuid4().hex
    out = b"".join(f'--{b}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode() for k, v in campos.items())
    out += (f'--{b}\r\nContent-Disposition: form-data; name="image"; filename="{archivo[0]}"\r\nContent-Type: {archivo[2]}\r\n\r\n').encode() + archivo[1] + b"\r\n"
    return out + f"--{b}--\r\n".encode(), f"multipart/form-data; boundary={b}"


def img(w, h, fmt="jpg"): return subprocess.run(["magick", "-size", f"{w}x{h}", "gradient:#ff8800-#0044ff", f"{fmt}:-"], capture_output=True).stdout


def job(tok, filtro="sepia", datos=None, nombre="x.jpg", mime="image/jpeg"):
    c, ct = multipart({"filter": filtro}, (nombre, datos or SMALL, mime))
    return http("POST", "/api/jobs", tok, c, ct)


def estado(tok, jid):
    for _ in range(300):
        s, d, h = http("GET", f"/api/jobs/{jid}", tok)
        if s == 200 and d["status"] in ("DONE", "FAILED", "REJECTED"): return d["status"]
        time.sleep(0.1)
    return "TIMEOUT"


def registrar():
    n = uuid.uuid4().hex[:8]
    s, d, _ = http("POST", "/api/auth/register", body={"email": f"lb{n}@test.local", "password": "Prueba12345!", "username": f"lb{n}"})
    assert s == 201, (s, d)
    return d["accessToken"]


SMALL = img(320, 240)
TOK = registrar()
assert len(replicas()) == 2, f"se esperaban 2 réplicas y hay {replicas()}"

print("--- 1. reparto de carga (round-robin entre las IPs de las réplicas)")
with ThreadPoolExecutor(16) as ex: rs = list(ex.map(lambda _: http("GET", "/api/filters", TOK), range(400)))
c = instancias([h for s, _, h in rs if s == 200])
chk(all(s == 200 for s, _, _ in rs) and len(c) == 2 and all(0.35 <= v / 400 <= 0.65 for v in c.values()), f"400 peticiones concurrentes: 0 errores y reparto {dict(c)}")

print("--- 2. cualquier réplica atiende los trabajos que otra aceptó (el estado vive en PostgreSQL, no en la réplica)")
res = [job(TOK) for _ in range(12)]
acept = [(d["id"], h.get("X-Instance")) for s, d, h in res if s == 202]
cruzado = 0; todos_done = True
for jid, inst in acept:
    vistas = set()
    for _ in range(300):
        s, d, h = http("GET", f"/api/jobs/{jid}", TOK); vistas.add(h.get("X-Instance"))
        if d["status"] in ("DONE", "FAILED"): break
        time.sleep(0.05)
    for _ in range(20): vistas.add(http("GET", f"/api/jobs/{jid}", TOK)[2].get("X-Instance"))   # el reparto es aleatorio entre workers de nginx: con 20 consultas, ver una sola réplica tiene probabilidad ~2e-6
    todos_done &= d["status"] == "DONE"
    cruzado += len(vistas - {inst}) > 0
chk(len(acept) == 12 and todos_done and cruzado == 12, f"12 trabajos: todos DONE y consultados también por la OTRA réplica ({cruzado}/12), aceptados por {dict(Counter(i for _, i in acept))}")

print("--- 3. exposición: solo nginx está publicado; de Supabase salen únicamente Realtime e imágenes")
publicados = [l for l in sh("docker", "ps", "--format", "{{.Names}}|{{.Ports}}").splitlines() if "0.0.0.0" in l or "[::]" in l]
chk(len(publicados) == 1 and publicados[0].startswith("nginx|"), f"único contenedor publicado en la LAN: {publicados}")
for ruta in ("/supabase/rest/v1/profiles", "/supabase/auth/v1/settings", "/supabase/storage/v1/bucket", "/supabase/", "/actuator/health", "/nada"):
    s, d, _ = http("GET", ruta)
    chk(s == 404 and isinstance(d, dict) and d["error"]["code"] in ("ruta_no_expuesta", "ruta_no_encontrada"), f"{ruta} -> 404 JSON ({d['error']['code'] if isinstance(d, dict) else d})")
import socket
_s = socket.socket(socket.AF_INET, socket.SOCK_DGRAM); _s.connect(("192.0.2.1", 9)); ip = _s.getsockname()[0]; _s.close()   # IP de la LAN de esta máquina
s, _, _ = http("GET", f"http://{ip}:8000/", timeout=3)
chk(s == 0, f"el gateway de Supabase NO es alcanzable desde la LAN ({ip}:8000)")
foto = http("POST", "/api/auth/register", body={"email": f"lb{uuid.uuid4().hex[:8]}@t.local", "password": "Prueba12345!"})[1]["accessToken"]
j = job(foto, "ups"); jid = j[1]["id"]; estado(foto, jid)
d = http("GET", f"/api/jobs/{jid}", foto)[1]
s, b, h = http("GET", d["resultUrl"]); chk(s == 200 and h.get("Cache-Control") == "private, max-age=300" and len(b) > 1000, f"URL firmada por nginx: {s}, Cache-Control={h.get('Cache-Control')}")
pid = http("POST", "/api/posts", foto, {"jobId": jid})[1]["imageUrl"]
s, b, h = http("GET", pid); chk(s == 200 and h.get("Cache-Control") == "public, max-age=86400", f"imagen pública por nginx: {s}, Cache-Control={h.get('Cache-Control')}")
chk(http("GET", d["resultUrl"].replace("/sign/", "/authenticated/"))[0] == 404, "las rutas de Storage que no son de lectura pública/firmada no salen")

print("--- 4. límites del cuerpo y errores JSON (también los que genera nginx)")
s, d, _ = http("POST", "/api/jobs", TOK, b"x" * (21 * 1024 * 1024), "multipart/form-data; boundary=zz")
chk(s == 413 and d["error"]["code"] == "archivo_demasiado_grande", f"cuerpo de 21 MB -> 413 JSON desde nginx ({s})", d)
bmp17 = img(2200, 2600, "bmp"); bmp15 = img(2000, 2500, "bmp")
c, ct = multipart({"filter": "media"}, ("x.bmp", bmp17, "image/bmp")); s, d, _ = http("POST", "/api/jobs", TOK, c, ct)
chk(len(bmp17) > 16 * 2**20 and s == 413 and d["error"]["code"] == "archivo_demasiado_grande", f"{len(bmp17)/2**20:.1f} MB (entre 16 y 20): pasa nginx y el backend responde 413 ({s})")
s, d, _ = job(TOK, "media", bmp15, "x.bmp", "image/bmp")
chk(len(bmp15) < 16 * 2**20 and s == 202 and estado(TOK, d["id"]) == "DONE", f"{len(bmp15)/2**20:.1f} MB (< 16): se acepta y procesa a través de nginx")

print("--- 5. escalado: de 2 a 3 réplicas sin tocar nginx, y de vuelta a 2 sin errores")
sh("docker", "compose", "up", "-d", "--scale", "backend=3", "--no-recreate", "backend")
chk(esperar_replicas(3), "3 réplicas sanas")
time.sleep(6)   # nginx re-resuelve el DNS de Docker cada 5 s
with ThreadPoolExecutor(16) as ex: rs = list(ex.map(lambda _: http("GET", "/api/filters", TOK), range(450)))
c = instancias([h for s, _, h in rs if s == 200])
chk(all(s == 200 for s, _, _ in rs) and len(c) == 3 and all(0.2 <= v / 450 <= 0.47 for v in c.values()), f"con 3 réplicas: 0 errores y reparto {dict(c)}")
fallos = []; parar = threading.Event()
def carga():
    while not parar.is_set():
        s, _, _ = http("GET", "/api/filters", TOK)
        if s != 200: fallos.append(s)
        time.sleep(0.01)
hs = [threading.Thread(target=carga) for _ in range(6)]
[t.start() for t in hs]; time.sleep(1)
sh("docker", "compose", "up", "-d", "--scale", "backend=2", "--no-recreate", "backend")
time.sleep(12); parar.set(); [t.join() for t in hs]
chk(not fallos and esperar_replicas(2), f"bajar a 2 réplicas bajo carga: {len(fallos)} errores {fallos[:5]}")
time.sleep(6)
c = instancias([http("GET", "/api/filters", TOK)[2] for _ in range(100)])
chk(len(c) == 2, f"tras bajar, solo atienden las 2 que quedan {dict(c)}")

print("--- 6. caída BRUSCA de una réplica (kill -9) bajo carga: nginx reintenta en la otra")
victima = replicas()[1]
fallos = []; ok_n = [0]; parar = threading.Event()
def carga2():
    while not parar.is_set():
        s, _, _ = http("GET", "/api/filters", TOK)
        if s == 200: ok_n[0] += 1
        else: fallos.append((round(time.time() - t0, 1), s))
        time.sleep(0.005)
t0 = time.time()
hs = [threading.Thread(target=carga2) for _ in range(8)]
[t.start() for t in hs]; time.sleep(2)
sh("docker", "kill", victima); t_kill = time.time() - t0
time.sleep(8)
sh("docker", "start", victima); t_start = time.time() - t0
esperar_replicas(2); time.sleep(8); parar.set(); [t.join() for t in hs]
chk(not fallos, f"GET bajo carga con la réplica muerta (kill a los {t_kill:.0f}s, reinicio a los {t_start:.0f}s): {ok_n[0]} OK y {len(fallos)} errores {fallos[:6]}")
c = instancias([http("GET", "/api/filters", TOK)[2] for _ in range(100)])
chk(len(c) == 2, f"la réplica reiniciada vuelve a recibir tráfico {dict(c)}")

print("--- 7. apagado ORDENADO (docker stop) de una réplica con procesamientos en vuelo: no se pierde ninguno")
victima = replicas()[0]
big = img(6000, 2666)
with ThreadPoolExecutor(60) as ex: futs = [ex.submit(job, TOK, "ups", big) for _ in range(60)]
time.sleep(0.2)
sh("docker", "stop", "-t", "45", victima)
rs = [f.result() for f in futs]
acept = [d["id"] for s, d, _ in rs if s == 202]; rech = Counter(s for s, _, _ in rs if s != 202)
finales = Counter(estado(TOK, j) for j in acept)
chk(finales.get("DONE", 0) == len(acept) and len(acept) + sum(rech.values()) == 60 and not (set(rech) - {429}),
    f"60 envíos de 16 Mpx con parada ordenada: {len(acept)} aceptados -> {dict(finales)}; rechazados {dict(rech)} (solo 429 admisible)")
sh("docker", "start", victima); esperar_replicas(2)
print("      log de la réplica detenida:", (sh("sh", "-c", f"docker logs {victima} 2>&1 | grep -E 'apagado' | tail -2") or "(sin procesamientos pendientes al apagar)"))

print("--- 8. WebSocket de Realtime a través de nginx: la conexión sobrevive más de 60 s (el timeout por defecto de nginx)")
try:
    import websockets, asyncio
    anon = [l.split("=", 1)[1].strip() for l in open(os.path.join(ROOT, "supabase", ".env")) if l.startswith("ANON_KEY=")][0]
    async def largo():
        async with websockets.connect(f"{URL.replace('http', 'ws')}/supabase/realtime/v1/websocket?apikey={anon}&vsn=1.0.0") as ws:
            await ws.send(json.dumps({"topic": "realtime:x", "event": "phx_join", "ref": "1", "join_ref": "1", "payload": {"config": {"postgres_changes": []}, "access_token": TOK}}))
            t0 = time.time(); latidos = 0
            while time.time() - t0 < 68:
                await asyncio.sleep(20); await ws.send(json.dumps({"topic": "phoenix", "event": "heartbeat", "payload": {}, "ref": "h"})); latidos += 1
                while True:
                    try: m = json.loads(await asyncio.wait_for(ws.recv(), 0.3)); 
                    except asyncio.TimeoutError: break
            await ws.send(json.dumps({"topic": "phoenix", "event": "heartbeat", "payload": {}, "ref": "z"}))
            r = json.loads(await asyncio.wait_for(ws.recv(), 5))
            return time.time() - t0, latidos, r
    dur, lat, r = asyncio.run(largo())
    chk(dur > 65, f"conexión abierta {dur:.0f} s con {lat} latidos; sigue viva (respuesta: {r.get('event')})")
except ImportError:
    print("SKIP  falta websockets (~/dev/tools/pyenv/bin/pip install websockets)")

print("--- 9. si NINGUNA réplica responde, el cliente recibe JSON y el sistema se recupera solo")
reps = replicas()
for r in reps: sh("docker", "stop", "-t", "30", r)
s, d, _ = http("GET", "/api/filters", TOK)
chk(s in (502, 503) and isinstance(d, dict) and d["error"]["code"] in ("backend_no_disponible", "servicio_no_disponible"), f"sin backend: {s} {d['error']['code'] if isinstance(d, dict) else d} (JSON de nginx, no HTML)")
s, _, _ = http("GET", "/healthz"); chk(s == 200, "nginx sigue vivo (/healthz)")
for r in reps: sh("docker", "start", r)
t0 = time.time(); rec = False
while time.time() - t0 < 90:
    if http("GET", "/api/filters", TOK)[0] == 200: rec = True; break
    time.sleep(1)
chk(rec, f"el sistema se recupera solo al volver las réplicas (en {time.time() - t0:.0f} s)")
esperar_replicas(2)
print(f"== fallos: {FAILS}")
sys.exit(1 if FAILS else 0)
