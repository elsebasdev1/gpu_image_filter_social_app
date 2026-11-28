"""Motor GPU con PyCUDA. No conoce HTTP.

Modelo de contexto CUDA
-----------------------
`iniciar()` crea UN contexto (`device.make_context()`), lo deja activo en el hilo que lo llamó y
compila los kernels una sola vez. Un contexto de PyCUDA pertenece al hilo que lo activó, así que
TODAS las llamadas posteriores (`procesar`, `cerrar`) deben hacerse desde ese mismo hilo. El
servicio lo garantiza con un único hilo trabajador; los tests usan el hilo principal.

Ciclo de una solicitud (`procesar`), imagen RGB entrelazada u8 de n = ancho*alto píxeles
---------------------------------------------------------------------------------------
1. Comprobar VRAM libre y reservar: rgb_in (3n u8), planos_in (3n f32), planos_out (3n f32),
   rgb_out (3n u8) y la máscara.
2. H2D: máscara y rgb_in.                                         -> evento CUDA
3. rgb_a_planos  (u8 entrelazado -> 3 planos f32).                -> evento CUDA (auxiliar)
4. Salida inicializada con 0xFF (NaN) para detectar píxeles sin procesar.
5. Kernel del filtro, grid = (ceil(n/hilos), 3), bloque = (hilos, 1): un píxel por hilo,
   blockIdx.y = canal.                                            -> evento CUDA (kernel_ms)
6. planos_a_rgb  (desplazar, truncar, recortar a [0,255]).        -> evento CUDA (auxiliar)
7. (opcional) D2H de los planos f32 ANTES del recorte, para validar el cálculo numérico.
8. D2H del rgb u8 final.                                          -> evento CUDA
9. Sincronización (`event.synchronize()`) antes de leer tiempos; liberar VRAM en `finally`.

Métricas de lanzamiento: bloque=(hilos,1); grid=(ceil(n/hilos),3) en convolución y Sobel (un plano
por canal) o (ceil(n/hilos),1) en sepia y UPS (un hilo procesa los 3 canales de su píxel);
hilos totales = grid_x*grid_y*block_x*block_y. `kernel_ms` es el tiempo del kernel del filtro (eventos CUDA);
las conversiones u8<->f32 se reportan aparte en `auxiliares_ms`.
"""

from __future__ import annotations

from dataclasses import dataclass, field
from time import perf_counter

import numpy as np

from .. import config
from .filtros import Plan, geometria_logo, planificar

FLOAT_SIZE = 4
CANALES = 3

FIRMAS = {
    "convolucionGPU": "PPPiii",
    "sobelGPU": "PPii",
    "sepiaGPU": "PPif",
    "upsGPU": "PPiifP" + "i" * 11,
    "rgb_a_planos": "PPi",
    "planos_a_rgb": "PPif",
}


class ErrorGPU(Exception):
    """Error controlado del motor; `codigo` es estable y lo usa la capa HTTP."""

    codigo = "error_procesamiento"


class SinGPU(ErrorGPU):
    codigo = "gpu_no_disponible"


class MemoriaGPUInsuficiente(ErrorGPU):
    codigo = "memoria_gpu_insuficiente"


class ErrorProcesamiento(ErrorGPU):
    codigo = "error_procesamiento"


class RecursoNoDisponible(ErrorGPU):
    codigo = "recurso_no_disponible"


@dataclass
class TiemposGPU:
    """Milisegundos. Los de GPU provienen de eventos CUDA; reserva y sección, del reloj de pared."""

    reserva_ms: float = 0.0
    h2d_ms: float = 0.0
    kernel_ms: float = 0.0
    auxiliares_ms: float = 0.0
    d2h_ms: float = 0.0
    gpu_total_ms: float = 0.0
    seccion_ms: float = 0.0


@dataclass
class ResultadoGPU:
    rgb: bytes
    ancho: int
    alto: int
    bloque: tuple[int, int]
    grid: tuple[int, int]
    hilos_totales: int
    tiempos: TiemposGPU
    flotantes: np.ndarray | None = None  # (3, alto, ancho) float32 antes del recorte
    detalles: dict = field(default_factory=dict)


def cargar_fuente(directorio=None) -> str:
    """Concatena kernels/*.cu en orden alfabético."""
    base = directorio or config.KERNELS_DIR
    return "\n".join(p.read_text() for p in sorted(base.glob("*.cu")))


class MotorGPU:
    def __init__(self, ordinal: int = 0):
        self.ordinal = ordinal
        self._cuda = None
        self._ctx = None
        self._device = None
        self._f: dict = {}
        self._d_logo = None          # logo RGBA u8 en VRAM (se sube una vez)
        self._logo_dim = (0, 0)
        self.info: dict = {}

    # ------------------------------------------------------------------ inicio
    def iniciar(self) -> dict:
        """Inicializa CUDA, crea el contexto y compila los kernels (arranque en frío)."""
        t0 = perf_counter()
        try:
            import pycuda.driver as cuda
        except ImportError as e:
            raise SinGPU(
                f"No se pudo importar PyCUDA/libcuda ({e}). En Docker verifique `gpus: all` y el "
                "NVIDIA Container Toolkit; en el anfitrión, el controlador NVIDIA."
            ) from e
        self._cuda = cuda
        try:
            cuda.init()
            total = cuda.Device.count()
            if total == 0:
                raise SinGPU("CUDA inicializó pero no hay dispositivos visibles (0 GPUs).")
            if not 0 <= self.ordinal < total:
                raise SinGPU(f"GPU_ORDINAL={self.ordinal} fuera de rango; hay {total} GPU(s).")
            self._device = cuda.Device(self.ordinal)
            self._ctx = self._device.make_context()
        except cuda.Error as e:
            raise SinGPU(
                f"CUDA no pudo inicializarse: {e}. Causas típicas: contenedor sin GPU, NVIDIA Container "
                "Toolkit sin configurar, o desajuste entre módulo del kernel y bibliotecas del controlador."
            ) from e

        try:
            from pycuda.compiler import SourceModule

            modulo = SourceModule(cargar_fuente())
            for nombre, firma in FIRMAS.items():
                f = modulo.get_function(nombre)
                f.prepare(firma)
                self._f[nombre] = f
        except Exception as e:
            self.cerrar()
            raise ErrorProcesamiento(f"Falló la compilación/carga de los kernels: {e}") from e

        self._cargar_logo_por_defecto()
        dev = self._device
        cc = dev.compute_capability()
        self.info = {
            "nombre": dev.name(),
            "compute_capability": f"{cc[0]}.{cc[1]}",
            "memoria_total_mb": dev.total_memory() // 2**20,
            "multiprocesadores": dev.get_attribute(cuda.device_attribute.MULTIPROCESSOR_COUNT),
            "max_hilos_por_bloque": dev.get_attribute(cuda.device_attribute.MAX_THREADS_PER_BLOCK),
            "ordinal": self.ordinal,
            "cuda_driver": cuda.get_driver_version(),
            "pycuda_compilado_con": ".".join(map(str, cuda.get_version())),
            "inicio_ms": round((perf_counter() - t0) * 1000.0, 1),
        }
        return self.info

    # ------------------------------------------------------------------- logo
    def _cargar_logo_por_defecto(self) -> None:
        ruta = config.LOGO_PATH
        if not ruta.is_file():
            return  # el filtro `ups` responderá recurso_no_disponible; los demás siguen funcionando
        from PIL import Image

        with Image.open(ruta) as im:
            self.cargar_logo(np.asarray(im.convert("RGBA"), dtype=np.uint8))

    def cargar_logo(self, rgba: np.ndarray | None) -> None:
        """Sube el logo (alto, ancho, 4) u8 a la VRAM; None lo descarta. Hilo dueño del contexto."""
        if self._d_logo is not None:
            self._d_logo.free()
            self._d_logo, self._logo_dim = None, (0, 0)
        if rgba is None:
            return
        if rgba.ndim != 3 or rgba.shape[2] != 4 or rgba.dtype != np.uint8:
            raise ErrorProcesamiento("El logo debe ser un arreglo (alto, ancho, 4) uint8.")
        buf = np.ascontiguousarray(rgba)
        self._d_logo = self._cuda.mem_alloc(buf.nbytes)
        self._cuda.memcpy_htod(self._d_logo, buf)
        self._logo_dim = (buf.shape[1], buf.shape[0])

    def cerrar(self) -> None:
        """Libera el contexto (debe llamarse desde el hilo dueño)."""
        if self._d_logo is not None:
            try:
                self._d_logo.free()
            except Exception:
                pass
            self._d_logo = None
        if self._ctx is not None:
            try:
                self._ctx.pop()
                self._ctx.detach()
            except Exception:
                pass
            self._ctx = None

    def memoria_libre_mb(self) -> int | None:
        if self._cuda is None or self._ctx is None:
            return None
        return self._cuda.mem_get_info()[0] // 2**20

    # --------------------------------------------------------------- procesado
    def procesar(self, rgb: bytes, ancho: int, alto: int, filtro: str, params: dict | None = None,
                 hilos: int = config.HILOS_DEFECTO, devolver_flotantes: bool = False) -> ResultadoGPU:
        if self._ctx is None:
            raise SinGPU("El contexto CUDA no está inicializado.")
        cuda = self._cuda
        n = ancho * alto
        if len(rgb) != n * CANALES:
            raise ErrorProcesamiento(f"Se esperaban {n * CANALES} bytes RGB y llegaron {len(rgb)}.")
        if hilos > self.info["max_hilos_por_bloque"]:
            raise ErrorProcesamiento(f"{hilos} hilos/bloque supera el máximo de la GPU "
                                     f"({self.info['max_hilos_por_bloque']}).")
        plan: Plan = planificar(filtro, params)  # lanza ParametroInvalido antes de tocar la GPU
        if plan.kernel == "upsGPU" and self._d_logo is None:
            raise RecursoNoDisponible(
                f"El logotipo de la UPS no está cargado (se esperaba en {config.LOGO_PATH}).")

        bytes_planos = CANALES * n * FLOAT_SIZE
        bytes_mask = len(plan.mascara) * FLOAT_SIZE if plan.mascara else 0
        necesarios = 2 * bytes_planos + 2 * CANALES * n + bytes_mask
        libre, _ = cuda.mem_get_info()
        if necesarios > libre:
            raise MemoriaGPUInsuficiente(
                f"Se requieren {necesarios // 2**20} MB de VRAM y hay {libre // 2**20} MB libres.")

        t_seccion = perf_counter()
        t = TiemposGPU()
        bloques = (n + hilos - 1) // hilos
        grid_y = CANALES if plan.canal_en_y else 1
        grid, block = (bloques, grid_y, 1), (hilos, 1, 1)
        f_pack, f_unpack, f_kernel = self._f["rgb_a_planos"], self._f["planos_a_rgb"], self._f[plan.kernel]
        ev = [cuda.Event() for _ in range(8)]
        d_rgb_in = d_p_in = d_p_out = d_rgb_out = d_mask = None
        h_out = bytearray(n * CANALES)
        detalles_ups: dict = {}
        flotantes = np.empty(CANALES * n, dtype=np.float32) if devolver_flotantes else None
        try:
            t_r = perf_counter()
            d_rgb_in = cuda.mem_alloc(n * CANALES)
            d_p_in = cuda.mem_alloc(bytes_planos)
            d_p_out = cuda.mem_alloc(bytes_planos)
            d_rgb_out = cuda.mem_alloc(n * CANALES)
            if plan.mascara:
                d_mask = cuda.mem_alloc(bytes_mask)
            t.reserva_ms = (perf_counter() - t_r) * 1000.0

            ev[0].record()                                               # H2D
            if plan.mascara:
                cuda.memcpy_htod(d_mask, np.asarray(plan.mascara, dtype=np.float32))
            cuda.memcpy_htod(d_rgb_in, rgb)
            ev[1].record()

            g1 = (bloques, 1, 1)                                         # conversiones: 1 hilo/píxel
            ev[2].record()
            f_pack.prepared_call(g1, block, d_rgb_in, d_p_in, n)
            ev[3].record()
            cuda.memset_d8(d_p_out, 0xFF, bytes_planos)                  # NaN = sin procesar

            ev[4].record()                                               # kernel del filtro
            if plan.kernel == "convolucionGPU":
                f_kernel.prepared_call(grid, block, d_p_in, d_p_out, d_mask, plan.tam_mascara, ancho, alto)
            elif plan.kernel == "sobelGPU":
                f_kernel.prepared_call(grid, block, d_p_in, d_p_out, ancho, alto)
            elif plan.kernel == "sepiaGPU":
                f_kernel.prepared_call(grid, block, d_p_in, d_p_out, n, np.float32(plan.intensidad))
            else:  # upsGPU
                lg = geometria_logo(ancho, alto, *self._logo_dim)
                detalles_ups.update(lg)
                f_kernel.prepared_call(
                    grid, block, d_p_in, d_p_out, ancho, alto, np.float32(plan.intensidad),
                    self._d_logo, self._logo_dim[0], self._logo_dim[1],
                    lg["lx"], lg["ly"], lg["lw"], lg["lh"], lg["px0"], lg["py0"], lg["px1"], lg["py1"], lg["radio"])
            ev[5].record()

            ev[6].record()
            f_unpack.prepared_call(g1, block, d_p_out, d_rgb_out, n, np.float32(plan.desplazamiento))
            ev[7].record()
            ev[7].synchronize()
            t.kernel_ms = ev[4].time_till(ev[5])
            t.auxiliares_ms = ev[2].time_till(ev[3]) + ev[6].time_till(ev[7])
            t.h2d_ms = ev[0].time_till(ev[1])

            if devolver_flotantes:
                cuda.memcpy_dtoh(flotantes, d_p_out)

            d_ini, d_fin = cuda.Event(), cuda.Event()
            d_ini.record()
            cuda.memcpy_dtoh(h_out, d_rgb_out)
            d_fin.record()
            d_fin.synchronize()
            t.d2h_ms = d_ini.time_till(d_fin)
        except cuda.MemoryError as e:
            raise MemoriaGPUInsuficiente(f"cuMemAlloc falló: {e}") from e
        except cuda.Error as e:
            raise ErrorProcesamiento(f"Error CUDA durante el procesamiento: {e}") from e
        finally:
            for d in (d_rgb_in, d_p_in, d_p_out, d_rgb_out, d_mask):
                if d is not None:
                    d.free()

        t.gpu_total_ms = t.h2d_ms + t.kernel_ms + t.auxiliares_ms + t.d2h_ms
        t.seccion_ms = (perf_counter() - t_seccion) * 1000.0
        return ResultadoGPU(
            rgb=bytes(h_out), ancho=ancho, alto=alto, bloque=(hilos, 1), grid=(bloques, grid_y),
            hilos_totales=bloques * grid_y * hilos * 1, tiempos=t,
            flotantes=flotantes.reshape(CANALES, alto, ancho) if devolver_flotantes else None,
            detalles={"filtro": filtro, "kernel": plan.kernel, "desplazamiento": plan.desplazamiento,
                      **({"logo": detalles_ups} if detalles_ups else {})},
        )
