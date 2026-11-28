"""Lectura, validación y codificación de imágenes. Pillow solo se usa para E/S y conversión de formato;
los filtros se ejecutan exclusivamente en la GPU."""

from __future__ import annotations

import hashlib
import io
from dataclasses import dataclass

from PIL import Image, ImageOps, UnidentifiedImageError

from . import config
from .errores import ErrorServicio

Image.MAX_IMAGE_PIXELS = config.MAX_PIXELES * 2  # defensa extra contra bombas de descompresión


@dataclass
class ImagenRGB:
    rgb: bytes          # u8 entrelazado RGB, fila a fila, ancho*alto*3 bytes
    ancho: int
    alto: int
    formato: str
    bytes_entrada: int
    sha256: str


def decodificar(datos: bytes) -> ImagenRGB:
    """Valida el FORMATO REAL (por contenido, no por extensión ni Content-Type) y las dimensiones leyendo
    solo la cabecera, y luego decodifica a RGB (aplica la orientación EXIF; la transparencia se compone sobre blanco)."""
    if not datos:
        raise ErrorServicio(400, "archivo_invalido", "El archivo está vacío.")
    try:
        img = Image.open(io.BytesIO(datos))
    except (UnidentifiedImageError, OSError, Image.DecompressionBombError):
        raise ErrorServicio(400, "archivo_invalido", "El archivo no es una imagen válida.")

    if img.format not in config.FORMATOS_ENTRADA:
        raise ErrorServicio(415, "formato_no_soportado",
                            f"Formato {img.format!r} no soportado. Use: {', '.join(sorted(config.FORMATOS_ENTRADA))}.")
    ancho, alto = img.size  # solo cabecera: todavía no se decodificó el raster
    if min(ancho, alto) < config.MIN_LADO:
        raise ErrorServicio(422, "dimensiones_invalidas", f"Cada lado debe medir al menos {config.MIN_LADO} px.")
    if max(ancho, alto) > config.MAX_LADO or ancho * alto > config.MAX_PIXELES:
        raise ErrorServicio(413, "imagen_demasiado_grande",
                            f"{ancho}x{alto} excede el límite ({config.MAX_PIXELES:,} px, lado máx. {config.MAX_LADO}).")
    formato = img.format
    try:
        img = ImageOps.exif_transpose(img)
        if img.mode in ("RGBA", "LA") or (img.mode == "P" and "transparency" in img.info):
            img = img.convert("RGBA")
            fondo = Image.new("RGB", img.size, (255, 255, 255))
            fondo.paste(img, mask=img.getchannel("A"))
            img = fondo
        else:
            img = img.convert("RGB")
        rgb = img.tobytes()
    except (OSError, ValueError, Image.DecompressionBombError):
        raise ErrorServicio(400, "archivo_invalido", "La imagen está corrupta o truncada.")
    ancho, alto = img.size
    return ImagenRGB(rgb, ancho, alto, formato, len(datos), hashlib.sha256(datos).hexdigest())


def codificar(rgb: bytes, ancho: int, alto: int, formato: str) -> tuple[bytes, str]:
    """PNG (sin pérdida) o JPEG calidad 95."""
    img = Image.frombytes("RGB", (ancho, alto), rgb)
    buf = io.BytesIO()
    if formato == "png":
        img.save(buf, "PNG", compress_level=1)
        return buf.getvalue(), "image/png"
    if formato == "jpeg":
        img.save(buf, "JPEG", quality=95)
        return buf.getvalue(), "image/jpeg"
    raise ValueError(formato)
