"""Límites y parámetros del servicio. Todos se pueden sobrescribir con variables de entorno."""

import os
from pathlib import Path


def _int(nombre: str, defecto: int) -> int:
    return int(os.environ.get(nombre, defecto))


# --- Límites de entrada (6 GB de VRAM: 16 Mpx usan ~0.5 GB por solicitud) -------------------
MAX_UPLOAD_BYTES = _int("MAX_UPLOAD_MB", 16) * 1024 * 1024
MAX_PIXELES = _int("MAX_PIXELES", 16_000_000)
MAX_LADO = _int("MAX_LADO", 6000)
MIN_LADO = 3
FORMATOS_ENTRADA = {"JPEG", "PNG", "BMP"}

# --- Parámetros de lanzamiento permitidos ---------------------------------------------------
HILOS_PERMITIDOS = (64, 128, 256, 512, 1024)
HILOS_DEFECTO = 256

FORMATOS_SALIDA = ("png", "jpeg")

# --- Cola y trabajador GPU ----------------------------------------------------------------------
# Un único hilo trabajador es dueño del contexto CUDA y ejecuta UN kernel a la vez (la GPU se usa en
# exclusiva); las solicitudes esperan en una cola FIFO acotada. Cola llena -> 429 (rechazo controlado).
TAMANO_COLA = _int("TAMANO_COLA", 8)
TIEMPO_MAX_COLA_S = _int("TIEMPO_MAX_COLA_S", 120)   # un trabajo que espera más se descarta (FAILED/cola_timeout)
MAX_DECODIFICACIONES = _int("MAX_DECODIFICACIONES", 2)  # decodificaciones simultáneas de imagen (CPU/RAM)
MAX_CODIFICACIONES = _int("MAX_CODIFICACIONES", 2)      # hilos que codifican y guardan el resultado (fuera del hilo de la GPU)
MAX_WAIT_S = 60

# --- Resultados temporales ----------------------------------------------------------------------
DIRECTORIO_RESULTADOS = Path(os.environ.get("DIRECTORIO_RESULTADOS", "/tmp/upsglam-resultados"))
TTL_RESULTADOS_S = _int("TTL_RESULTADOS_S", 900)
MAX_TRABAJOS = _int("MAX_TRABAJOS", 300)   # tope de trabajos terminados retenidos (los más antiguos se eliminan)

# --- GPU ------------------------------------------------------------------------------------
GPU_ORDINAL = _int("GPU_ORDINAL", 0)
KERNELS_DIR = Path(os.environ.get("KERNELS_DIR", Path(__file__).resolve().parent.parent / "kernels"))

# --- Recursos --------------------------------------------------------------------------------
# Logotipo oficial (PNG RGBA). El Dockerfile lo descarga de ups.edu.ec y lo convierte al construir la imagen.
LOGO_PATH = Path(os.environ.get("LOGO_PATH", "/app/recursos/ups_logo.png"))
