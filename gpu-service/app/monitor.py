"""Datos para la página /monitor: uso real de la GPU (nvidia-smi), cola y últimos procesamientos.

Solo lectura y sin datos de usuarios: los procesamientos recientes se muestran sin identificadores.
Un único proceso `nvidia-smi` en modo continuo (cada MUESTREO_MS ms) alimenta a todas las páginas abiertas.
"""

from __future__ import annotations

import subprocess
import threading
from collections import deque
from time import monotonic

from . import config

MUESTREO_MS = 250
_CAMPOS = ("utilization.gpu", "utilization.memory", "memory.used", "memory.total", "temperature.gpu",
           "power.draw", "power.limit", "clocks.sm", "clocks.max.sm")
_NOMBRES = ("gpu_util_pct", "mem_util_pct", "mem_used_mb", "mem_total_mb", "temp_c",
            "power_w", "power_limit_w", "clock_mhz", "clock_max_mhz")

VENTANA_S = 1.2      # la utilización que se muestra es el PICO de esta ventana: un kernel de pocos ms casi no
                     # mueve un promedio de 1 s, pero sí aparece como pico entre lecturas de 250 ms.
_lock = threading.Lock()
_estado: dict = {"proc": None, "ultimo": None, "util": deque()}


def _numero(texto: str) -> float | None:
    try:
        return float(texto)
    except ValueError:   # "[N/A]" y similares
        return None


def _lector(proc: subprocess.Popen) -> None:
    for linea in proc.stdout:
        valores = [v.strip() for v in linea.split(",")]
        if len(valores) != len(_NOMBRES):
            continue
        datos = {n: _numero(v) for n, v in zip(_NOMBRES, valores)}
        ahora = monotonic()
        with _lock:
            _estado["ultimo"] = datos
            util = _estado["util"]
            util.append((ahora, datos["gpu_util_pct"] or 0.0))
            while util and ahora - util[0][0] > VENTANA_S:
                util.popleft()


def _asegurar_lector() -> None:
    proc = _estado["proc"]
    if proc is not None and proc.poll() is None:
        return
    try:
        proc = subprocess.Popen(
            ["nvidia-smi", f"--query-gpu={','.join(_CAMPOS)}", "--format=csv,noheader,nounits",
             "-i", str(config.GPU_ORDINAL), f"-lms={MUESTREO_MS}"],
            stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
    except OSError:
        _estado["proc"] = None
        return
    _estado["proc"] = proc
    threading.Thread(target=_lector, args=(proc,), daemon=True, name="nvidia-smi").start()


def muestra_gpu() -> dict | None:
    """Última lectura de nvidia-smi, con la utilización como pico reciente (None si no hay nvidia-smi)."""
    with _lock:
        _asegurar_lector()
        ultimo = _estado["ultimo"]
        if ultimo is None:
            return None
        pico = max((u for _, u in _estado["util"]), default=ultimo["gpu_util_pct"])
        return {**ultimo, "gpu_util_pct": pico}
