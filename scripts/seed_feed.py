#!/usr/bin/env python3
"""Siembra un feed de demostración realista: 5 usuarios, 10 fotos reales (edificios, personas, animales y paisaje) con
likes y comentarios. Es el MISMO feed en cualquier equipo: las fotos se descargan de Wikimedia Commons (licencias libres,
créditos con --creditos) y cada una se procesa de verdad en la GPU y se publica por la API.

Cada foto lleva el filtro que mejor le queda. Las «naturales» usan `nitidez`, un realce muy suave que casi no cambia la
imagen: toda publicación nace de un procesamiento, así que no existe una foto «sin filtro». Sirven para que, al hacer Remix,
se note cómo cambia (sepia, relieve, contornos...).

Solo biblioteca estándar. Requiere el stack levantado (nginx en :8080) y salida a internet la primera vez (luego usa la caché).

  python3 scripts/seed_feed.py                 agrega las publicaciones (si ya existen, no las duplica)
  python3 scripts/seed_feed.py --limpiar       ANTES borra usuarios, publicaciones, historial y archivos (salvo los de las pruebas de carga)
  python3 scripts/seed_feed.py --limpiar --si  igual, sin pedir confirmación
  python3 scripts/seed_feed.py --creditos      imprime los créditos de las fotos (Markdown) y termina

Usuarios creados (contraseña de todos: Demo12345!): demo_ana, demo_beto, demo_carla, demo_diego, demo_elena @demo.local
"""
import argparse, json, os, random, subprocess, sys, tempfile, time, urllib.error, urllib.parse, urllib.request, uuid

RAIZ = os.path.join(os.path.dirname(os.path.abspath(__file__)), "..")
CLAVE = "Demo12345!"
UA = {"User-Agent": "UPSGlam-seed/1.0 (proyecto universitario de computacion paralela)"}
CACHE = os.path.join(tempfile.gettempdir(), "upsglam_seed_fotos")

USUARIOS = [
    ("demo_ana", "Ana Torres", "Arquitectura y viajes. Cuenca, Ecuador."),
    ("demo_beto", "Beto Salazar", "Fotografía de naturaleza y volcanes."),
    ("demo_carla", "Carla Mendoza", "Amante de los animales y la historia."),
    ("demo_diego", "Diego Paredes", "Ingeniería, ciencia y café."),
    ("demo_elena", "Elena Vega", "Retratos y cosas antiguas."),
]

# archivo = título en Wikimedia Commons. filtro = el que mejor le queda a la foto; None = natural (nitidez suave).
FOTOS = [
    dict(archivo="Cuenca Ecuador Catedral Nueva 01.jpg", usuario="demo_ana", filtro="sepia",
         texto="La Catedral Nueva de Cuenca, con un toque de época.", autor="Cayambe", licencia="CC BY-SA 3.0",
         comentarios=[("demo_beto", "Qué joya, las cúpulas se ven increíbles"), ("demo_elena", "Con el sepia parece una foto de hace cien años")]),
    dict(archivo="Quito Basílica del Voto Nacional seen from Avenida 12 de Octubre.jpg", usuario="demo_beto", filtro="laplaciano",
         texto="La Basílica del Voto Nacional, solo líneas y detalle.", autor="Ymblanter", licencia="CC BY-SA 4.0",
         comentarios=[("demo_ana", "Parece un dibujo de arquitecto"), ("demo_diego", "Se nota cada gárgola")]),
    dict(archivo="Sydney Opera House - Dec 2008.jpg", usuario="demo_diego", filtro=None,
         texto="La Ópera de Sídney, el sueño de todo estudiante de arquitectura.", autor="Diliff", licencia="CC BY-SA 3.0",
         comentarios=[("demo_ana", "Algún día la visito")]),
    dict(archivo="Cotopaxi 01.jpg", usuario="demo_beto", filtro=None,
         texto="El Cotopaxi se deja ver sin nubes. Día perfecto.", autor="Bernard Gagnon", licencia="CC BY-SA 3.0",
         comentarios=[("demo_carla", "Qué suerte, casi siempre está tapado"), ("demo_elena", "Impresionante"), ("demo_diego", "A subir al refugio el próximo feriado")]),
    dict(archivo="Galápagos giant tortoise, head profile (Chelonoidis niger hoodensis).jpg", usuario="demo_carla", filtro="sobel",
         texto="Tortuga gigante de Galápagos: cada arruga cuenta décadas.", autor="E bailey", licencia="CC BY-SA 4.0",
         comentarios=[("demo_beto", "El relieve le queda perfecto, se ve cada pliegue"), ("demo_ana", "Pura sabiduría")]),
    dict(archivo="Blue-footed booby 02.jpg", usuario="demo_carla", filtro=None,
         texto="Piquero de patas azules. Sí, son de ese color de verdad.", autor="Bernard Gagnon", licencia="CC BY-SA 4.0",
         comentarios=[("demo_diego", "Pensé que tenía filtro"), ("demo_elena", "Los amo")]),
    dict(archivo="Llama Portrait (3986598701).jpg", usuario="demo_elena", filtro=None,
         texto="Esta llama sabe posar.", autor="Alex Proimos", licencia="CC BY 2.0",
         comentarios=[("demo_ana", "Jajaja esa mirada"), ("demo_beto", "Modelo profesional")]),
    dict(archivo="Albert Einstein - Zitat.jpg", usuario="demo_diego", filtro="sepia",
         texto="Einstein. La imaginación es más importante que el conocimiento.", autor="Ferdinand Schmutzer", licencia="CC BY 3.0",
         comentarios=[("demo_elena", "Un clásico"), ("demo_carla", "Ese sepia lo hace perfecto")]),
    dict(archivo="Aldrin Apollo 11.jpg", usuario="demo_ana", filtro="ups",
         texto="Apollo 11, 1969. Con orgullo UPS.", autor="Neil A. Armstrong (NASA)", licencia="Dominio público",
         comentarios=[("demo_beto", "Qué foto histórica"), ("demo_diego", "El reflejo del visor tiene a Armstrong")]),
    dict(archivo="Sally Ride (1984).jpg", usuario="demo_elena", filtro="media",
         texto="Sally Ride, la primera astronauta estadounidense, en suave.", autor="NASA", licencia="Dominio público",
         comentarios=[("demo_carla", "Una pionera"), ("demo_ana", "El suavizado le da un aire de retrato clásico")]),
]
NATURAL = "nitidez"


def creditos_md():
    filas = ["| Foto | Autor | Licencia | Origen |", "|---|---|---|---|"]
    for f in FOTOS:
        url = "https://commons.wikimedia.org/wiki/File:" + urllib.parse.quote(f["archivo"].replace(" ", "_"))
        filas.append(f"| {f['archivo']} | {f['autor']} | {f['licencia']} | [Wikimedia Commons]({url}) |")
    return "\n".join(filas)


# ----------------------------------------------------------------------------------------------- HTTP
class Api:
    def __init__(self, base): self.base = base.rstrip("/")

    def llamar(self, metodo, ruta, token=None, cuerpo=None, ct=None, crudo=False):
        h = {}
        if token: h["Authorization"] = "Bearer " + token
        datos = None
        if cuerpo is not None and not crudo: datos, h["Content-Type"] = json.dumps(cuerpo).encode(), "application/json"
        elif crudo: datos, h["Content-Type"] = cuerpo, ct
        req = urllib.request.Request(self.base + ruta, data=datos, method=metodo, headers=h)
        try:
            with urllib.request.urlopen(req, timeout=90) as r:
                b = r.read()
                return r.status, (json.loads(b) if b else None)
        except urllib.error.HTTPError as e:
            b = e.read()
            try: return e.code, json.loads(b)
            except Exception: return e.code, None


def multipart(campos, archivo):
    b = "----seed" + uuid.uuid4().hex
    out = b"".join(f'--{b}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode() for k, v in campos.items())
    out += f'--{b}\r\nContent-Disposition: form-data; name="image"; filename="foto.jpg"\r\nContent-Type: image/jpeg\r\n\r\n'.encode() + archivo + b"\r\n"
    return out + f"--{b}--\r\n".encode(), f"multipart/form-data; boundary={b}"


# ----------------------------------------------------------------------------------------------- fotos
def descargar(archivo):
    os.makedirs(CACHE, exist_ok=True)
    ruta = os.path.join(CACHE, archivo.replace("/", "_"))
    if os.path.isfile(ruta) and os.path.getsize(ruta) > 20_000:
        return open(ruta, "rb").read()
    url = "https://commons.wikimedia.org/wiki/Special:FilePath/" + urllib.parse.quote(archivo.replace(" ", "_")) + "?width=1600"
    for intento in range(4):
        try:
            with urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=90) as r:
                datos = r.read()
                if r.headers.get_content_type() != "image/jpeg" or len(datos) < 20_000: raise ValueError("respuesta inesperada")
            open(ruta, "wb").write(datos)
            time.sleep(1)    # cortesía con Wikimedia
            return datos
        except Exception as e:
            if intento == 3: sys.exit(f"No se pudo descargar «{archivo}»: {e}\nRevisa tu conexión a internet y vuelve a ejecutar.")
            time.sleep(3 * (intento + 1))


# ----------------------------------------------------------------------------------------------- limpieza
def psql(sql):
    r = subprocess.run(["docker", "exec", "-i", "supabase-db", "psql", "-U", "postgres", "-d", "postgres", "-tA", "-c", sql], capture_output=True, text=True)
    if r.returncode: sys.exit("No se pudo hablar con la base de datos (¿está arriba supabase-db?):\n" + r.stderr)
    return r.stdout.strip()


def limpiar():
    """Borra usuarios, publicaciones, historial y archivos, MENOS los usuarios de las pruebas de carga (username 'lt…'):
    sus filas son la evidencia cruda del informe de carga y no tienen nada que ver con el feed."""
    env = os.path.join(RAIZ, "supabase", ".env")
    clave = [l.split("=", 1)[1].strip() for l in open(env) if l.startswith("SERVICE_ROLE_KEY=")][0]
    pasarela = os.environ.get("SUPABASE_LOCAL", "http://localhost:8000")
    a_borrar = "select id from auth.users where id not in (select id from public.profiles where username like 'lt%')"
    print("Borrando archivos de Storage...")
    filas = [f for f in psql(f"select bucket_id || '|' || name from storage.objects where (storage.foldername(name))[1] in (select id::text from ({a_borrar}) u)").splitlines() if "|" in f]
    por = {}
    for f in filas:
        b, n = f.split("|", 1); por.setdefault(b, []).append(n)
    for b, nombres in por.items():    # Storage prohíbe borrar por SQL: se hace por su API
        for i in range(0, len(nombres), 200):
            req = urllib.request.Request(f"{pasarela}/storage/v1/object/{b}", data=json.dumps({"prefixes": nombres[i:i + 200]}).encode(), method="DELETE",
                                         headers={"apikey": clave, "Authorization": "Bearer " + clave, "Content-Type": "application/json"})
            urllib.request.urlopen(req, timeout=120).read()
        print(f"  {b}: {len(nombres)} archivos")
    print("Borrando usuarios (arrastra perfiles, historial, métricas, publicaciones, likes y comentarios)...")
    n = psql(f"with d as (delete from auth.users where id in ({a_borrar}) returning 1) select count(*) from d")
    print(f"  {n} usuarios borrados (se conservan los de las pruebas de carga, si existen)")


# ----------------------------------------------------------------------------------------------- siembra
def sesion(api, username, nombre, bio):
    email = f"{username}@demo.local"
    s, d = api.llamar("POST", "/api/auth/login", cuerpo={"email": email, "password": CLAVE})
    if s != 200:
        s, d = api.llamar("POST", "/api/auth/register", cuerpo={"email": email, "password": CLAVE, "username": username, "displayName": nombre})
        if s != 201: sys.exit(f"No se pudo crear {username}: {s} {d}")
    tok = d["accessToken"]
    api.llamar("PATCH", "/api/me", tok, {"displayName": nombre, "bio": bio})
    return tok


def procesar(api, tok, foto, datos, filtro):
    campos = {"filter": filtro, "params": "{}"}
    cuerpo, ct = multipart(campos, datos)
    for intento in range(6):
        req = urllib.request.Request(api.base + "/api/jobs", data=cuerpo, method="POST",
                                     headers={"Authorization": "Bearer " + tok, "Content-Type": ct, "Idempotency-Key": "seed-" + foto["archivo"][:60].replace(" ", "_")})
        try:
            with urllib.request.urlopen(req, timeout=120) as r: job = json.loads(r.read())
            break
        except urllib.error.HTTPError as e:
            if e.code == 429: time.sleep(int(e.headers.get("Retry-After", 2))); continue
            sys.exit(f"Falló el procesamiento de {foto['archivo']}: {e.code} {e.read()[:200]}")
    else:
        sys.exit("La cola de la GPU sigue llena; vuelve a intentarlo.")
    for _ in range(300):
        if job["status"] not in ("PENDING", "RUNNING"): break
        time.sleep(0.2)
        job = api.llamar("GET", "/api/jobs/" + job["id"], tok)[1]
    if job["status"] != "DONE": sys.exit(f"El procesamiento terminó en {job['status']}: {job.get('error')}")
    return job


def main():
    ap = argparse.ArgumentParser(description="Siembra un feed realista para la demostración.")
    ap.add_argument("--url", default="http://localhost:8080", help="URL de la API (nginx)")
    ap.add_argument("--limpiar", action="store_true", help="borra usuarios, publicaciones, historial y archivos (salvo los de las pruebas de carga) antes de sembrar")
    ap.add_argument("--si", action="store_true", help="no pedir confirmación con --limpiar")
    ap.add_argument("--creditos", action="store_true", help="imprime los créditos de las fotos y termina")
    a = ap.parse_args()
    if a.creditos:
        print(creditos_md()); return
    api = Api(a.url)
    if api.llamar("GET", "/api/config")[0] != 200: sys.exit(f"La API no responde en {a.url}. ¿Está levantado el stack (docker compose up -d)?")
    if a.limpiar:
        if not a.si and input("Esto borra los usuarios, publicaciones, historial y archivos (salvo los de las pruebas de carga). ¿Continuar? [s/N] ").strip().lower() not in ("s", "si", "sí", "y"):
            sys.exit("Cancelado.")
        limpiar()

    print("Usuarios...")
    tokens = {u: sesion(api, u, n, b) for u, n, b in USUARIOS}
    print(f"  {len(tokens)} listos")

    print("Fotos (se descargan la primera vez)...")
    publicados = []
    for i, f in enumerate(FOTOS, 1):
        filtro = f["filtro"] or NATURAL
        datos = descargar(f["archivo"])
        tok = tokens[f["usuario"]]
        job = procesar(api, tok, f, datos, filtro)
        s, post = api.llamar("POST", "/api/posts", tok, {"jobId": job["id"], "caption": f["texto"]})
        if s == 409:
            print(f"  {i:>2}. ya estaba publicada: {f['archivo'][:48]}")
            continue
        if s != 201: sys.exit(f"No se pudo publicar {f['archivo']}: {s} {post}")
        publicados.append((f, post))
        print(f"  {i:>2}. @{f['usuario']:<11} {filtro:<10} {f['archivo'][:48]}")
        time.sleep(0.3)    # fechas distintas: el feed queda ordenado como la lista

    print("Likes y comentarios...")
    azar = random.Random(2026)    # misma «gente» y mismos likes en todos los equipos
    nl = nc = 0
    for f, post in publicados:
        for u, t in f["comentarios"]:
            if api.llamar("POST", f"/api/posts/{post['id']}/comments", tokens[u], {"body": t})[0] == 201: nc += 1
        otros = [u for u in tokens if u != f["usuario"]]
        for u in azar.sample(otros, azar.randint(2, len(otros))):
            if api.llamar("PUT", f"/api/posts/{post['id']}/like", tokens[u])[0] == 200: nl += 1
    print(f"  {nl} likes y {nc} comentarios")

    s, feed = api.llamar("GET", "/api/feed?limit=50", tokens["demo_ana"])
    print(f"\nListo. El feed tiene {len(feed['items'])} publicaciones. Entra con demo_ana@demo.local / {CLAVE}")


if __name__ == "__main__":
    main()
