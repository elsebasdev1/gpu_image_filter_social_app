"""Registro estructurado: una línea JSON por evento, siempre con job_id y user_id.
Es la evidencia de uso real de la GPU: cada solicitud deja `queued`, `started` y `finished`/`failed`
con filtro, bloque, grid, hilos totales y tiempo de kernel medido con eventos CUDA."""

import json
import logging
import sys
from datetime import datetime, timezone

log = logging.getLogger("upsglam.gpu")


def configurar() -> None:
    if not log.handlers:
        h = logging.StreamHandler(sys.stdout)
        h.setFormatter(logging.Formatter("%(message)s"))
        log.addHandler(h)
        log.setLevel(logging.INFO)
        log.propagate = False


def evento(nombre: str, **campos) -> None:
    log.info(json.dumps({"ts": datetime.now(timezone.utc).isoformat(timespec="milliseconds"),
                         "evento": nombre, **campos}, ensure_ascii=False, default=str))
