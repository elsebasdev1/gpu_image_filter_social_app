#!/usr/bin/env python3
"""E2E de carga de imágenes contra la API real (backend + GPU + Supabase). Solo biblioteca estándar + ImageMagick.

Cubre: tamaños (del mínimo al límite de 16 Mpx y por encima), formatos y variantes (EXIF, CMYK, 16 bit, paleta, alfa...),
entradas inválidas, exactitud del resultado, concurrencia con dos usuarios y saturación. Cada comprobación imprime PASS/FAIL.
Uso:  python3 scripts/e2e_uploads.py [URL_API]
"""
import json, os, subprocess, sys, tempfile, threading, time, urllib.request, urllib.error, uuid
from concurrent.futures import ThreadPoolExecutor

API = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
TMP = tempfile.mkdtemp(prefix="e2e_up_")
FAILS = 0
TABLA = []


def ok(msg, det=""): print("PASS ", msg)


def bad(msg, det=""):
    global FAILS
    FAILS += 1
    print("FAIL ", msg, "->", det)


def http(method, url, headers=None, body=None, timeout=120):
    req = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read(), dict(r.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read(), dict(e.headers)


def jget(b):
    try:
        return json.loads(b)
    except Exception:
        return {}


def multipart(campos, archivo=None):
    b = "----e2e" + uuid.uuid4().hex
    out = b""
    for k, v in campos.items():
        out += f'--{b}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode()
    if archivo:
        nombre, datos, mime = archivo
        out += (f'--{b}\r\nContent-Disposition: form-data; name="image"; filename="{nombre}"\r\nContent-Type: {mime}\r\n\r\n').encode() + datos + b"\r\n"
    out += f"--{b}--\r\n".encode()
    return out, f"multipart/form-data; boundary={b}"


def registrar(nombre):
    n = uuid.uuid4().hex[:8]
    s, b, _ = http("POST", API + "/api/auth/register", {"Content-Type": "application/json"},
                   json.dumps({"email": f"{nombre}{n}@test.local", "password": "Prueba12345!", "username": f"{nombre}{n}"}).encode())
    d = jget(b)
    assert s == 201, (s, b)
    return d["accessToken"]


def enviar(tok, datos, filtro="media", params=None, nombre="foto.jpg", mime="image/jpeg", clave=None):
    campos = {"filter": filtro}
    if params is not None: campos["params"] = json.dumps(params)
    cuerpo, ct = multipart(campos, (nombre, datos, mime) if datos is not None else None)
    h = {"Authorization": "Bearer " + tok, "Content-Type": ct}
    if clave: h["Idempotency-Key"] = clave
    t0 = time.time()
    s, b, hd = http("POST", API + "/api/jobs", h, cuerpo)
    return s, jget(b), time.time() - t0, hd


def esperar(tok, jid, limite=120):
    t0 = time.time()
    while time.time() - t0 < limite:
        s, b, _ = http("GET", f"{API}/api/jobs/{jid}", {"Authorization": "Bearer " + tok})
        d = jget(b)
        if d.get("status") in ("DONE", "FAILED", "REJECTED"):
            return d
        time.sleep(0.1)
    return {"status": "TIMEOUT"}


def descargar(url):
    s, b, _ = http("GET", url)
    return s, b


def magick(*args):
    r = subprocess.run(["magick", *args], capture_output=True, text=True)
    if r.returncode != 0:
        raise RuntimeError(r.stderr)
    return r.stdout.strip()


def foto(nombre, ancho, alto, fmt="jpg", extra=()):
    ruta = os.path.join(TMP, f"{nombre}.{fmt}")
    magick("-size", f"{ancho}x{alto}", "gradient:#ff8800-#0044ff", "-attenuate", "0.25", "+noise", "Gaussian", *extra, ruta)
    return ruta


def leer(ruta): return open(ruta, "rb").read()


def dims(datos):
    p = os.path.join(TMP, "_d")
    open(p, "wb").write(datos)
    return magick("identify", "-format", "%wx%h", p + "[0]")


def pix(datos, x, y):
    p = os.path.join(TMP, "_p")
    open(p, "wb").write(datos)
    return tuple(int(v) for v in magick(p + "[0]", "-format", f"%[fx:int(255*p{{{x},{y}}}.r+0.5)],%[fx:int(255*p{{{x},{y}}}.g+0.5)],%[fx:int(255*p{{{x},{y}}}.b+0.5)]", "info:").split(","))


def con_exif(jpeg: bytes, orientacion: int) -> bytes:
    """Inserta un segmento APP1/EXIF mínimo (little-endian) con la etiqueta Orientation tras el SOI, como lo hace un celular."""
    import struct
    tiff = b"II*\x00" + struct.pack("<I", 8) + struct.pack("<H", 1) + struct.pack("<HHIHH", 0x0112, 3, 1, orientacion, 0) + struct.pack("<I", 0)
    cuerpo = b"Exif\x00\x00" + tiff
    return jpeg[:2] + b"\xff\xe1" + struct.pack(">H", len(cuerpo) + 2) + cuerpo + jpeg[2:]


MIME = {"jpg": "image/jpeg", "png": "image/png", "bmp": "image/bmp", "gif": "image/gif", "webp": "image/webp", "tif": "image/tiff"}
TA = registrar("ana")
TB = registrar("beto")

# ============================================================== 1. tamaños
print("--- 1. tamaños (JPEG, filtro media): del mínimo al límite de 16 Mpx")
print(f"{'imagen':>14} {'entrada':>9} {'POST':>7} {'total':>7} {'kernel':>8} {'hilos':>11}  resultado")
for (w, h) in [(3, 3), (64, 64), (640, 480), (1920, 1080), (3000, 2000), (4000, 4000), (6000, 2666)]:
    ruta = foto(f"s{w}x{h}", w, h, extra=("-quality", "80"))
    datos = leer(ruta)
    s, d, t_post, _ = enviar(TA, datos)
    if s != 202:
        bad(f"{w}x{h} aceptada", f"{s} {d}")
        continue
    t0 = time.time()
    f = esperar(TA, d["id"])
    t_total = t_post + (time.time() - t0)
    m = f.get("metrics") or {}
    cs, res = descargar(f["resultUrl"]) if f.get("resultUrl") else (0, b"")
    okk = f["status"] == "DONE" and cs == 200 and dims(res) == f"{w}x{h}" and m.get("launched") and m["totalThreads"] == m["gridX"] * m["gridY"] * m["blockX"] * m["blockY"]
    (ok if okk else bad)(f"{w}x{h} ({len(datos)/1e6:.2f} MB) -> DONE con dimensiones {dims(res) if res else '?'}" if okk else f"{w}x{h}", f"{f.get('status')} {f.get('error')}")
    print(f"{w}x{h:>9} {len(datos)/1e6:>7.2f}MB {t_post*1000:>5.0f}ms {t_total*1000:>5.0f}ms {m.get('kernelMs', 0):>6.2f}ms {m.get('totalThreads', 0):>11}  {len(res)/1e6:.2f} MB")

# ============================================================== 2. límites
print("--- 2. límites de tamaño")
caso = [("lado 6001 px (> MAX_LADO)", (6001, 100), 413, "imagen_demasiado_grande"),
        ("4001x4001 = 16,008 Mpx (> 16 Mpx)", (4001, 4001), 413, "imagen_demasiado_grande"),
        ("2x2 (< mínimo 3 px)", (2, 2), 422, "dimensiones_invalidas")]
for nombre, (w, h), est, code in caso:
    s, d, _, _ = enviar(TA, leer(foto(f"l{w}x{h}", w, h, extra=("-quality", "50"))))
    (ok if s == est and d.get("error", {}).get("code") == code else bad)(f"{nombre} -> {s} {d.get('error', {}).get('code')}", d)
ruta = os.path.join(TMP, "enorme.png")
magick("-size", "4000x4000", "xc:", "+noise", "Random", ruta)
tam = os.path.getsize(ruta)
t0 = time.time()
s, d, _, _ = enviar(TA, leer(ruta), nombre="enorme.png", mime="image/png")
(ok if s == 413 and d.get("error", {}).get("code") == "archivo_demasiado_grande" else bad)(f"archivo de {tam/1e6:.0f} MB (> 16 MB) -> {s} {d.get('error', {}).get('code')} en {time.time()-t0:.1f}s", d)

# ============================================================== 3. formatos y variantes
print("--- 3. formatos y variantes (todas deben procesarse y conservar la orientación correcta)")
base = foto("base", 800, 600, extra=("-quality", "85"))
variantes = [
    ("JPEG estándar", base, "jpg", (), "800x600"),
    ("JPEG progresivo", foto("prog", 800, 600, extra=("-interlace", "Plane")), "jpg", (), "800x600"),
    ("JPEG escala de grises", foto("gris", 800, 600, extra=("-colorspace", "Gray")), "jpg", (), "800x600"),
    ("JPEG CMYK", foto("cmyk", 800, 600, extra=("-colorspace", "CMYK")), "jpg", (), "800x600"),
    ("JPEG con EXIF Orientation=6 (foto de celular en vertical)", "EXIF6", "jpg", (), "600x800"),
    ("JPEG con EXIF Orientation=1 (sin giro)", "EXIF1", "jpg", (), "800x600"),
    ("PNG", foto("p", 800, 600, "png"), "png", (), "800x600"),
    ("PNG paleta de 8 bits", foto("pal", 800, 600, "png", extra=("-colors", "64")), "png", (), "800x600"),
    ("PNG 16 bits", foto("p16", 800, 600, "png", extra=("-depth", "16")), "png", (), "800x600"),
    ("PNG con canal alfa", foto("alfa", 800, 600, "png", extra=("-alpha", "set", "-channel", "A", "-evaluate", "set", "50%")), "png", (), "800x600"),
    ("BMP", foto("b", 800, 600, "bmp"), "bmp", (), "800x600"),
]
for nombre, ruta, fmt, _, esperado in variantes:
    try:
        datos = con_exif(leer(base), 6) if ruta == "EXIF6" else con_exif(leer(base), 1) if ruta == "EXIF1" else leer(ruta)
        s, d, _, _ = enviar(TA, datos, "sobel", nombre=f"x.{fmt}", mime=MIME[fmt])
        f = esperar(TA, d["id"]) if s == 202 else {"status": f"HTTP {s} {d}"}
        cs, res = descargar(f["resultUrl"]) if f.get("resultUrl") else (0, b"")
        (ok if f["status"] == "DONE" and dims(res) == esperado else bad)(f"{nombre}: {dims(res) if res else f['status']} (esperado {esperado})", f)
    except Exception as e:
        bad(nombre, e)

print("--- 3b. formatos no permitidos o corruptos")
gif = os.path.join(TMP, "a.gif"); magick(base, gif)
webp = os.path.join(TMP, "a.webp"); magick(base, webp)
tif = os.path.join(TMP, "a.tif"); magick(base, tif)
pdf = b"%PDF-1.7\n1 0 obj\n<<>>\nendobj\n"
jpg = leer(base)
for nombre, datos, mime, est, code in [
    ("GIF", leer(gif), "image/gif", 415, "formato_no_soportado"), ("WebP", leer(webp), "image/webp", 415, "formato_no_soportado"),
    ("TIFF", leer(tif), "image/tiff", 415, "formato_no_soportado"), ("PDF", pdf, "application/pdf", 415, "formato_no_soportado"),
    ("texto con Content-Type image/jpeg", b"hola, esto no es una imagen" * 50, "image/jpeg", 415, "formato_no_soportado"),
    ("archivo vacío", b"", "image/jpeg", 400, "archivo_invalido"),
    ("JPEG truncado a la mitad", jpg[: len(jpg) // 2], "image/jpeg", 400, "archivo_invalido"),
    ("JPEG con la cabecera y basura", b"\xff\xd8\xff\xe0" + os.urandom(2000), "image/jpeg", 400, "archivo_invalido"),
    ("PNG truncado", leer(foto("pt", 300, 300, "png"))[:200], "image/png", 400, "archivo_invalido"),
]:
    s, d, _, _ = enviar(TA, datos, nombre="x.jpg", mime=mime)
    (ok if s == est and d.get("error", {}).get("code") == code else bad)(f"{nombre} -> {s} {d.get('error', {}).get('code')}", d)
# la extensión y el Content-Type declarados no engañan: un JPEG real con nombre .png y mime texto/plano se procesa
s, d, _, _ = enviar(TA, jpg, nombre="foto.png", mime="text/plain")
(ok if s == 202 else bad)(f"JPEG real declarado como .png / text/plain se acepta por su contenido -> {s}", d)

# ============================================================== 4. exactitud del resultado
print("--- 4. exactitud del resultado a través de toda la cadena")
sol = lambda c, w=200, h=150: (lambda p: (magick("-size", f"{w}x{h}", f"xc:{c}", "-quality", "100", p), leer(p))[1])(os.path.join(TMP, f"sol_{c.strip('#')}.png"))
def resultado(datos, filtro, params=None, fmt="png"):
    s, d, _, _ = enviar(TA, datos, filtro, params, nombre=f"x.{fmt}", mime=MIME[fmt])
    f = esperar(TA, d["id"])
    return f, descargar(f["resultUrl"])[1] if f.get("resultUrl") else b""
gris = sol("rgb(100,100,100)")
f, res = resultado(gris, "sepia")
p = pix(res, 100, 75)
(ok if all(abs(a - b) <= 3 for a, b in zip(p, (135, 120, 93))) else bad)(f"sepia sobre gris 100 -> {p} (esperado ~(135,120,93), JPEG q95 ±3)", p)
f, res = resultado(sol("rgb(200,40,40)"), "media", {"mask": 9})
p = pix(res, 100, 75)
(ok if all(abs(a - b) <= 3 for a, b in zip(p, (200, 40, 40))) else bad)(f"media 9x9 sobre color uniforme conserva el color en el interior -> {p}", p)
f, res = resultado(gris, "laplaciano")
p = pix(res, 100, 75)
(ok if all(abs(a - 128) <= 3 for a in p) else bad)(f"laplaciano sobre uniforme -> gris medio 128 -> {p}", p)
f, res = resultado(sol("rgb(90,90,90)", 640, 480), "ups", {"intensity": 0})
orig = sol("rgb(90,90,90)", 640, 480)
esq = pix(res, 600, 450); zona_libre = pix(res, 50, 50)
(ok if all(abs(a - 90) <= 3 for a in zona_libre) and not all(abs(a - 90) <= 8 for a in esq) else bad)(
    f"UPS con intensidad 0: la imagen no cambia fuera de la placa {zona_libre} y la esquina inferior derecha SÍ cambia (logo) {esq}", (zona_libre, esq))
f, res = resultado(sol("rgb(90,90,90)", 640, 480), "ups", {"intensity": 1})
px = pix(res, 50, 50)
(ok if max(px) - min(px) > 40 else bad)(f"UPS con intensidad 1 tiñe de azul/amarillo toda la imagen (el gris 90 deja de ser gris) -> {px}", px)

# ============================================================== 5. concurrencia y aislamiento
print("--- 5. dos usuarios, solicitudes simultáneas, cada uno recibe SU resultado")
colores = {TA: "rgb(220,30,30)", TB: "rgb(30,30,220)"}
esperado = {TA: (220, 30, 30), TB: (30, 30, 220)}
datos_u = {t: sol(c, 320 + (10 if t == TA else 0), 240) for t, c in colores.items()}
def un_job(i):
    tok = TA if i % 2 == 0 else TB
    s, d, _, _ = enviar(tok, datos_u[tok], "media", {"mask": 3})
    if s != 202: return tok, None, s
    f = esperar(tok, d["id"])
    return tok, f, s
t0 = time.time()
with ThreadPoolExecutor(16) as ex: res_c = list(ex.map(un_job, range(24)))
dur = time.time() - t0
mal = 0; ids = []
for tok, f, s in res_c:
    if f is None or f["status"] != "DONE": mal += 1; continue
    p = pix(descargar(f["resultUrl"])[1], 100, 100)
    if not all(abs(a - b) <= 3 for a, b in zip(p, esperado[tok])): mal += 1
    ids.append((tok, f["id"]))
(ok if mal == 0 and len(ids) == 24 else bad)(f"24 trabajos simultáneos de 2 usuarios: {len(ids)} DONE, {mal} incorrectos, {dur:.1f} s ({24/dur:.1f} trabajos/s)")
cruzado = sum(1 for tok, jid in ids if http("GET", f"{API}/api/jobs/{jid}", {"Authorization": "Bearer " + (TB if tok == TA else TA)})[0] != 404)
(ok if cruzado == 0 else bad)(f"ningún usuario puede consultar el trabajo del otro ({cruzado} fugas)")
for tok, nombre in ((TA, "A"), (TB, "B")):
    s, b, _ = http("GET", API + "/api/jobs?limit=50", {"Authorization": "Bearer " + tok})
    items = jget(b)["items"]
    propios = {jid for t, jid in ids if t == tok}
    (ok if propios <= {i["id"] for i in items} else bad)(f"el historial de {nombre} contiene todos sus trabajos")

# ============================================================== 6. duplicados y saturación
print("--- 6. envíos duplicados y saturación")
clave = "dup-" + uuid.uuid4().hex
verde = sol("rgb(10,200,10)")
with ThreadPoolExecutor(8) as ex:
    rs = list(ex.map(lambda _: enviar(TA, verde, "sepia", clave=clave), range(8)))
ids_d = {d["id"] for s, d, _, _ in rs if s in (200, 202)}
(ok if len(ids_d) == 1 and all(s in (200, 202) for s, _, _, _ in rs) else bad)(f"8 envíos simultáneos con la misma Idempotency-Key -> {len(ids_d)} trabajo(s) ({sorted(s for s,_,_,_ in rs)})")
big = leer(foto("sat", 3000, 2000, extra=("-quality", "70")))
with ThreadPoolExecutor(48) as ex:
    sat = list(ex.map(lambda _: enviar(TA, big, "ups"), range(48)))
cod = {}
for s, d, _, _ in sat: cod[s] = cod.get(s, 0) + 1
print(f"      48 envíos simultáneos de 3000x2000 -> {cod}")
aceptados = [d["id"] for s, d, _, _ in sat if s == 202]
finales = [esperar(TA, j, 180)["status"] for j in aceptados]
(ok if set(cod) <= {202, 429} and all(f == "DONE" for f in finales) else bad)(
    f"saturación: solo 202 o 429 (ningún 5xx), {len(aceptados)} aceptados terminan DONE ({finales.count('DONE')}), {cod.get(429, 0)} rechazos controlados")
rech = [d for s, d, _, h in sat if s == 429]
if rech: (ok if all(h.get("Retry-After") for s, d, _, h in sat if s == 429) else bad)("los 429 incluyen Retry-After")
s, d, _, _ = enviar(TA, sol("rgb(1,2,3)"), "media")
f = esperar(TA, d["id"]) if s == 202 else {"status": s}
(ok if f["status"] == "DONE" else bad)("tras la saturación, una solicitud válida se atiende (recuperación)")

print(f"== fallos: {FAILS}")
sys.exit(1 if FAILS else 0)
