#!/usr/bin/env python3
"""E2E del módulo social estilo Instagram contra el stack real (backend + GPU + Supabase). Solo biblioteca estándar + ImageMagick.
Uso: python3 scripts/e2e_social.py [URL_API]"""
import json, os, subprocess, sys, tempfile, time, urllib.request, urllib.error, uuid
from concurrent.futures import ThreadPoolExecutor

API = (sys.argv[1] if len(sys.argv) > 1 else "http://localhost:8080").rstrip("/")
TMP = tempfile.mkdtemp(prefix="e2e_soc_")
FAILS = 0


def ok(m, d=""): print("PASS ", m)


def bad(m, d=""):
    global FAILS
    FAILS += 1
    print("FAIL ", m, "->", str(d)[:300])


def chk(cond, m, d=""): (ok if cond else bad)(m, d)


def http(method, path, tok=None, body=None, ctype=None, raw=False):
    h = {}
    if tok: h["Authorization"] = "Bearer " + tok
    data = None
    if body is not None and not raw:
        data = json.dumps(body).encode(); h["Content-Type"] = "application/json"
    elif raw: data = body; h["Content-Type"] = ctype
    req = urllib.request.Request(API + path if path.startswith("/") else path, data=data, method=method, headers=h)
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            b = r.read(); return r.status, (json.loads(b) if b and r.headers.get("Content-Type", "").startswith("application/json") else b), r.headers
    except urllib.error.HTTPError as e:
        b = e.read()
        try: return e.code, json.loads(b), e.headers
        except Exception: return e.code, b, e.headers


def code(r): return r[1].get("error", {}).get("code") if isinstance(r[1], dict) else None


def multipart(campos, archivo=None):
    b = "----s" + uuid.uuid4().hex
    out = b"".join(f'--{b}\r\nContent-Disposition: form-data; name="{k}"\r\n\r\n{v}\r\n'.encode() for k, v in campos.items())
    if archivo: out += (f'--{b}\r\nContent-Disposition: form-data; name="image"; filename="{archivo[0]}"\r\nContent-Type: {archivo[2]}\r\n\r\n').encode() + archivo[1] + b"\r\n"
    return out + f"--{b}--\r\n".encode(), f"multipart/form-data; boundary={b}"


def magick(*a): return subprocess.run(["magick", *a], capture_output=True, check=True).stdout


def imagen(color="#ff8800-#0044ff", w=400, h=300, fmt="jpg"): return magick("-size", f"{w}x{h}", f"gradient:{color}", f"{fmt}:-")


def registrar(prefijo, username=None):
    n = uuid.uuid4().hex[:6]
    r = http("POST", "/api/auth/register", body={"email": f"{prefijo}{n}@test.local", "password": "Prueba12345!", "username": username or f"{prefijo}{n}", "displayName": prefijo.capitalize()})
    assert r[0] == 201, r
    return {"tok": r[1]["accessToken"], "id": r[1]["user"]["id"], "username": (username or f"{prefijo}{n}").lower()}


def procesar(u, filtro="sepia", color="#ff8800-#0044ff", params=None, w=400, h=300):
    c, ct = multipart({"filter": filtro, **({"params": json.dumps(params)} if params else {})}, ("f.jpg", imagen(color, w, h), "image/jpeg"))
    r = http("POST", "/api/jobs", u["tok"], c, ct, raw=True)
    assert r[0] == 202, r
    for _ in range(200):
        d = http("GET", "/api/jobs/" + r[1]["id"], u["tok"])[1]
        if d["status"] in ("DONE", "FAILED", "REJECTED"): return d
        time.sleep(0.05)


def publicar(u, caption="", **kw):
    j = procesar(u, **kw)
    r = http("POST", "/api/posts", u["tok"], {"jobId": j["id"], "caption": caption})
    assert r[0] == 201, r
    return r[1], j


A, B, C = registrar("ana"), registrar("beto"), registrar("carla")

print("--- 1. publicar (como Instagram: se publica el resultado procesado)")
pa, ja = publicar(A, "  Mi primera foto con el efecto UPS  ", filtro="ups")
chk(pa["caption"] == "Mi primera foto con el efecto UPS" and pa["author"]["username"] == A["username"] and pa["mine"] is True and pa["filter"] == "ups"
    and pa["likeCount"] == 0 and pa["commentCount"] == 0 and pa["likedByMe"] is False and (pa["width"], pa["height"]) == (400, 300),
    "POST /api/posts -> 201 con autor, filtro, contadores en 0, dimensiones y caption sin espacios sobrantes", pa)
s, body, hd = http("GET", pa["imageUrl"])
chk(s == 200 and hd.get("Content-Type") == "image/jpeg" and len(body) > 1000, f"la imagen es pública (sin sesión): {s} {hd.get('Content-Type')} {len(body)} B")
r = http("POST", "/api/posts", A["tok"], {"jobId": ja["id"], "caption": "otra vez"})
chk(r[0] == 409 and code(r) == "ya_publicado", "publicar el mismo resultado dos veces -> 409 ya_publicado", r)
j2 = procesar(A, "media")
with ThreadPoolExecutor(8) as ex: rs = list(ex.map(lambda _: http("POST", "/api/posts", A["tok"], {"jobId": j2["id"], "caption": "carrera"}), range(8)))
cs = sorted(r[0] for r in rs)
chk(cs == [201] + [409] * 7, f"8 publicaciones simultáneas del mismo resultado -> exactamente 1 creada ({cs})")
n = subprocess.run(["docker", "exec", "-i", "supabase-db", "psql", "-U", "postgres", "-d", "postgres", "-tA", "-c", f"select count(*) from posts where job_id='{j2['id']}'"], capture_output=True, text=True).stdout.strip()
chk(n == "1", f"la base tiene una sola publicación de ese resultado ({n})")
jb = procesar(B)
r = http("POST", "/api/posts", A["tok"], {"jobId": jb["id"]}); chk(r[0] == 404 and code(r) == "job_no_encontrado", "publicar el resultado de OTRO usuario -> 404", r)
r = http("POST", "/api/posts", A["tok"], {"jobId": str(uuid.uuid4())}); chk(r[0] == 404, "jobId inexistente -> 404")
c, ct = multipart({"filter": "media", "params": '{"mask":5}'}, ("f.jpg", imagen(), "image/jpeg"))
rj = http("POST", "/api/jobs", A["tok"], c, ct, raw=True)
rech = [i for i in http("GET", "/api/jobs?limit=50", A["tok"])[1]["items"] if i["status"] == "REJECTED"]
if rech:
    r = http("POST", "/api/posts", A["tok"], {"jobId": rech[0]["id"]}); chk(r[0] == 409 and code(r) == "job_no_listo", "publicar un trabajo RECHAZADO -> 409 job_no_listo", r)
r = http("POST", "/api/posts", A["tok"], {}); chk(r[0] == 422, "sin jobId -> 422")
r = http("POST", "/api/posts", A["tok"], {"jobId": ja["id"], "caption": "x" * 501}); chk(r[0] == 422, "caption de 501 caracteres -> 422")

print("--- 2. feed cronológico con paginación por cursor")
posts_b = [publicar(B, f"beto {i}", filtro="nitidez", color="#00ff88-#4400ff")[0] for i in range(3)]
posts_c = [publicar(C, f"carla {i}", filtro="sobel", color="#ffff00-#ff0044")[0] for i in range(2)]
r = http("GET", "/api/feed?limit=3", A["tok"])
chk(r[0] == 200 and len(r[1]["items"]) == 3 and r[1]["nextCursor"], "GET /api/feed?limit=3 -> 3 elementos y nextCursor", r[1] if r[0] != 200 else "")
todos, cursor, paginas = [], None, 0
while True:
    r = http("GET", "/api/feed?limit=3" + (f"&cursor={cursor}" if cursor else ""), A["tok"])
    todos += r[1]["items"]; paginas += 1; cursor = r[1]["nextCursor"]
    if not cursor or paginas > 20: break
ids = [p["id"] for p in todos]
fechas = [p["createdAt"] for p in todos]
mios = {pa["id"], posts_b[0]["id"], posts_c[0]["id"]}
chk(len(ids) == len(set(ids)) and fechas == sorted(fechas, reverse=True), f"recorrer todo el feed ({paginas} páginas, {len(ids)} publicaciones): sin repetidos y de más reciente a más antigua")
chk(mios <= set(ids) and {p["author"]["username"] for p in todos} >= {A["username"], B["username"], C["username"]}, "el feed incluye publicaciones de todos los usuarios")
r1 = http("GET", "/api/feed?limit=2", A["tok"])[1]
nuevo = publicar(C, "llegó mientras scrolleas")[0]
r2 = http("GET", "/api/feed?limit=2&cursor=" + r1["nextCursor"], A["tok"])[1]
chk(nuevo["id"] not in [p["id"] for p in r2["items"]] and not ({p["id"] for p in r1["items"]} & {p["id"] for p in r2["items"]}),
    "una publicación nueva mientras haces scroll NO duplica ni desordena las páginas (cursor por clave, no OFFSET)")
chk(http("GET", "/api/feed", A["tok"])[1]["items"][0]["id"] == nuevo["id"], "la primera página del feed ya muestra la nueva publicación arriba")
r = http("GET", "/api/feed?cursor=esto-no-es-un-cursor", A["tok"]); chk(r[0] == 422 and code(r) == "cursor_invalido", "cursor inválido -> 422", r)
r = http("GET", "/api/feed?limit=1000", A["tok"]); chk(r[0] == 200 and len(r[1]["items"]) <= 50, f"limit=1000 se acota a 50 ({len(r[1]['items'])})")
r = http("GET", "/api/feed?limit=0", A["tok"]); chk(r[0] == 200 and len(r[1]["items"]) == 1, "limit=0 se acota a 1")
r = http("GET", "/api/feed?limit=abc", A["tok"]); chk(r[0] == 422, "limit no numérico -> 422")

print("--- 3. me gusta")
pid = pa["id"]
r = http("PUT", f"/api/posts/{pid}/like", B["tok"]); chk(r[1] == {"liked": True, "likeCount": 1}, "beto da like -> {liked:true, likeCount:1}", r)
r = http("PUT", f"/api/posts/{pid}/like", B["tok"]); chk(r[1] == {"liked": True, "likeCount": 1}, "dar like otra vez es idempotente (sigue en 1)", r)
r = http("PUT", f"/api/posts/{pid}/like", C["tok"]); chk(r[1]["likeCount"] == 2, "carla da like -> 2")
vistas = {u["username"]: http("GET", f"/api/posts/{pid}", u["tok"])[1] for u in (A, B, C)}
chk(all(v["likeCount"] == 2 for v in vistas.values()) and vistas[B["username"]]["likedByMe"] and not vistas[A["username"]]["likedByMe"],
    "likeCount=2 para todos y likedByMe solo para quien dio like")
r = http("GET", f"/api/posts/{pid}/likes", A["tok"])
chk(r[0] == 200 and [i["user"]["username"] for i in r[1]["items"]] == [C["username"], B["username"]], "lista de quién dio like (más reciente primero)", r[1])
r = http("GET", f"/api/posts/{pid}/likes?limit=1", A["tok"]); r2 = http("GET", f"/api/posts/{pid}/likes?limit=1&cursor={r[1]['nextCursor']}", A["tok"])
chk(len(r[1]["items"]) == 1 and len(r2[1]["items"]) == 1 and r2[1]["nextCursor"] is None and r[1]["items"][0] != r2[1]["items"][0], "la lista de likes se pagina con cursor")
r = http("DELETE", f"/api/posts/{pid}/like", B["tok"]); chk(r[1] == {"liked": False, "likeCount": 1}, "quitar like -> likeCount 1", r)
r = http("DELETE", f"/api/posts/{pid}/like", B["tok"]); chk(r[1] == {"liked": False, "likeCount": 1}, "quitar like otra vez es idempotente")
r = http("PUT", f"/api/posts/{uuid.uuid4()}/like", B["tok"]); chk(r[0] == 404 and code(r) == "post_no_encontrado", "like a una publicación inexistente -> 404")
muchos = [registrar("fan") for _ in range(12)]
with ThreadPoolExecutor(12) as ex: list(ex.map(lambda u: http("PUT", f"/api/posts/{pid}/like", u["tok"]), muchos))
chk(http("GET", f"/api/posts/{pid}", A["tok"])[1]["likeCount"] == 13, f"12 usuarios dan like a la vez (+1 previo) -> likeCount exacto: {http('GET', f'/api/posts/{pid}', A['tok'])[1]['likeCount']}")

print("--- 4. comentarios")
cm = []
for i in range(5):
    r = http("POST", f"/api/posts/{pid}/comments", (B if i % 2 == 0 else C)["tok"], {"body": f"  comentario {i}  "}); cm.append(r[1])
    time.sleep(0.01)
chk(r[0] == 201 and cm[0]["body"] == "comentario 0" and cm[0]["mine"] is True and cm[0]["author"]["username"] == B["username"], "comentar -> 201 con autor, texto recortado y mine=true")
for malo, m in (({"body": "   "}, "solo espacios"), ({"body": ""}, "vacío"), ({"body": "x" * 501}, "501 caracteres"), ({}, "sin body")):
    chk(http("POST", f"/api/posts/{pid}/comments", B["tok"], malo)[0] == 422, f"comentario inválido ({m}) -> 422")
lista = []; cur = None
while True:
    r = http("GET", f"/api/posts/{pid}/comments?limit=2" + (f"&cursor={cur}" if cur else ""), A["tok"]); lista += r[1]["items"]; cur = r[1]["nextCursor"]
    if not cur: break
chk([c["body"] for c in lista] == [f"comentario {i}" for i in range(5)] and all(c["mine"] is False for c in lista), "comentarios en orden cronológico, paginados de 2 en 2, mine=false para otro usuario")
chk(http("GET", f"/api/posts/{pid}", A["tok"])[1]["commentCount"] == 5, "commentCount = 5")
r = http("DELETE", f"/api/posts/{pid}/comments/{cm[0]['id']}", C["tok"]); chk(r[0] == 403 and code(r) == "prohibido", "carla NO puede borrar el comentario de beto -> 403", r)
r = http("DELETE", f"/api/posts/{pid}/comments/{cm[0]['id']}", B["tok"]); chk(r[0] == 204, "beto borra su propio comentario -> 204")
r = http("DELETE", f"/api/posts/{pid}/comments/{cm[1]['id']}", A["tok"]); chk(r[0] == 204, "ana (dueña de la publicación) borra el comentario de carla -> 204")
r = http("DELETE", f"/api/posts/{pid}/comments/{cm[0]['id']}", B["tok"]); chk(r[0] == 404, "borrar un comentario ya borrado -> 404")
r = http("DELETE", f"/api/posts/{posts_b[0]['id']}/comments/{cm[2]['id']}", B["tok"]); chk(r[0] == 404, "el comentario no pertenece a esa publicación -> 404")
chk(http("GET", f"/api/posts/{pid}", A["tok"])[1]["commentCount"] == 3, "commentCount = 3 tras los borrados")

print("--- 5. editar y borrar publicaciones propias")
r = http("PATCH", f"/api/posts/{pid}", B["tok"], {"caption": "hackeado"}); chk(r[0] == 403 and code(r) == "prohibido", "beto NO puede editar la publicación de ana -> 403", r)
r = http("PATCH", f"/api/posts/{pid}", A["tok"], {"caption": "  descripción nueva  "}); chk(r[0] == 200 and r[1]["caption"] == "descripción nueva", "ana edita su descripción -> 200 (sin espacios sobrantes)", r)
chk(http("PATCH", f"/api/posts/{pid}", A["tok"], {})[0] == 422 and http("PATCH", f"/api/posts/{pid}", A["tok"], {"caption": "x" * 501})[0] == 422, "editar con caption faltante o de 501 caracteres -> 422")
chk(http("PATCH", f"/api/posts/{uuid.uuid4()}", A["tok"], {"caption": "x"})[0] == 404, "editar una publicación inexistente -> 404")
r = http("DELETE", f"/api/posts/{pid}", B["tok"]); chk(r[0] == 403, "beto NO puede borrar la publicación de ana -> 403")
chk(http("GET", f"/api/posts/{pid}", A["tok"])[0] == 200, "la publicación sigue ahí tras el intento")
img_url = pa["imageUrl"]
r = http("DELETE", f"/api/posts/{pid}", A["tok"]); chk(r[0] == 204, "ana borra su publicación -> 204")
chk(http("GET", f"/api/posts/{pid}", A["tok"])[0] == 404 and http("GET", f"/api/posts/{pid}/comments", A["tok"])[0] == 404, "ya no existe (ni sus comentarios)")
chk(pid not in [p["id"] for p in http("GET", "/api/feed?limit=50", B["tok"])[1]["items"]], "desaparece del feed")
chk(http("GET", img_url)[0] in (400, 404), f"el archivo se borró de Storage ({http('GET', img_url)[0]})")
n = subprocess.run(["docker", "exec", "-i", "supabase-db", "psql", "-U", "postgres", "-d", "postgres", "-tA", "-c", f"select (select count(*) from likes where post_id='{pid}') + (select count(*) from comments where post_id='{pid}')"], capture_output=True, text=True).stdout.strip()
chk(n == "0", f"likes y comentarios cayeron en cascada ({n} restantes)")
chk(http("GET", f"/api/jobs/{ja['id']}", A["tok"])[1]["status"] == "DONE", "el procesamiento sigue en el historial de ana (borrar la publicación no borra el historial)")
r = http("POST", "/api/posts", A["tok"], {"jobId": ja["id"], "caption": "republicada"}); chk(r[0] == 201, "se puede volver a publicar ese resultado tras borrar la publicación", r)

print("--- 6. perfiles, cuadrícula y búsqueda")
r = http("GET", f"/api/users/{B['username'].upper()}", A["tok"])
chk(r[0] == 200 and r[1]["username"] == B["username"] and r[1]["postCount"] == 3 and r[1]["isMe"] is False, "GET /api/users/{username} (sin distinguir mayúsculas): postCount=3, isMe=false", r[1])
chk(http("GET", f"/api/users/{B['username']}", B["tok"])[1]["isMe"] is True, "isMe=true en el propio perfil")
chk(http("GET", "/api/users/no_existe_jamas", A["tok"])[0] == 404, "usuario inexistente -> 404")
g1 = http("GET", f"/api/users/{B['username']}/posts?limit=2", A["tok"])[1]; g2 = http("GET", f"/api/users/{B['username']}/posts?limit=2&cursor={g1['nextCursor']}", A["tok"])[1]
chk(len(g1["items"]) == 2 and len(g2["items"]) == 1 and g2["nextCursor"] is None and all(p["author"]["username"] == B["username"] for p in g1["items"] + g2["items"]), "cuadrícula del perfil: solo sus publicaciones, paginada")
PX = "q" + uuid.uuid4().hex[:6]   # prefijo único por ejecución (la base conserva usuarios de corridas anteriores)
u_ = registrar("zq", PX + "_" + uuid.uuid4().hex[:4]); u2 = registrar("zq", PX + "a" + uuid.uuid4().hex[:4])
r = http("GET", f"/api/users?q={PX}_", A["tok"])
chk([u["username"] for u in r[1]] == [u_["username"]], "buscar 'prefijo_' encuentra solo el usuario con guion bajo (el _ no actúa como comodín)", r[1])
chk(len(http("GET", f"/api/users?q={PX}", A["tok"])[1]) == 2, "buscar por prefijo encuentra ambos")
chk(http("GET", "/api/users?q=%25", A["tok"])[1] == [], "buscar '%' no devuelve a todos (comodín escapado)")
r = http("GET", "/api/users?q=%27%20or%201%3D1%20--", A["tok"]); chk(r[0] == 200 and r[1] == [], "intento de inyección SQL en la búsqueda: respuesta vacía, sin error")
chk(http("GET", "/api/users?q=", A["tok"])[0] == 422 and http("GET", "/api/users?q=" + "a" * 31, A["tok"])[0] == 422, "q vacío o de más de 30 caracteres -> 422")

print("--- 7. foto de perfil")
png = magick("-size", "64x64", "xc:#003976", "png:-")
c, ct = multipart({}, ("a.png", png, "image/png")); r = http("PUT", "/api/me/avatar", A["tok"], c, ct, raw=True)
chk(r[0] == 200 and r[1]["avatarUrl"], "subir foto de perfil -> 200 con avatarUrl", r)
av1 = r[1]["avatarUrl"]; chk(http("GET", av1)[0] == 200, "la foto de perfil es pública")
pnew = publicar(A, "con avatar")[0]
chk(pnew["author"]["avatarUrl"] == av1, "el avatar aparece en el autor de sus publicaciones")
c, ct = multipart({}, ("b.jpg", imagen("red-blue", 64, 64), "image/jpeg")); r = http("PUT", "/api/me/avatar", A["tok"], c, ct, raw=True)
chk(r[0] == 200 and r[1]["avatarUrl"] != av1 and http("GET", av1)[0] in (400, 404) and http("GET", r[1]["avatarUrl"])[0] == 200, "reemplazar la foto: la nueva funciona y la anterior se borra de Storage")
for nombre, datos, mime, est in (("GIF", magick("-size", "10x10", "xc:red", "gif:-"), "image/gif", 415), ("BMP", magick("-size", "10x10", "xc:red", "bmp:-"), "image/bmp", 415),
                                 ("vacía", b"", "image/png", 400), ("3 MB", b"\x89PNG\r\n\x1a\n" + os.urandom(3 * 1024 * 1024), "image/png", 413)):
    c, ct = multipart({}, ("x", datos, mime)); r = http("PUT", "/api/me/avatar", A["tok"], c, ct, raw=True)
    chk(r[0] == est, f"foto de perfil {nombre} -> {r[0]} ({code(r)})", r)
r = http("DELETE", "/api/me/avatar", A["tok"]); chk(r[0] == 200 and r[1]["avatarUrl"] is None, "quitar la foto de perfil -> avatarUrl null")
chk(http("GET", "/api/me", A["tok"])[1]["avatarUrl"] is None, "GET /api/me refleja el cambio")

print("--- 8. seguridad")
for m, p in (("GET", "/api/feed"), ("POST", "/api/posts"), ("GET", f"/api/posts/{uuid.uuid4()}"), ("PUT", f"/api/posts/{uuid.uuid4()}/like"), ("GET", "/api/users?q=a"), ("PUT", "/api/me/avatar")):
    chk(http(m, p)[0] == 401, f"{m} {p.split('?')[0]} sin token -> 401")
chk(http("GET", "/api/feed", "token.falso.xx")[0] == 401, "token falso -> 401")
r = http("GET", "/api/posts/no-es-uuid", A["tok"]); chk(r[0] == 422, "id con formato inválido -> 422")
print("--- 9. remix (aplicar un filtro sobre la foto de otra publicación)")


def remixear(u, post_id, filtro="sobel", extra=None):
    c, ct = multipart({"filter": filtro, "sourcePostId": post_id, **(extra or {})})
    r = http("POST", "/api/jobs", u["tok"], c, ct, raw=True)
    if r[0] != 202: return r, None
    for _ in range(200):
        d = http("GET", "/api/jobs/" + r[1]["id"], u["tok"])[1]
        if d["status"] in ("DONE", "FAILED", "REJECTED"): return r, d
        time.sleep(0.05)


def publicar_remix(u, post_id, caption="", filtro="sobel"):
    r, j = remixear(u, post_id, filtro)
    assert r[0] == 202 and j["status"] == "DONE", (r, j)
    p = http("POST", "/api/posts", u["tok"], {"jobId": j["id"], "caption": caption})
    assert p[0] == 201, p
    return p[1], j


raiz, _ = publicar(A, "foto original", filtro="ups")
chk(raiz["remixOf"] is None and raiz["remixCount"] == 0, "una publicación normal no es remix y empieza con 0 remixes", raiz)
r, jr = remixear(B, raiz["id"], "sobel")
chk(r[0] == 202 and jr["status"] == "DONE" and jr["resultUrl"], "POST /api/jobs con sourcePostId (sin subir archivo) -> 202 y termina DONE", r)
chk((jr["metrics"]["width"], jr["metrics"]["height"]) == (400, 300), "el remix procesa la foto de la publicación (mismas dimensiones 400x300)")
hijo = http("POST", "/api/posts", B["tok"], {"jobId": jr["id"], "caption": "mi versión"})[1]
chk(hijo["remixOf"] and hijo["remixOf"]["postId"] == raiz["id"] and hijo["remixOf"]["username"] == A["username"] and hijo["remixOf"]["userId"] == A["id"],
    "el remix publicado dice de quién viene (remixOf: post, usuario y username del original)", hijo)
chk(hijo["filter"] == "sobel" and hijo["author"]["username"] == B["username"], "el remix tiene su propio filtro y su propio autor")
chk(http("GET", "/api/posts/" + raiz["id"], C["tok"])[1]["remixCount"] == 1, "la publicación original cuenta 1 remix")
nieto, _ = publicar_remix(C, hijo["id"], "remix del remix", "sepia")
cadena = http("GET", f"/api/posts/{nieto['id']}/chain", C["tok"])
chk(cadena[0] == 200 and [p["id"] for p in cadena[1]] == [raiz["id"], hijo["id"], nieto["id"]], "GET /chain devuelve raíz -> remix -> remix del remix en orden", cadena[1])
chk(cadena[1][0]["remixOf"] is None and cadena[1][2]["mine"] is True, "la raíz no tiene origen y 'mine' se calcula para quien consulta")
rm = http("GET", f"/api/posts/{raiz['id']}/remixes", C["tok"])
chk(rm[0] == 200 and [p["id"] for p in rm[1]["items"]] == [hijo["id"]], "GET /remixes lista solo los remixes DIRECTOS de la original", rm[1])
extra = [publicar_remix(C, raiz["id"], f"otro {i}", "media")[0]["id"] for i in range(2)]
pg1 = http("GET", f"/api/posts/{raiz['id']}/remixes?limit=2", A["tok"])
pg2 = http("GET", f"/api/posts/{raiz['id']}/remixes?limit=2&cursor={pg1[1]['nextCursor']}", A["tok"]) if pg1[1]["nextCursor"] else (0, {"items": []})
vistos = [p["id"] for p in pg1[1]["items"] + pg2[1]["items"]]
chk(len(vistos) == 3 and len(set(vistos)) == 3 and set(vistos) == {hijo["id"], *extra}, "los remixes paginan por cursor sin repetir ni omitir", vistos)
feed_ids = {p["id"]: p for p in http("GET", "/api/feed?limit=50", A["tok"])[1]["items"]}
chk(feed_ids.get(hijo["id"], {}).get("remixOf", {}).get("postId") == raiz["id"] and feed_ids.get(raiz["id"], {}).get("remixCount") == 3, "el feed ya trae remixOf y remixCount")
imgs = http("GET", raiz["imageUrl"])[1], http("GET", hijo["imageUrl"])[1]
chk(imgs[0] != imgs[1] and len(imgs[1]) > 1000, "la imagen del remix es distinta a la original (el filtro se aplicó)")
r = http("GET", f"/api/posts/{uuid.uuid4()}/remixes", A["tok"]); chk(r[0] == 404, "remixes de una publicación inexistente -> 404")
r = http("GET", f"/api/posts/{uuid.uuid4()}/chain", A["tok"]); chk(r[0] == 404, "chain de una publicación inexistente -> 404")
r, _ = remixear(B, str(uuid.uuid4())); chk(r[0] == 404 and code(r) == "post_no_encontrado", "remixear una publicación inexistente -> 404 post_no_encontrado", r)
r, _ = remixear(B, "no-es-uuid"); chk(r[0] == 422 and code(r) == "post_invalido", "sourcePostId inválido -> 422 post_invalido", r)
c, ct = multipart({"filter": "sobel", "sourcePostId": raiz["id"]}, ("f.jpg", imagen(), "image/jpeg")); r = http("POST", "/api/jobs", B["tok"], c, ct, raw=True)
chk(r[0] == 422 and code(r) == "origen_ambiguo", "imagen Y sourcePostId a la vez -> 422 origen_ambiguo", r)
c, ct = multipart({"filter": "sobel"}); r = http("POST", "/api/jobs", B["tok"], c, ct, raw=True)
chk(r[0] == 422, "sin imagen ni sourcePostId -> 422", r)
r, _ = remixear(B, raiz["id"], "no_existe"); chk(r[0] == 422 and code(r) == "filtro_desconocido", "remix con filtro desconocido -> 422", r)
jn = procesar(B)
falso = http("POST", "/api/posts", B["tok"], {"jobId": jn["id"], "caption": "x", "parentPostId": raiz["id"]})
chk(falso[0] == 201 and falso[1]["remixOf"] is None, "el cliente no puede falsificar el origen: parentPostId en el cuerpo se ignora", falso[1])
rid = str(uuid.uuid4()); k = f"remix-{rid[:12]}"
c, ct = multipart({"filter": "sobel", "sourcePostId": raiz["id"]})
h = {"Authorization": "Bearer " + A["tok"], "Content-Type": ct, "Idempotency-Key": k}
r1 = urllib.request.urlopen(urllib.request.Request(API + "/api/jobs", data=c, method="POST", headers=h), timeout=60)
try: r2 = urllib.request.urlopen(urllib.request.Request(API + "/api/jobs", data=c, method="POST", headers=h), timeout=60).status
except urllib.error.HTTPError as e: r2 = e.code
chk(r1.status == 202 and r2 == 200, f"Idempotency-Key también protege los remixes (reenvío -> 200, no se procesa de nuevo): {r1.status}/{r2}")
http("DELETE", f"/api/posts/{raiz['id']}", A["tok"])
hijo2 = http("GET", "/api/posts/" + hijo["id"], B["tok"])
chk(hijo2[0] == 200 and hijo2[1]["remixOf"] is None, "si se borra la original, el remix sigue existiendo como publicación propia (remixOf null)", hijo2[1])
chk(http("GET", f"/api/posts/{nieto['id']}/chain", C["tok"])[1][0]["id"] == hijo["id"], "la cadena del nieto ahora empieza en el remix superviviente")

print(f"== fallos: {FAILS}")
sys.exit(1 if FAILS else 0)
