#!/usr/bin/env python3
"""Prueba de Supabase Realtime por WebSocket (protocolo Phoenix) con el stack real.

Verifica que la app podrá recibir en vivo: estado de sus procesamientos, likes, comentarios y publicaciones; que los
filtros funcionan; que RLS impide recibir datos ajenos o sin sesión; y que tras reconectar se siguen recibiendo eventos.
Requiere:  ~/dev/tools/pyenv/bin/pip install websockets      Uso:  ~/dev/tools/pyenv/bin/python scripts/e2e_realtime.py
"""
import asyncio, json, os, subprocess, sys, time, urllib.request, urllib.error, uuid
import websockets

API = os.environ.get("API", "http://localhost:8080")
SB = os.environ.get("SUPABASE", "http://localhost:8080/supabase")   # a través de nginx, como la app
ANON = [l.split("=", 1)[1].strip() for l in open(os.path.join(os.path.dirname(__file__), "..", "supabase", ".env")) if l.startswith("ANON_KEY=")][0]
FAILS = 0
LAT = []


def ok(m, d=""): print("PASS ", m)


def bad(m, d=""):
    global FAILS
    FAILS += 1
    print("FAIL ", m, "->", d)


def http(method, url, headers=None, body=None):
    req = urllib.request.Request(url, data=body, method=method, headers=headers or {})
    try:
        with urllib.request.urlopen(req, timeout=60) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, e.read()


def sql(q):
    r = subprocess.run(["docker", "exec", "-i", "supabase-db", "psql", "-U", "postgres", "-d", "postgres", "-tA", "-c", q], capture_output=True, text=True)
    return r.stdout.strip()


def registrar(nombre):
    n = uuid.uuid4().hex[:8]
    s, b = http("POST", API + "/api/auth/register", {"Content-Type": "application/json"},
                json.dumps({"email": f"{nombre}{n}@test.local", "password": "Prueba12345!", "username": f"{nombre}{n}"}).encode())
    d = json.loads(b)
    return d["accessToken"], d["user"]["id"]


def api(metodo, ruta, tok, cuerpo=None):
    """Llamada al BACKEND (así escribirá la app). Devuelve (estado, json|None)."""
    h = {"Authorization": "Bearer " + tok}
    data = None
    if cuerpo is not None:
        h["Content-Type"] = "application/json"; data = json.dumps(cuerpo).encode()
    s, b = http(metodo, API + ruta, h, data)
    try: return s, json.loads(b) if b else None
    except Exception: return s, None


def procesar_y_publicar(tok, caption="", publicar=True):
    """Procesa una imagen con la GPU (backend) y, si se pide, la publica. Devuelve (job_id, post_id|None)."""
    img = subprocess.run(["magick", "-size", "400x300", "gradient:red-blue", "jpg:-"], capture_output=True).stdout
    b = "----rt" + uuid.uuid4().hex
    cuerpo = (f'--{b}\r\nContent-Disposition: form-data; name="filter"\r\n\r\nsepia\r\n--{b}\r\nContent-Disposition: form-data; name="image"; filename="x.jpg"\r\nContent-Type: image/jpeg\r\n\r\n').encode() + img + f"\r\n--{b}--\r\n".encode()
    s, rb = http("POST", API + "/api/jobs", {"Authorization": "Bearer " + tok, "Content-Type": f"multipart/form-data; boundary={b}"}, cuerpo)
    jid = json.loads(rb)["id"]
    for _ in range(100):
        st, d = api("GET", f"/api/jobs/{jid}", tok)
        if d["status"] in ("DONE", "FAILED", "REJECTED"): break
        time.sleep(0.1)
    if not publicar: return jid, None
    st, d = api("POST", "/api/posts", tok, {"jobId": jid, "caption": caption})
    return jid, d["id"]


def rest(metodo, ruta, tok, cuerpo=None):
    h = {"apikey": ANON, "Authorization": "Bearer " + tok, "Content-Type": "application/json", "Prefer": "return=representation"}
    return http(metodo, f"{SB}/rest/v1/{ruta}", h, json.dumps(cuerpo).encode() if cuerpo is not None else None)


class Canal:
    """Una conexión Realtime con suscripciones postgres_changes."""

    def __init__(self, nombre, token, cambios):
        self.nombre, self.token, self.cambios = nombre, token, cambios
        self.eventos, self.respuesta, self.ws, self.tareas, self.ref = [], None, None, [], 0
        self.suscrito = False   # Realtime confirma con un mensaje `system` ("Subscribed to PostgreSQL") DESPUÉS de responder al join

    async def conectar(self):
        self.ws = await websockets.connect(f"{SB.replace('http', 'ws')}/realtime/v1/websocket?apikey={ANON}&vsn=1.0.0", max_size=None)
        self.ref = 1
        await self.ws.send(json.dumps({"topic": f"realtime:{self.nombre}", "event": "phx_join", "ref": "1", "join_ref": "1", "payload": {
            "config": {"broadcast": {"ack": False, "self": False}, "presence": {"key": ""}, "postgres_changes": self.cambios, "private": False},
            "access_token": self.token}}))
        self.tareas = [asyncio.create_task(self._leer()), asyncio.create_task(self._latido())]
        for _ in range(100):
            if self.respuesta is not None: break
            await asyncio.sleep(0.05)
        if self.respuesta and self.respuesta.get("status") == "ok":
            for _ in range(200):   # hasta 10 s: no se puede confiar en recibir cambios antes de esta confirmación
                if self.suscrito: break
                await asyncio.sleep(0.05)
        return self.respuesta

    async def _leer(self):
        try:
            async for m in self.ws:
                d = json.loads(m)
                if d["event"] == "phx_reply" and d.get("ref") == "1": self.respuesta = d["payload"]
                elif d["event"] == "postgres_changes": self.eventos.append((time.time(), d["payload"]["data"]))
                elif d["event"] == "system":
                    pl = d["payload"]
                    if pl.get("status") == "error": self.respuesta = self.respuesta or {"status": "error", "response": pl}
                    elif pl.get("extension") == "postgres_changes" and pl.get("status") == "ok": self.suscrito = True
        except Exception:
            pass

    async def _latido(self):
        while True:
            await asyncio.sleep(20)
            self.ref += 1
            try: await self.ws.send(json.dumps({"topic": "phoenix", "event": "heartbeat", "payload": {}, "ref": str(self.ref)}))
            except Exception: return

    async def esperar(self, pred, limite=6.0):
        t0 = time.time()
        while time.time() - t0 < limite:
            for t, e in self.eventos:
                if pred(e): return t, e
            await asyncio.sleep(0.02)
        return None

    def ninguno(self, pred): return not any(pred(e) for _, e in self.eventos)

    async def cerrar(self):
        for t in self.tareas: t.cancel()
        if self.ws: await self.ws.close()


def cambio(tabla, filtro=None):
    c = {"event": "*", "schema": "public", "table": tabla}
    if filtro: c["filter"] = filtro
    return c


async def main():
    TA, A = registrar("ana"); TB, B = registrar("beto"); TC, C = registrar("carla")
    # dos publicaciones de A creadas por el backend (procesamiento real en GPU + publicación)
    J, P = procesar_y_publicar(TA, "hola")
    J2, P2 = procesar_y_publicar(TA, "otra")

    print("--- suscripciones (JWT de cada usuario)")
    ca = Canal("a", TA, [cambio("processing_jobs", f"user_id=eq.{A}"), cambio("likes", f"post_id=eq.{P}"), cambio("comments", f"post_id=eq.{P}"), cambio("posts")])
    cb = Canal("b", TB, [cambio("processing_jobs", f"user_id=eq.{B}"), cambio("likes", f"post_id=eq.{P}"), cambio("comments", f"post_id=eq.{P}"), cambio("posts")])
    cc = Canal("c", TC, [cambio("processing_jobs", f"user_id=eq.{A}"), cambio("likes"), cambio("comments")])     # C intenta espiar los jobs de A
    cd = Canal("d", ANON, [cambio("likes"), cambio("comments"), cambio("posts")])                                  # sin sesión: solo la anon key
    for c in (ca, cb, cc, cd):
        r = await c.conectar()
        (ok if r and r.get("status") == "ok" else bad)(f"canal {c.nombre.upper()} suscrito", r)
    (ok if all(c.suscrito for c in (ca, cb, cc, cd)) else bad)("Realtime confirmó la suscripción a Postgres en los 4 canales (mensaje system 'Subscribed to PostgreSQL')")

    print("--- 0. el feed en vivo: una publicación nueva llega a los demás")
    jid_pub, _ = procesar_y_publicar(TA, publicar=False)
    t0 = time.time()
    st, nuevo = await asyncio.to_thread(api, "POST", "/api/posts", TA, {"jobId": jid_pub, "caption": "recién publicada"})
    NP = nuevo["id"]
    r = await cb.esperar(lambda e: e["table"] == "posts" and e["type"] == "INSERT" and e["record"].get("id") == NP)
    (ok if r and r[1]["record"]["user_id"] == A else bad)(f"B ve en vivo la publicación nueva de A (INSERT en posts) en {1000*(r[0]-t0):.0f} ms" if r else "B ve la publicación nueva", cb.eventos[-3:])
    if r: LAT.append(("publicación", 1000 * (r[0] - t0)))

    print("--- 1. procesamiento: el dueño recibe el estado en vivo")
    import io
    png = subprocess.run(["magick", "-size", "800x600", "gradient:red-blue", "jpg:-"], capture_output=True).stdout
    b = "----rt" + uuid.uuid4().hex
    cuerpo = (f'--{b}\r\nContent-Disposition: form-data; name="filter"\r\n\r\nsepia\r\n--{b}\r\nContent-Disposition: form-data; name="image"; filename="x.jpg"\r\nContent-Type: image/jpeg\r\n\r\n').encode() + png + f"\r\n--{b}--\r\n".encode()
    t0 = time.time()
    s, rb = await asyncio.to_thread(http, "POST", API + "/api/jobs", {"Authorization": "Bearer " + TA, "Content-Type": f"multipart/form-data; boundary={b}"}, cuerpo)
    jid = json.loads(rb)["id"]
    ins = await ca.esperar(lambda e: e["table"] == "processing_jobs" and e["type"] == "INSERT" and e["record"]["id"] == jid)
    (ok if ins else bad)(f"A recibe INSERT del job (PENDING) en {1000*(ins[0]-t0):.0f} ms" if ins else "A recibe INSERT del job", [(e["table"], e["type"], e.get("record", {}).get("id"), e.get("record", {}).get("status")) for _, e in ca.eventos if e["table"] == "processing_jobs"] + [("job buscado", jid)])
    done = await ca.esperar(lambda e: e["table"] == "processing_jobs" and e["type"] == "UPDATE" and e["record"]["id"] == jid and e["record"]["status"] == "DONE")
    (ok if done else bad)(f"A recibe UPDATE a DONE en {1000*(done[0]-t0):.0f} ms (con result_path)" if done else "A recibe UPDATE a DONE", done)
    if done: LAT.append(("job DONE", 1000 * (done[0] - t0)))
    await asyncio.sleep(2)
    (ok if cc.ninguno(lambda e: e["table"] == "processing_jobs") else bad)("C (otro usuario) NO recibe los jobs de A aunque filtre por su user_id (RLS)", cc.eventos)
    (ok if cb.ninguno(lambda e: e["table"] == "processing_jobs") else bad)("B tampoco recibe los jobs de A")

    print("--- 2. likes y comentarios en vivo entre dos sesiones")
    t0 = time.time()
    s, rb = await asyncio.to_thread(api, "PUT", f"/api/posts/{P}/like", TB)
    (ok if s == 200 and rb["liked"] else bad)(f"B da like por la API del backend (HTTP {s})", rb)
    pred = lambda e: e["table"] == "likes" and e["type"] == "INSERT" and e["record"]["post_id"] == P and e["record"]["user_id"] == B
    for c, n in ((ca, "A (dueña del post)"), (cb, "B (quien dio like)")):
        r = await c.esperar(pred)
        (ok if r else bad)(f"{n} recibe el INSERT de like en {1000*(r[0]-t0):.0f} ms" if r else f"{n} recibe el like", c.eventos)
        if r and c is ca: LAT.append(("like", 1000 * (r[0] - t0)))
    r = await cc.esperar(pred)
    (ok if r else bad)("C (suscrito a todos los likes) también lo recibe: los likes son públicos entre usuarios autenticados")
    fuga = [e for _, e in cd.eventos if e.get("record")]
    (ok if not fuga and all("401" in str(e.get("errors")) for _, e in cd.eventos) else bad)(
        f"D (solo anon key, sin sesión) no recibe NINGÚN dato: RLS la bloquea ({len(cd.eventos)} aviso(s) 'Error 401: Unauthorized' con record vacío)", cd.eventos)

    t0 = time.time()
    s, rb = await asyncio.to_thread(api, "POST", f"/api/posts/{P}/comments", TB, {"body": "qué bonito efecto"})
    cid = rb["id"] if s == 201 else None
    pred = lambda e: e["table"] == "comments" and e["type"] == "INSERT" and e["record"].get("body") == "qué bonito efecto"
    r = await ca.esperar(pred)
    (ok if r else bad)(f"A recibe el comentario de B con su texto en {1000*(r[0]-t0):.0f} ms" if r else "A recibe el comentario", ca.eventos)
    if r: LAT.append(("comentario", 1000 * (r[0] - t0)))
    (ok if await cb.esperar(pred) else bad)("B recibe su propio comentario (confirmación en vivo)")

    print("--- 3. filtros: un comentario en OTRA publicación no llega a quien filtra por la suya")
    s, rb = await asyncio.to_thread(api, "POST", f"/api/posts/{P2}/comments", TB, {"body": "en otro post"})
    await asyncio.sleep(2.5)
    (ok if ca.ninguno(lambda e: e["table"] == "comments" and e["record"].get("body") == "en otro post") else bad)("A (filtro post_id=P) no recibe comentarios de P2")
    (ok if await cc.esperar(lambda e: e["table"] == "comments" and e["record"].get("body") == "en otro post", 3) else bad)("C (sin filtro) sí los recibe")

    print("--- 4. quitar like, editar y borrar")
    s, rb = await asyncio.to_thread(api, "DELETE", f"/api/posts/{P}/like", TB)
    r = await ca.esperar(lambda e: e["table"] == "likes" and e["type"] == "DELETE")
    (ok if r and r[1]["old_record"].get("post_id") == P and r[1]["old_record"].get("user_id") == B else bad)("A recibe el DELETE del like con old_record (post_id y user_id gracias a REPLICA IDENTITY FULL)", r)
    s, rb = await asyncio.to_thread(api, "PATCH", f"/api/posts/{P}", TA, {"caption": "editado en vivo"})
    r = await cb.esperar(lambda e: e["table"] == "posts" and e["type"] == "UPDATE" and e["record"].get("caption") == "editado en vivo")
    (ok if r else bad)("B ve en vivo que A editó la descripción de su publicación")
    s, rb = await asyncio.to_thread(api, "DELETE", f"/api/posts/{P}/comments/{cid}", TA)   # la dueña modera el comentario
    r = await cb.esperar(lambda e: e["table"] == "comments" and e["type"] == "DELETE")
    (ok if r else bad)("B ve en vivo que A borró el comentario de su publicación")

    s, _ = await asyncio.to_thread(api, "DELETE", f"/api/posts/{NP}", TA)
    r = await cb.esperar(lambda e: e["table"] == "posts" and e["type"] == "DELETE" and e["old_record"].get("id") == NP)
    (ok if s == 204 and r else bad)("B ve en vivo que A borró una publicación (DELETE en posts con old_record.id)", s)

    print("--- 5. seguridad de la conexión")
    mal = Canal("x", "token.invalido.aqui", [cambio("likes")])
    r = await mal.conectar()
    (ok if not r or r.get("status") != "ok" else bad)(f"un JWT inválido no puede suscribirse -> {str(r)[:90]}", r)
    await mal.cerrar()

    print("--- 6. reconexión: tras caer la conexión se vuelve a recibir")
    await cb.cerrar()
    cb2 = Canal("b2", TB, [cambio("likes", f"post_id=eq.{P}")])
    r = await cb2.conectar()
    await asyncio.to_thread(api, "PUT", f"/api/posts/{P}/like", TC)
    got = await cb2.esperar(lambda e: e["table"] == "likes" and e["record"]["user_id"] == C)
    (ok if r and r.get("status") == "ok" and got else bad)("B reconecta y recibe el like de C")

    print("--- latencias (acción HTTP -> evento en el WebSocket)")
    for n, ms in LAT: print(f"      {n:<12} {ms:6.0f} ms")
    for c in (ca, cc, cd, cb2): await c.cerrar()
    for pid in (P, P2): await asyncio.to_thread(api, "DELETE", f"/api/posts/{pid}", TA)
    print(f"== fallos: {FAILS}")
    return FAILS


sys.exit(1 if asyncio.run(main()) else 0)
