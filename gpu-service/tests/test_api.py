"""API REST del servicio GPU: flujo, validación, aislamiento, cola, fallos, recuperación y registros.
Todas las pruebas usan el hilo GPU real y kernels reales; solo la prueba de cola añade un retardo
artificial ANTES de lanzar el kernel para poder llenar la cola de forma determinista."""

import io
import json
import logging
import time
import uuid
from concurrent.futures import ThreadPoolExecutor

import pytest
from PIL import Image

from app import config
from app.gpu.motor import ErrorProcesamiento, MemoriaGPUInsuficiente, MotorGPU, SinGPU
from conftest import USER_A, USER_B, enviar, esperar, imagen_bytes

pytestmark = pytest.mark.gpu
FILTROS = ["media", "nitidez", "laplaciano", "sobel", "sepia", "ups"]


class MotorLento(MotorGPU):
    def __init__(self, retardo):
        super().__init__(0)
        self.retardo = retardo

    def procesar(self, *a, **k):
        time.sleep(self.retardo)
        return super().procesar(*a, **k)


class MotorFalla(MotorGPU):
    """Falla en `sobel` como si la VRAM se agotara; el resto funciona."""

    def procesar(self, rgb, ancho, alto, filtro, *a, **k):
        if filtro == "sobel":
            raise MemoriaGPUInsuficiente("VRAM agotada (inyectada en la prueba)")
        return super().procesar(rgb, ancho, alto, filtro, *a, **k)


class MotorSinGPU(MotorGPU):
    def iniciar(self):
        raise SinGPU("CUDA no pudo inicializarse: prueba sin GPU")


def centro(png: bytes):
    im = Image.open(io.BytesIO(png)).convert("RGB")
    return im.size, im.getpixel((im.width // 2, im.height // 2))


# --------------------------------------------------------------------------------------- flujo y métricas
def test_health_y_catalogo(servicio):
    c = servicio()
    h = c.get("/health").json()
    assert h["status"] == "ok" and "3060" in h["gpu"]["nombre"] and h["queue"]["capacity"] == config.TAMANO_COLA
    assert {f["code"] for f in c.get("/filters").json()} == set(FILTROS)


def test_monitor_estado_sin_datos_de_usuario(servicio):
    c = servicio()
    vacio = c.get("/monitor/estado").json()
    assert vacio["available"] and vacio["recent"] == [] and vacio["queue"]["capacity"] == config.TAMANO_COLA
    assert vacio["counters"] == {"processed": 0, "failed": 0, "rejected": 0}
    jid = str(uuid.uuid4())
    assert enviar(c, USER_A, imagen_bytes((90, 90, 90), 100, 80), "sobel", job_id=jid).status_code == 200
    c.delete(f"/jobs/{jid}", headers={"X-User-Id": USER_A})   # el backend borra el trabajo al recogerlo
    d = c.get("/monitor/estado").json()
    assert d["counters"]["processed"] == 1 and len(d["recent"]) == 1
    r = d["recent"][0]
    assert r["filter"] == "sobel" and r["status"] == "DONE" and r["kernel_ms"] > 0 and (r["width"], r["height"]) == (100, 80)
    assert USER_A not in str(d) and jid not in str(d)   # nada que identifique a un usuario ni a un trabajo


@pytest.mark.parametrize("filtro", FILTROS)
def test_flujo_completo_por_filtro_con_metricas(servicio, filtro):
    c = servicio()
    jid = str(uuid.uuid4())
    r = enviar(c, USER_A, imagen_bytes((90, 90, 90), 100, 80), filtro, job_id=jid)
    assert r.status_code == 200, r.text
    d = r.json()
    m = d["metrics"]
    assert d["status"] == "DONE" and d["job_id"] == jid and d["user_id"] == USER_A and m["status"] == "DONE"
    assert m["launched"] is True and m["unit"] == "ms" and m["kernel_ms"] > 0 and m["queue_wait_ms"] >= 0
    assert m["total_threads"] == m["grid_x"] * m["grid_y"] * m["block_x"] * m["block_y"] > 0
    assert (m["width"], m["height"], m["block_x"]) == (100, 80, 256)
    assert m["grid_y"] == (3 if filtro in ("media", "nitidez", "laplaciano", "sobel") else 1)
    assert m["kernels"][1] in ("convolucionGPU", "sobelGPU", "sepiaGPU", "upsGPU")
    res = c.get(d["result_url"], headers={"X-User-Id": USER_A})
    assert res.status_code == 200 and res.headers["content-type"] == "image/png"
    assert centro(res.content)[0] == (100, 80)


def test_valores_conocidos_a_traves_de_la_api(servicio):
    c = servicio()
    d = enviar(c, USER_A, imagen_bytes((90, 90, 90), 30, 30), "media", {"mask": 3}).json()
    assert centro(c.get(d["result_url"], headers={"X-User-Id": USER_A}).content)[1] == (90, 90, 90)
    d = enviar(c, USER_A, imagen_bytes((100, 100, 100), 30, 30), "sepia").json()
    assert centro(c.get(d["result_url"], headers={"X-User-Id": USER_A}).content)[1] == (135, 120, 93)


def test_consulta_posterior_sin_espera(servicio):
    c = servicio()
    r = enviar(c, USER_A, imagen_bytes(), "nitidez", wait=0)
    assert r.status_code in (200, 202) and r.headers["location"] == f"/jobs/{r.json()['job_id']}"
    assert esperar(c, USER_A, r.json()["job_id"])["status"] == "DONE"


def test_espera_larga_en_get(servicio):
    c = servicio(MotorLento(0.5))
    r = enviar(c, USER_A, imagen_bytes(), "sepia", wait=0)
    jid = r.json()["job_id"]
    t0 = time.time()
    d = c.get(f"/jobs/{jid}?wait_s=10", headers={"X-User-Id": USER_A}).json()
    assert d["status"] == "DONE" and 0.3 < time.time() - t0 < 5     # retuvo la respuesta hasta terminar
    t0 = time.time()
    r2 = enviar(c, USER_A, imagen_bytes(), "sepia", wait=0)
    corto = c.get(f"/jobs/{r2.json()['job_id']}?wait_s=0.1", headers={"X-User-Id": USER_A}).json()
    assert corto["status"] in ("PENDING", "RUNNING") and time.time() - t0 < 0.45   # vence la espera sin terminar


def test_salida_jpeg(servicio):
    c = servicio()
    d = enviar(c, USER_A, imagen_bytes(), "sepia", output="jpeg").json()
    res = c.get(d["result_url"], headers={"X-User-Id": USER_A})
    assert res.headers["content-type"] == "image/jpeg" and Image.open(io.BytesIO(res.content)).format == "JPEG"


def test_png_con_transparencia_y_formatos_de_entrada(servicio):
    c = servicio()
    rgba = io.BytesIO()
    Image.new("RGBA", (20, 20), (255, 0, 0, 0)).save(rgba, "PNG")     # totalmente transparente
    d = enviar(c, USER_A, rgba.getvalue(), "media", {"mask": 3}).json()
    assert d["status"] == "DONE"
    px = centro(c.get(d["result_url"], headers={"X-User-Id": USER_A}).content)[1]
    # transparente sobre blanco = 255; la media en float32 da 254.99998 y la visualización trunca (como la práctica 02)
    assert all(254 <= v <= 255 for v in px), px
    for fmt, mime in (("JPEG", "image/jpeg"), ("BMP", "image/bmp")):
        assert enviar(c, USER_A, imagen_bytes(formato=fmt), "media", nombre="x." + fmt.lower(), mime=mime).json()["status"] == "DONE"


# --------------------------------------------------------------------------------------- entradas inválidas
def test_entradas_invalidas_y_continuidad_del_servicio(servicio, monkeypatch):
    c = servicio()
    gif = io.BytesIO()
    Image.new("RGB", (10, 10)).save(gif, "GIF")
    casos = [
        ("texto renombrado como .png", dict(datos=b"esto no es una imagen", nombre="a.png"), 400, "archivo_invalido"),
        ("archivo vacío", dict(datos=b""), 400, "archivo_invalido"),
        ("PNG truncado", dict(datos=imagen_bytes()[:40]), 400, "archivo_invalido"),
        ("GIF (formato no soportado)", dict(datos=gif.getvalue(), nombre="a.png"), 415, "formato_no_soportado"),
        ("2x2 (menor al mínimo)", dict(datos=imagen_bytes(ancho=2, alto=2)), 422, "dimensiones_invalidas"),
        ("filtro desconocido", dict(datos=imagen_bytes(), filtro="blur9000"), 422, "filtro_desconocido"),
        ("máscara no permitida", dict(datos=imagen_bytes(), params={"mask": 5}), 422, "parametros_invalidos"),
        ("intensidad fuera de rango", dict(datos=imagen_bytes(), filtro="ups", params={"intensity": 2}), 422, "parametros_invalidos"),
        ("parámetro extra", dict(datos=imagen_bytes(), filtro="nitidez", params={"x": 1}), 422, "parametros_invalidos"),
        ("hilos no permitidos", dict(datos=imagen_bytes(), threads=300), 422, "parametros_invalidos"),
        ("salida no permitida", dict(datos=imagen_bytes(), output="gif"), 422, "parametros_invalidos"),
        ("job_id inválido", dict(datos=imagen_bytes(), job_id="no-uuid"), 422, "job_id_invalido"),
    ]
    for nombre, kw, http, codigo in casos:
        datos = kw.pop("datos")
        r = enviar(c, USER_A, datos, kw.pop("filtro", "media"), **kw)
        assert (r.status_code, r.json()["error"]["code"]) == (http, codigo), (nombre, r.text)
        assert r.json()["error"]["message"]
    # imagen que supera los límites (pixeles / lado / bytes)
    monkeypatch.setattr(config, "MAX_PIXELES", 1000)
    r = enviar(c, USER_A, imagen_bytes(ancho=64, alto=48))
    assert (r.status_code, r.json()["error"]["code"]) == (413, "imagen_demasiado_grande")
    monkeypatch.setattr(config, "MAX_PIXELES", 16_000_000)
    monkeypatch.setattr(config, "MAX_LADO", 50)
    assert enviar(c, USER_A, imagen_bytes(ancho=64, alto=48)).status_code == 413
    monkeypatch.setattr(config, "MAX_LADO", 6000)
    monkeypatch.setattr(config, "MAX_UPLOAD_BYTES", 100)
    r = enviar(c, USER_A, imagen_bytes(ancho=200, alto=200))
    assert (r.status_code, r.json()["error"]["code"]) == (413, "archivo_demasiado_grande")
    monkeypatch.setattr(config, "MAX_UPLOAD_BYTES", 16 * 2**20)
    # sin usuario / sin archivo / sin filtro
    assert enviar(c, None, imagen_bytes()).json()["error"]["code"] == "user_id_invalido"
    assert c.post("/jobs", data={"filter": "media"}, headers={"X-User-Id": USER_A}).json()["error"]["code"] == "falta_archivo"
    # tras todos los errores el servicio sigue sano y atiende una solicitud válida; nada quedó retenido
    assert c.get("/health").json()["counters"]["retained_jobs"] == 0
    assert enviar(c, USER_A, imagen_bytes(), "ups").json()["status"] == "DONE"


# --------------------------------------------------------------------------------------- aislamiento
def test_aislamiento_entre_usuarios_con_solicitudes_simultaneas(servicio):
    c = servicio(tam_cola=64)
    colores = {USER_A: (200, 10, 10), USER_B: (10, 10, 200)}

    def lanzar(i):
        u = USER_A if i % 2 == 0 else USER_B
        return u, enviar(c, u, imagen_bytes(colores[u], 80 + i, 60), "media", {"mask": 3}).json()

    with ThreadPoolExecutor(12) as ex:
        resultados = list(ex.map(lanzar, range(12)))
    for u, d in resultados:
        assert d["status"] == "DONE" and d["user_id"] == u and d["metrics"]["user_id"] == u
        (w, _), px = centro(c.get(d["result_url"], headers={"X-User-Id": u}).content)
        assert all(abs(a - b) <= 1 for a, b in zip(px, colores[u])), (u, px)   # cada quien recibe SU imagen
        otro = USER_B if u == USER_A else USER_A
        assert c.get(d["result_url"], headers={"X-User-Id": otro}).status_code == 404
        assert c.get(f"/jobs/{d['job_id']}", headers={"X-User-Id": otro}).status_code == 404
    assert len({d["job_id"] for _, d in resultados}) == 12


def test_job_id_duplicado(servicio):
    c = servicio()
    jid = str(uuid.uuid4())
    assert enviar(c, USER_A, imagen_bytes(), job_id=jid).status_code == 200
    for u in (USER_A, USER_B):
        r = enviar(c, u, imagen_bytes(), job_id=jid)
        assert (r.status_code, r.json()["error"]["code"]) == (409, "job_duplicado")


# --------------------------------------------------------------------------------------- cola
def test_cola_llena_rechaza_con_429_y_el_servicio_se_recupera(servicio):
    c = servicio(MotorLento(0.4), tam_cola=2)

    def lanzar(_):
        jid = str(uuid.uuid4())
        return jid, enviar(c, USER_A, imagen_bytes(), "nitidez", job_id=jid, wait=0)

    with ThreadPoolExecutor(10) as ex:
        resp = list(ex.map(lanzar, range(10)))
    aceptadas = [(j, r) for j, r in resp if r.status_code in (200, 202)]
    rechazadas = [(j, r) for j, r in resp if r.status_code == 429]
    assert len(aceptadas) >= 2 and len(rechazadas) >= 1 and len(aceptadas) + len(rechazadas) == 10
    for j, r in rechazadas:
        assert r.json()["error"]["code"] == "cola_llena" and int(r.headers["retry-after"]) > 0
        assert c.get(f"/jobs/{j}", headers={"X-User-Id": USER_A}).status_code == 404   # no se creó trabajo
    for j, _ in aceptadas:                         # todo lo aceptado termina, y termina bien
        assert esperar(c, USER_A, j)["status"] == "DONE"
    h = c.get("/health").json()
    assert h["counters"]["rejected"] == len(rechazadas) and h["queue"]["waiting"] == 0
    assert enviar(c, USER_A, imagen_bytes(), "sepia").json()["status"] == "DONE"   # recuperación


def test_trabajo_que_espera_demasiado_se_descarta(servicio):
    c = servicio(MotorLento(0.6), tiempo_max_cola_s=0.2, tam_cola=8)
    ids = []
    for _ in range(3):
        r = enviar(c, USER_A, imagen_bytes(), "media", wait=0)
        ids.append(r.json()["job_id"])
    estados = [esperar(c, USER_A, j) for j in ids]
    assert estados[0]["status"] == "DONE"
    for d in estados[1:]:
        assert d["status"] == "FAILED" and d["error"]["code"] == "cola_timeout"
        assert d["metrics"]["launched"] is False and d["metrics"]["kernel_ms"] is None


# --------------------------------------------------------------------------------------- fallos
def test_fallo_de_procesamiento_no_se_presenta_como_exito_y_el_siguiente_funciona(servicio):
    c = servicio(MotorFalla(0))
    d = enviar(c, USER_A, imagen_bytes(), "sobel").json()
    assert d["status"] == "FAILED" and d["error"]["code"] == "memoria_gpu_insuficiente" and d["result_url"] is None
    m = d["metrics"]
    assert m["status"] == "FAILED" and m["launched"] is False
    assert all(m[k] is None for k in ("block_x", "block_y", "grid_x", "grid_y", "total_threads", "kernel_ms"))
    assert (m["width"], m["height"]) == (64, 48)    # dimensiones conocidas; lanzamiento no disponible
    assert c.get(f"/jobs/{d['job_id']}/result", headers={"X-User-Id": USER_A}).status_code == 409
    ok = enviar(c, USER_A, imagen_bytes(), "nitidez").json()
    assert ok["status"] == "DONE" and ok["metrics"]["launched"] is True
    assert c.get("/health").json()["counters"]["failed"] == 1


def test_sin_gpu_diagnostico_claro_sin_caer_a_cpu(servicio):
    c = servicio(MotorSinGPU(0))
    h = c.get("/health")
    assert h.status_code == 503 and h.json()["status"] == "gpu_unavailable" and "sin GPU" in h.json()["gpu_error"]
    r = enviar(c, USER_A, imagen_bytes(), "media")
    assert r.status_code == 503 and r.json()["error"]["code"] == "gpu_no_disponible"
    assert "CPU" in r.json()["error"]["message"]
    assert enviar(c, USER_A, b"basura", "media").status_code in (503, 400)   # el servicio no se cae


# --------------------------------------------------------------------------------------- temporales
def test_delete_y_expiracion_liberan_archivos(servicio, monkeypatch):
    c = servicio()
    d = enviar(c, USER_A, imagen_bytes(), "media").json()
    carpeta = config.DIRECTORIO_RESULTADOS / d["job_id"]
    assert (carpeta / "result.png").is_file()
    assert c.delete(f"/jobs/{d['job_id']}", headers={"X-User-Id": USER_B}).status_code == 404   # ajeno
    assert c.delete(f"/jobs/{d['job_id']}", headers={"X-User-Id": USER_A}).status_code == 204
    assert not carpeta.exists() and c.get(f"/jobs/{d['job_id']}", headers={"X-User-Id": USER_A}).status_code == 404
    d2 = enviar(c, USER_A, imagen_bytes(), "media").json()
    monkeypatch.setattr(config, "TTL_RESULTADOS_S", -1)
    assert c.get(f"/jobs/{d2['job_id']}", headers={"X-User-Id": USER_A}).status_code == 404   # venció (TTL)
    assert not (config.DIRECTORIO_RESULTADOS / d2["job_id"]).exists()


def test_el_tope_de_trabajos_retenidos_borra_los_mas_antiguos(servicio, monkeypatch):
    monkeypatch.setattr(config, "MAX_TRABAJOS", 3)
    c = servicio()
    ids = [enviar(c, USER_A, imagen_bytes(), "media").json()["job_id"] for _ in range(6)]
    assert c.get(f"/jobs/{ids[-1]}", headers={"X-User-Id": USER_A}).status_code == 200
    assert c.get(f"/jobs/{ids[0]}", headers={"X-User-Id": USER_A}).status_code == 404
    assert c.get("/health").json()["counters"]["retained_jobs"] <= 3


# --------------------------------------------------------------------------------------- registros
def test_los_registros_enlazan_job_usuario_y_kernels(servicio):
    from app import registro

    lineas = []

    class H(logging.Handler):
        def emit(self, r):
            lineas.append(json.loads(r.getMessage()))

    h = H()
    c = servicio()
    registro.log.addHandler(h)
    try:
        jid = str(uuid.uuid4())
        d = enviar(c, USER_B, imagen_bytes(ancho=100, alto=100), "laplaciano", job_id=jid).json()
    finally:
        registro.log.removeHandler(h)
    mios = [x for x in lineas if x.get("job_id") == jid]
    assert [x["evento"] for x in mios] == ["queued", "started", "finished"]
    assert all(x["user_id"] == USER_B and x["filter"] == "laplaciano" for x in mios)
    fin = mios[-1]["metrics"]
    assert fin["kernels"] == ["rgb_a_planos", "convolucionGPU", "planos_a_rgb"]
    assert fin["total_threads"] == 40 * 3 * 256 and fin["kernel_ms"] == d["metrics"]["kernel_ms"]
