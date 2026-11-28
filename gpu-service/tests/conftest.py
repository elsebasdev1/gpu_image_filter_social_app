import sys
from pathlib import Path

import numpy as np
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.gpu.motor import MotorGPU, SinGPU  # noqa: E402


@pytest.fixture(scope="session")
def motor():
    """Un único contexto CUDA para toda la sesión, en el hilo principal (el dueño del contexto)."""
    m = MotorGPU(0)
    try:
        m.iniciar()
    except SinGPU as e:
        pytest.skip(f"Sin GPU: {e}")
    yield m
    m.cerrar()


@pytest.fixture
def rng():
    return np.random.default_rng(20260428)


def imagen_aleatoria(rng, ancho, alto):
    """(alto, ancho, 3) uint8"""
    return rng.integers(0, 256, size=(alto, ancho, 3), dtype=np.uint8)


# ------------------------------------------------------------------ API: fábrica de servicios de prueba
import io  # noqa: E402
import json  # noqa: E402
import time  # noqa: E402

from fastapi.testclient import TestClient  # noqa: E402
from PIL import Image  # noqa: E402

from app import config  # noqa: E402
from app.main import create_app  # noqa: E402

USER_A = "aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa"
USER_B = "bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb"


@pytest.fixture
def servicio(tmp_path, monkeypatch):
    """Crea servicios completos (API + hilo GPU real). Cada uno usa su directorio temporal."""
    clientes = []

    def crear(motor=None, **kw):
        monkeypatch.setattr(config, "DIRECTORIO_RESULTADOS", tmp_path / f"resultados{len(clientes)}")
        app = create_app(motor, **kw)
        c = TestClient(app)
        c.__enter__()
        clientes.append(c)
        return c

    yield crear
    for c in clientes:
        c.__exit__(None, None, None)


def imagen_bytes(color=(120, 60, 30), ancho=64, alto=48, formato="PNG"):
    buf = io.BytesIO()
    Image.new("RGB", (ancho, alto), color).save(buf, formato)
    return buf.getvalue()


def enviar(c, usuario, datos, filtro="media", params=None, job_id=None, wait=60, nombre="foto.png",
           mime="image/png", **campos):
    data = {"filter": filtro, **campos}
    if params is not None:
        data["params"] = json.dumps(params)
    if job_id:
        data["job_id"] = job_id
    return c.post(f"/jobs?wait_s={wait}", files={"image": (nombre, datos, mime)}, data=data,
                  headers={"X-User-Id": usuario} if usuario else {})


def esperar(c, usuario, job_id, limite=30):
    t0 = time.time()
    while time.time() - t0 < limite:
        d = c.get(f"/jobs/{job_id}", headers={"X-User-Id": usuario}).json()
        if d["status"] in ("DONE", "FAILED"):
            return d
        time.sleep(0.05)
    raise AssertionError("el trabajo no terminó")
