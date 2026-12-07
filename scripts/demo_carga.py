#!/usr/bin/env python3
"""Genera carga sobre la GPU para la demostración: varios usuarios virtuales envían imágenes grandes sin parar.

Sirve para ver la página /monitor (http://localhost:8080/monitor/) con la GPU trabajando. No publica nada en el feed:
solo procesa. Usa la cuenta de demostración (demo_ana) y solo la biblioteca estándar; para crear la imagen necesita
ImageMagick (`magick` o `convert`), o se le pasa una foto con --imagen.

Uso:  python3 scripts/demo_carga.py [--segundos 30] [--hilos 4] [--imagen foto.jpg] [--url http://localhost:8080]
"""
import argparse, json, shutil, subprocess, sys, tempfile, threading, time, urllib.error, urllib.request, uuid

FILTROS = [("sobel", {}), ("laplaciano", {}), ("media", {"mask": 21}), ("nitidez", {}), ("sepia", {}), ("ups", {})]
lock = threading.Lock()
cuenta = {"ok": 0, "429": 0, "error": 0}


def http(method, url, headers=None, body=None, timeout=120):
    req = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=timeout) as r:
            return r.status, r.read(), dict(r.headers)
    except urllib.error.HTTPError as e:
        return e.code, e.read(), dict(e.headers)


def multipart(campos, nombre, datos):
    b = "----demo" + uuid.uuid4().hex
    out = b""
    for k, v in campos.items():
        out += f'--{b}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode()
    out += (f'--{b}\r\nContent-Disposition: form-data; name="image"; filename="{nombre}"\r\n'
            f'Content-Type: image/jpeg\r\n\r\n').encode() + datos + b"\r\n" + f"--{b}--\r\n".encode()
    return out, f"multipart/form-data; boundary={b}"


def crear_imagen(lado):
    herramienta = shutil.which("magick") or shutil.which("convert")
    if not herramienta:
        sys.exit("Falta ImageMagick (magick/convert). Instálalo o pasa una foto con --imagen foto.jpg")
    ruta = tempfile.mkdtemp(prefix="demo_carga_") + "/grande.jpg"
    cmd = [herramienta] + (["convert"] if herramienta.endswith("magick") else []) + [
        "-size", f"{lado}x{lado}", "plasma:fractal", "-quality", "85", ruta]
    subprocess.run(cmd, check=True)
    return ruta


def trabajador(api, token, datos, hasta, n):
    i = n
    while time.time() < hasta:
        filtro, params = FILTROS[i % len(FILTROS)]
        i += 1
        cuerpo, ct = multipart({"filter": filtro, "params": json.dumps(params)}, "foto.jpg", datos)
        h = {"Authorization": "Bearer " + token, "Content-Type": ct, "Idempotency-Key": str(uuid.uuid4())}
        s, b, hd = http("POST", api + "/api/jobs", h, cuerpo)
        if s == 429:
            with lock: cuenta["429"] += 1
            time.sleep(float(hd.get("Retry-After", 1)))
            continue
        if s not in (200, 201, 202):
            with lock: cuenta["error"] += 1
            continue
        job = json.loads(b)
        while job.get("status") in ("PENDING", "RUNNING") and time.time() < hasta + 60:
            time.sleep(0.15)
            _, b, _ = http("GET", f"{api}/api/jobs/{job['id']}", {"Authorization": "Bearer " + token})
            job = json.loads(b)
        with lock: cuenta["ok" if job.get("status") == "DONE" else "error"] += 1


def main():
    ap = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    ap.add_argument("--segundos", type=int, default=30)
    ap.add_argument("--hilos", type=int, default=4, help="usuarios virtuales simultáneos")
    ap.add_argument("--imagen", help="foto JPEG a usar (por defecto se genera una de 3000x3000)")
    ap.add_argument("--url", default="http://localhost:8080")
    a = ap.parse_args()
    api = a.url.rstrip("/")

    s, b, _ = http("POST", api + "/api/auth/login", {"Content-Type": "application/json"},
                   json.dumps({"email": "demo_ana@demo.local", "password": "Demo12345!"}).encode())
    if s != 200:
        sys.exit(f"No se pudo iniciar sesión con demo_ana ({s}). ¿Corriste scripts/seed_feed.py?")
    token = json.loads(b)["accessToken"]
    ruta = a.imagen or crear_imagen(3000)
    datos = open(ruta, "rb").read()
    print(f"Enviando carga durante {a.segundos} s con {a.hilos} usuarios ({len(datos) / 1e6:.1f} MB por imagen).")
    print("Abre http://localhost:8080/monitor/ para ver la GPU.")

    hasta = time.time() + a.segundos
    hilos = [threading.Thread(target=trabajador, args=(api, token, datos, hasta, n)) for n in range(a.hilos)]
    for h in hilos: h.start()
    while any(h.is_alive() for h in hilos):
        time.sleep(2)
        with lock:
            print(f"\r  procesadas {cuenta['ok']}  cola llena (429) {cuenta['429']}  errores {cuenta['error']}   ", end="", flush=True)
    print(f"\nListo: {cuenta['ok']} procesadas, {cuenta['429']} rechazos por cola llena, {cuenta['error']} errores.")


if __name__ == "__main__":
    main()
