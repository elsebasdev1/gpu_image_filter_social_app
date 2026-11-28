"""Hilo trabajador dueño del contexto CUDA y cola acotada de trabajos (política de la práctica 3).

FIFO, un trabajo a la vez. Cola de `tam_cola` plazas; llena -> `ColaLlena` (HTTP 429). Un trabajo que
espera más de `tiempo_max_cola_s` se descarta en lugar de ocupar la GPU. Sin GPU, los trabajos reciben el
diagnóstico (no se sustituye PyCUDA por CPU).
"""

from __future__ import annotations

import queue
import threading
from concurrent.futures import Future
from dataclasses import dataclass
from time import perf_counter
from typing import Callable

from .gpu.motor import ErrorGPU, MotorGPU


class ColaLlena(Exception):
    pass


class TiempoColaAgotado(Exception):
    pass


@dataclass
class _Trabajo:
    funcion: Callable[[MotorGPU], object]
    futuro: Future
    t_encolado: float


class TrabajadorGPU:
    def __init__(self, motor: MotorGPU, tam_cola: int, tiempo_max_cola_s: float):
        self.motor = motor
        self.tam_cola = tam_cola
        self.tiempo_max_cola_s = tiempo_max_cola_s
        self._cola: queue.Queue[_Trabajo | None] = queue.Queue(maxsize=tam_cola)
        self._hilo = threading.Thread(target=self._bucle, name="trabajador-gpu", daemon=True)
        self._listo = threading.Event()
        self.error_inicio: ErrorGPU | Exception | None = None
        self.info: dict = {}
        self.procesadas = 0
        self.fallidas = 0
        self.rechazadas = 0

    def iniciar(self, esperar_s: float = 300.0) -> None:
        self._hilo.start()
        self._listo.wait(esperar_s)

    @property
    def disponible(self) -> bool:
        return self._listo.is_set() and self.error_inicio is None

    @property
    def en_cola(self) -> int:
        return self._cola.qsize()

    @property
    def cola_llena(self) -> bool:
        return self._cola.full()

    def enviar(self, funcion: Callable[[MotorGPU], object]) -> Future:
        """Encola `funcion(motor)`; se ejecutará en el hilo dueño del contexto. Resultado: (espera_ms, valor)."""
        fut: Future = Future()
        try:
            self._cola.put_nowait(_Trabajo(funcion, fut, perf_counter()))
        except queue.Full:
            self.rechazadas += 1
            raise ColaLlena(f"La cola de la GPU está llena ({self.tam_cola} solicitudes en espera).")
        return fut

    def detener(self) -> None:
        self._cola.put(None)
        self._hilo.join(timeout=10)

    def _bucle(self) -> None:
        try:
            self.info = self.motor.iniciar()
        except Exception as e:  # SinGPU u otro: el servicio sigue vivo y lo informa
            self.error_inicio = e
            self._listo.set()
            self._vaciar_con_error(e)
            return
        self._listo.set()
        try:
            while True:
                trabajo = self._cola.get()
                if trabajo is None:
                    break
                if not trabajo.futuro.set_running_or_notify_cancel():
                    continue
                espera = perf_counter() - trabajo.t_encolado
                if espera > self.tiempo_max_cola_s:
                    self.fallidas += 1
                    trabajo.futuro.set_exception(TiempoColaAgotado(f"esperó {espera:.1f} s en cola"))
                    continue
                try:
                    valor = trabajo.funcion(self.motor)
                    self.procesadas += 1
                    trabajo.futuro.set_result((espera * 1000.0, valor))
                except BaseException as e:  # noqa: BLE001 - el futuro lo reporta al llamador
                    self.fallidas += 1
                    trabajo.futuro.set_exception(e)
        finally:
            self.motor.cerrar()

    def _vaciar_con_error(self, e: Exception) -> None:
        while True:
            trabajo = self._cola.get()
            if trabajo is None:
                return
            if trabajo.futuro.set_running_or_notify_cancel():
                trabajo.futuro.set_exception(e)
