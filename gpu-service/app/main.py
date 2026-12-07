"""API REST del servicio GPU (consumida por el backend WebFlux; no es pública).

Modelo: tareas con consulta posterior. POST /jobs encola y responde 202 con el job_id (o 200 si terminó dentro
de `wait_s`); GET /jobs/{id} da estado y métricas; GET /jobs/{id}/result entrega la imagen; DELETE /jobs/{id}
libera los temporales. Todas las llamadas llevan la cabecera X-User-Id (la pone el backend tras validar el JWT)
y un trabajo solo es visible para su dueño.
"""

from __future__ import annotations

import asyncio
import json
import uuid
from collections import deque
from concurrent.futures import ThreadPoolExecutor
from contextlib import asynccontextmanager
from time import monotonic, perf_counter

from fastapi import FastAPI, File, Form, Header, Query, Request, UploadFile
from fastapi.responses import FileResponse, JSONResponse, Response

from . import config, monitor, registro
from .errores import ErrorServicio
from .gpu import filtros as catalogo
from .gpu.motor import ErrorGPU, MotorGPU
from .imagen import codificar, decodificar
from .jobs import DONE, FAILED, PENDING, RUNNING, Almacen, Job, ahora_iso
from .trabajador import ColaLlena, TiempoColaAgotado, TrabajadorGPU


def _uuid(valor: str | None, campo: str) -> str:
    try:
        return str(uuid.UUID(str(valor)))
    except (ValueError, AttributeError, TypeError):
        raise ErrorServicio(422, f"{campo}_invalido", f"{campo} debe ser un UUID válido.")


def _metricas(job: Job, gpu, espera_ms: float | None, codificar_ms: float | None, nombre_gpu: str | None) -> dict:
    """Métricas por procesamiento. Si no se llegó a lanzar un kernel, `launched=false` y los campos de
    lanzamiento son null: no se inventan valores."""
    m = {
        "job_id": job.id, "user_id": job.user_id, "filter": job.filtro, "status": job.estado,
        "width": job.ancho, "height": job.alto, "gpu_name": nombre_gpu, "unit": "ms",
        "launched": gpu is not None,
        "block_x": None, "block_y": None, "grid_x": None, "grid_y": None, "total_threads": None,
        "kernel_ms": None, "h2d_ms": None, "d2h_ms": None, "aux_ms": None, "kernels": None,
        "queue_wait_ms": None if espera_ms is None else round(espera_ms, 3),
        "encode_ms": None if codificar_ms is None else round(codificar_ms, 3),
    }
    if gpu is not None:
        t = gpu.tiempos
        m.update(block_x=gpu.bloque[0], block_y=gpu.bloque[1], grid_x=gpu.grid[0], grid_y=gpu.grid[1],
                 total_threads=gpu.hilos_totales, kernel_ms=round(t.kernel_ms, 4), h2d_ms=round(t.h2d_ms, 4),
                 d2h_ms=round(t.d2h_ms, 4), aux_ms=round(t.auxiliares_ms, 4),
                 kernels=["rgb_a_planos", gpu.detalles["kernel"], "planos_a_rgb"])
    return m


def create_app(motor: MotorGPU | None = None, tam_cola: int | None = None,
               tiempo_max_cola_s: float | None = None) -> FastAPI:
    registro.configurar()
    trabajador = TrabajadorGPU(motor or MotorGPU(config.GPU_ORDINAL),
                               tam_cola if tam_cola is not None else config.TAMANO_COLA,
                               tiempo_max_cola_s if tiempo_max_cola_s is not None else config.TIEMPO_MAX_COLA_S)
    historial: deque = deque(maxlen=15)   # últimos terminados, para /monitor (el backend borra los trabajos al recogerlos)
    pool_codificacion = ThreadPoolExecutor(max_workers=config.MAX_CODIFICACIONES, thread_name_prefix="codificacion")

    @asynccontextmanager
    async def ciclo(app: FastAPI):
        app.state.almacen = Almacen()
        app.state.sem_decodificacion = asyncio.Semaphore(config.MAX_DECODIFICACIONES)
        await asyncio.to_thread(trabajador.iniciar)
        if trabajador.disponible:
            registro.evento("gpu_lista", gpu=trabajador.info)
        else:
            registro.evento("gpu_no_disponible", error=str(trabajador.error_inicio))
        yield
        trabajador.detener()
        pool_codificacion.shutdown(wait=False)

    app = FastAPI(title="UPSGlam GPU service", version="1.0.0", lifespan=ciclo)
    app.state.trabajador = trabajador

    @app.exception_handler(ErrorServicio)
    async def _error(_: Request, e: ErrorServicio):
        cab = {"Retry-After": str(e.reintentar_s)} if e.reintentar_s else None
        return JSONResponse({"error": {"code": e.codigo, "message": e.mensaje}}, e.http, headers=cab)

    # ----------------------------------------------------------------- consulta general
    @app.get("/health")
    async def health():
        cuerpo = {
            "status": "ok" if trabajador.disponible else "gpu_unavailable",
            "gpu": trabajador.info or None,
            "gpu_error": None if trabajador.disponible else str(trabajador.error_inicio or "iniciando"),
            "queue": {"waiting": trabajador.en_cola, "capacity": trabajador.tam_cola},
            "counters": {"processed": trabajador.procesadas, "failed": trabajador.fallidas,
                         "rejected": trabajador.rechazadas, "retained_jobs": app.state.almacen.cantidad()},
            "limits": {"max_upload_mb": config.MAX_UPLOAD_BYTES // 2**20, "max_pixels": config.MAX_PIXELES,
                       "max_side": config.MAX_LADO, "threads_allowed": list(config.HILOS_PERMITIDOS)},
        }
        return JSONResponse(cuerpo, 200 if trabajador.disponible else 503)

    @app.get("/monitor/estado")
    async def monitor_estado():
        """Instantánea para la página /monitor (la publica nginx, solo lectura y sin datos de usuarios)."""
        cuentas, _ = app.state.almacen.resumen(0)
        return {
            "gpu": trabajador.info.get("nombre") if trabajador.info else None,
            "available": trabajador.disponible,
            "live": await asyncio.to_thread(monitor.muestra_gpu),
            "queue": {"waiting": trabajador.en_cola, "capacity": trabajador.tam_cola,
                      "running": cuentas[RUNNING]},
            "counters": {"processed": trabajador.procesadas, "failed": trabajador.fallidas,
                         "rejected": trabajador.rechazadas},
            "recent": list(historial)[::-1],
        }

    @app.get("/filters")
    async def listar_filtros():
        return [{"code": c, "kind": k, "params": {n: list(d) if isinstance(d, tuple) else d for n, d in p.items()}}
                for c, (k, p) in catalogo.CATALOGO.items()]

    # ----------------------------------------------------------------- procesamiento
    @app.post("/jobs")
    async def crear_job(
        image: UploadFile | None = File(None),
        filter: str | None = Form(None),
        params: str | None = Form(None),
        job_id: str | None = Form(None),
        threads: int | None = Form(None),
        output: str = Form("png"),
        wait_s: float = Query(0.0, ge=0.0),
        x_user_id: str | None = Header(None),
    ):
        user = _uuid(x_user_id, "user_id")
        jid = _uuid(job_id, "job_id") if job_id else str(uuid.uuid4())
        if image is None:
            raise ErrorServicio(422, "falta_archivo", "Falta el campo multipart 'image'.")
        if filter is None:
            raise ErrorServicio(422, "falta_filtro", "Falta el campo 'filter'.")
        try:
            p = json.loads(params) if params else {}
            if not isinstance(p, dict):
                raise ValueError
        except ValueError:
            raise ErrorServicio(422, "parametros_invalidos", "'params' debe ser un objeto JSON.")
        try:
            p = catalogo.validar_params(filter, p)
        except catalogo.ParametroInvalido as e:
            codigo = "filtro_desconocido" if filter not in catalogo.CATALOGO else "parametros_invalidos"
            raise ErrorServicio(422, codigo, str(e))
        hilos = threads if threads is not None else config.HILOS_DEFECTO
        if hilos not in config.HILOS_PERMITIDOS:
            raise ErrorServicio(422, "parametros_invalidos", f"threads debe ser uno de {config.HILOS_PERMITIDOS}.")
        if output not in config.FORMATOS_SALIDA:
            raise ErrorServicio(422, "parametros_invalidos", f"output debe ser uno de {config.FORMATOS_SALIDA}.")
        wait_s = min(wait_s, config.MAX_WAIT_S)

        if not trabajador.disponible:
            raise ErrorServicio(503, "gpu_no_disponible",
                                f"La GPU no está disponible (no se usa CPU como sustituto): {trabajador.error_inicio}")
        if trabajador.cola_llena:   # rechazo barato, antes de gastar CPU/RAM en decodificar
            trabajador.rechazadas += 1
            registro.evento("rejected", job_id=jid, user_id=user, filter=filter, motivo="cola_llena")
            raise ErrorServicio(429, "cola_llena", f"La cola de la GPU está llena ({trabajador.tam_cola}).", 2)

        datos = await image.read(config.MAX_UPLOAD_BYTES + 1)
        if len(datos) > config.MAX_UPLOAD_BYTES:
            raise ErrorServicio(413, "archivo_demasiado_grande",
                                f"El archivo supera {config.MAX_UPLOAD_BYTES // 2**20} MB.")
        async with app.state.sem_decodificacion:
            img = await asyncio.to_thread(decodificar, datos)
        del datos

        job = Job(id=jid, user_id=user, filtro=filter, params=p, hilos=hilos, salida=output, ancho=img.ancho,
                  alto=img.alto, bytes_entrada=img.bytes_entrada, sha256_entrada=img.sha256,
                  loop=asyncio.get_running_loop(), rgb=img.rgb)
        app.state.almacen.crear(job)

        def trabajo(m: MotorGPU):
            job.estado, job.inicio = RUNNING, ahora_iso()
            registro.evento("started", job_id=job.id, user_id=job.user_id, filter=job.filtro, params=job.params)
            return m.procesar(job.rgb, job.ancho, job.alto, job.filtro, job.params, job.hilos)

        try:
            fut = trabajador.enviar(trabajo)
        except ColaLlena as e:
            app.state.almacen.eliminar(jid)
            registro.evento("rejected", job_id=jid, user_id=user, filter=filter, motivo="cola_llena")
            raise ErrorServicio(429, "cola_llena", str(e), 2)
        registro.evento("queued", job_id=job.id, user_id=job.user_id, filter=job.filtro, params=job.params,
                        width=job.ancho, height=job.alto, input_bytes=job.bytes_entrada,
                        input_sha256=job.sha256_entrada, queue_waiting=trabajador.en_cola)
        fut.add_done_callback(lambda f: pool_codificacion.submit(_cerrar, job, f))

        if wait_s > 0:
            try:
                await asyncio.wait_for(job.evento.wait(), wait_s)
            except asyncio.TimeoutError:
                pass
        return JSONResponse(job.a_dict(), 200 if job.terminado() else 202, headers={"Location": f"/jobs/{job.id}"})

    def _cerrar(job: Job, fut) -> None:
        """Se ejecuta fuera del hilo de la GPU: codifica y guarda el resultado, o registra el fallo."""
        t0 = perf_counter()
        nombre_gpu = trabajador.info.get("nombre") if trabajador.info else None
        exc = fut.exception()
        try:
            if exc is None:
                espera_ms, gpu = fut.result()
                datos, mime = codificar(gpu.rgb, job.ancho, job.alto, job.salida)
                ruta = app.state.almacen.directorio(job.id) / f"result.{'png' if job.salida == 'png' else 'jpg'}"
                ruta.write_bytes(datos)
                job.ruta_resultado, job.mime = ruta, mime
                job.estado = DONE
                job.metricas = _metricas(job, gpu, espera_ms, (perf_counter() - t0) * 1000.0, nombre_gpu)
            else:
                raise exc
        except BaseException as e:  # noqa: BLE001
            codigo = ("cola_timeout" if isinstance(e, TiempoColaAgotado) else
                      e.codigo if isinstance(e, ErrorGPU) else
                      "parametros_invalidos" if isinstance(e, catalogo.ParametroInvalido) else "error_interno")
            job.estado = FAILED
            job.error = {"code": codigo, "message": str(e) or e.__class__.__name__}
            job.metricas = _metricas(job, None, None, None, nombre_gpu)
            job.metricas["status"] = FAILED
        finally:
            job.rgb = None   # libera la imagen original en memoria, haya éxito o fallo
            job.fin, job.t_fin = ahora_iso(), monotonic()
            job.avisar_fin()
            m = job.metricas or {}
            historial.append({
                "finished_at": job.fin, "filter": job.filtro, "status": job.estado, "width": job.ancho,
                "height": job.alto, "kernel_ms": m.get("kernel_ms"), "h2d_ms": m.get("h2d_ms"),
                "d2h_ms": m.get("d2h_ms"), "queue_wait_ms": m.get("queue_wait_ms"),
                "threads": m.get("total_threads"), "service_ms": round((job.t_fin - job.t_creado) * 1000.0, 1)})
        registro.evento("finished" if job.estado == DONE else "failed", job_id=job.id, user_id=job.user_id,
                        filter=job.filtro, status=job.estado, error=job.error, metrics=job.metricas,
                        service_ms=round((job.t_fin - job.t_creado) * 1000.0, 3))

    def _propio(job_id: str, x_user_id: str | None) -> Job:
        user = _uuid(x_user_id, "user_id")
        job = app.state.almacen.obtener(_uuid(job_id, "job_id"))
        if job is None or job.user_id != user:   # un trabajo ajeno es indistinguible de uno inexistente
            raise ErrorServicio(404, "job_no_encontrado", "No existe ese trabajo (o expiró).")
        return job

    @app.get("/jobs/{job_id}")
    async def estado(job_id: str, wait_s: float = Query(0.0, ge=0.0), x_user_id: str | None = Header(None)):
        """Con `wait_s` (≤60) la respuesta se retiene hasta que el trabajo termine o venza la espera
        (espera larga: evita que el backend consulte en bucle bajo carga)."""
        job = _propio(job_id, x_user_id)
        if wait_s > 0 and not job.terminado():
            try:
                await asyncio.wait_for(job.evento.wait(), min(wait_s, config.MAX_WAIT_S))
            except asyncio.TimeoutError:
                pass
        return job.a_dict()

    @app.get("/jobs/{job_id}/result")
    async def resultado(job_id: str, x_user_id: str | None = Header(None)):
        job = _propio(job_id, x_user_id)
        if job.estado != DONE:
            raise ErrorServicio(409, "resultado_no_listo", f"El trabajo está en estado {job.estado}.")
        if not job.ruta_resultado or not job.ruta_resultado.is_file():
            raise ErrorServicio(404, "job_no_encontrado", "El resultado ya no está disponible.")
        return FileResponse(job.ruta_resultado, media_type=job.mime, headers={"X-Job-Id": job.id})

    @app.delete("/jobs/{job_id}", status_code=204)
    async def eliminar(job_id: str, x_user_id: str | None = Header(None)):
        job = _propio(job_id, x_user_id)
        if not job.terminado():
            raise ErrorServicio(409, "job_en_curso", "No se puede eliminar un trabajo en curso.")
        app.state.almacen.eliminar(job.id)
        return Response(status_code=204)

    return app
