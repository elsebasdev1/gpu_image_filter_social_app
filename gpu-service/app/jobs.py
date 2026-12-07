"""Estado de las solicitudes y almacenamiento temporal de resultados.

Ciclo de vida: PENDING (en cola) -> RUNNING (kernel en ejecución) -> DONE | FAILED. Un rechazo por cola
llena (429) NO crea trabajo: la respuesta HTTP es el único registro (el backend lo guarda como REJECTED).

Archivos temporales: el resultado se escribe en DIRECTORIO_RESULTADOS/<job_id>/ y se elimina (a) al hacer
DELETE /jobs/{id}, (b) al vencer TTL_RESULTADOS_S, (c) al superar MAX_TRABAJOS (se eliminan los terminados más
antiguos) y (d) el directorio se vacía al arrancar. La imagen original NUNCA se escribe en disco: vive en
memoria mientras el trabajo está en cola o ejecutándose y se libera al terminar, haya éxito o fallo. Un trabajo
FAILED no deja archivos, solo su registro (estado, error y métricas con launched=false) hasta el TTL.
"""

from __future__ import annotations

import asyncio
import shutil
import threading
from dataclasses import dataclass, field
from datetime import datetime, timezone
from pathlib import Path
from time import monotonic

from . import config
from .errores import ErrorServicio

PENDING, RUNNING, DONE, FAILED = "PENDING", "RUNNING", "DONE", "FAILED"


def ahora_iso() -> str:
    return datetime.now(timezone.utc).isoformat(timespec="milliseconds")


@dataclass
class Job:
    id: str
    user_id: str
    filtro: str
    params: dict
    hilos: int
    salida: str
    ancho: int
    alto: int
    bytes_entrada: int
    sha256_entrada: str
    loop: asyncio.AbstractEventLoop
    rgb: bytes | None = None
    estado: str = PENDING
    creado: str = field(default_factory=ahora_iso)
    inicio: str | None = None
    fin: str | None = None
    metricas: dict | None = None
    error: dict | None = None
    ruta_resultado: Path | None = None
    mime: str | None = None
    t_creado: float = field(default_factory=monotonic)
    t_fin: float | None = None
    evento: asyncio.Event = field(default_factory=asyncio.Event)

    def terminado(self) -> bool:
        return self.estado in (DONE, FAILED)

    def avisar_fin(self) -> None:
        self.loop.call_soon_threadsafe(self.evento.set)

    def a_dict(self) -> dict:
        return {
            "job_id": self.id, "user_id": self.user_id, "status": self.estado, "filter": self.filtro,
            "params": self.params, "output": self.salida, "width": self.ancho, "height": self.alto,
            "input_bytes": self.bytes_entrada, "input_sha256": self.sha256_entrada,
            "created_at": self.creado, "started_at": self.inicio, "finished_at": self.fin,
            "metrics": self.metricas, "error": self.error,
            "result_url": f"/jobs/{self.id}/result" if self.estado == DONE else None,
        }


class Almacen:
    def __init__(self):
        self._d: dict[str, Job] = {}
        self._lock = threading.Lock()
        config.DIRECTORIO_RESULTADOS.mkdir(parents=True, exist_ok=True)
        for hijo in config.DIRECTORIO_RESULTADOS.iterdir():   # arranque limpio
            shutil.rmtree(hijo, ignore_errors=True) if hijo.is_dir() else hijo.unlink(missing_ok=True)

    def crear(self, job: Job) -> None:
        with self._lock:
            self._purgar_locked()
            if job.id in self._d:
                raise ErrorServicio(409, "job_duplicado", f"Ya existe una solicitud con job_id {job.id}.")
            self._d[job.id] = job

    def obtener(self, job_id: str) -> Job | None:
        with self._lock:
            self._purgar_locked()
            return self._d.get(job_id)

    def eliminar(self, job_id: str) -> None:
        with self._lock:
            self._borrar_locked(job_id)

    def directorio(self, job_id: str) -> Path:
        d = config.DIRECTORIO_RESULTADOS / job_id
        d.mkdir(parents=True, exist_ok=True)
        return d

    def cantidad(self) -> int:
        with self._lock:
            return len(self._d)

    def resumen(self, limite: int = 12) -> tuple[dict, list[Job]]:
        """Conteo por estado y los últimos `limite` trabajos terminados (el más reciente primero)."""
        with self._lock:
            cuentas = {PENDING: 0, RUNNING: 0, DONE: 0, FAILED: 0}
            for j in self._d.values():
                cuentas[j.estado] = cuentas.get(j.estado, 0) + 1
            recientes = sorted((j for j in self._d.values() if j.terminado()),
                               key=lambda j: j.t_fin or 0, reverse=True)[:limite]
            return cuentas, recientes

    def _borrar_locked(self, job_id: str) -> None:
        self._d.pop(job_id, None)
        shutil.rmtree(config.DIRECTORIO_RESULTADOS / job_id, ignore_errors=True)

    def _purgar_locked(self) -> None:
        ahora = monotonic()
        terminados = sorted((j for j in self._d.values() if j.terminado()), key=lambda j: j.t_fin or 0)
        for j in terminados:
            if ahora - (j.t_fin or ahora) > config.TTL_RESULTADOS_S:
                self._borrar_locked(j.id)
        terminados = [j for j in terminados if j.id in self._d]
        for j in terminados[:max(0, len(terminados) - config.MAX_TRABAJOS)]:
            self._borrar_locked(j.id)
