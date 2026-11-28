"""Catálogo de filtros del servicio: parámetros permitidos, máscaras y validación.

`kind` replica `public.filters.kind` de la base de datos. Este módulo no usa CUDA.
"""

from __future__ import annotations

from dataclasses import dataclass

MASCARAS_MEDIA = (3, 9, 21)


class ParametroInvalido(ValueError):
    """Filtro desconocido o parámetros no permitidos; la capa HTTP lo traduce a 422."""


@dataclass(frozen=True)
class Plan:
    """Cómo ejecutar un filtro ya validado."""

    filtro: str
    kernel: str                      # nombre del kernel CUDA del filtro
    mascara: tuple[float, ...] | None  # None si el kernel no usa máscara externa
    tam_mascara: int
    desplazamiento: float            # se suma antes de convertir a u8 (solo visualización)
    canal_en_y: bool = True          # True: grid.y = 3 (un plano por canal); False: un hilo procesa los 3 canales
    intensidad: float | None = None  # solo sepia y ups


def _media(k: int) -> tuple[float, ...]:
    return (1.0 / (k * k),) * (k * k)


NITIDEZ = (0.0, -1.0, 0.0, -1.0, 5.0, -1.0, 0.0, -1.0, 0.0)
LAPLACIANO = (0.0, 1.0, 0.0, 1.0, -4.0, 1.0, 0.0, 1.0, 0.0)

# nombre -> (kind, parámetros permitidos con su dominio)
CATALOGO = {
    "media": ("convolution", {"mask": MASCARAS_MEDIA}),
    "nitidez": ("convolution", {}),
    "laplaciano": ("convolution", {}),
    "sobel": ("convolution", {}),
    "sepia": ("transform", {"intensity": (0.0, 1.0)}),
    "ups": ("composition", {"intensity": (0.0, 1.0)}),
}

INTENSIDAD_DEFECTO = {"sepia": 1.0, "ups": 0.8}


def filtros_disponibles() -> list[str]:
    return list(CATALOGO)


def validar_params(filtro: str, params: dict | None) -> dict:
    """Devuelve los parámetros normalizados (con valores por defecto) o lanza ParametroInvalido."""
    if filtro not in CATALOGO:
        raise ParametroInvalido(f"Filtro desconocido: {filtro!r}. Disponibles: {', '.join(CATALOGO)}.")
    permitidos = CATALOGO[filtro][1]
    params = dict(params or {})
    extra = set(params) - set(permitidos)
    if extra:
        raise ParametroInvalido(
            f"Parámetros no permitidos para {filtro!r}: {', '.join(sorted(extra))}. "
            f"Permitidos: {', '.join(permitidos) or 'ninguno'}."
        )
    if filtro == "media":
        mask = params.get("mask", 3)
        if isinstance(mask, bool) or mask not in MASCARAS_MEDIA:
            raise ParametroInvalido(f"mask debe ser uno de {MASCARAS_MEDIA}, se recibió {mask!r}.")
        return {"mask": int(mask)}
    if filtro in ("sepia", "ups"):
        v = params.get("intensity", INTENSIDAD_DEFECTO[filtro])
        lo, hi = permitidos["intensity"]
        if isinstance(v, bool) or not isinstance(v, (int, float)) or not (lo <= float(v) <= hi):
            raise ParametroInvalido(f"intensity debe ser un número entre {lo} y {hi}, se recibió {v!r}.")
        return {"intensity": float(v)}
    return {}


def planificar(filtro: str, params: dict | None) -> Plan:
    p = validar_params(filtro, params)
    if filtro == "media":
        k = p["mask"]
        return Plan(filtro, "convolucionGPU", _media(k), k, 0.0)
    if filtro == "nitidez":
        return Plan(filtro, "convolucionGPU", NITIDEZ, 3, 0.0)
    if filtro == "laplaciano":
        return Plan(filtro, "convolucionGPU", LAPLACIANO, 3, 128.0)
    if filtro == "sobel":
        return Plan(filtro, "sobelGPU", None, 0, 0.0)
    if filtro == "sepia":
        return Plan(filtro, "sepiaGPU", None, 0, 0.0, canal_en_y=False, intensidad=p["intensity"])
    if filtro == "ups":
        return Plan(filtro, "upsGPU", None, 0, 0.0, canal_en_y=False, intensidad=p["intensity"])
    raise ParametroInvalido(filtro)  # inalcanzable: validar_params ya lo rechazó


def geometria_logo(ancho: int, alto: int, logo_w: int, logo_h: int) -> dict:
    """Posición del logo y de su placa (esquina inferior derecha). Función pura, probada sin GPU.

    El logo ocupa ~30 % del ancho (máx. 16 % del alto), conserva su proporción y deja un margen de
    3 % del lado menor. La placa añade un relleno de 12 % de la altura del logo. Si la imagen es tan
    pequeña que no cabe, el rectángulo se recorta al borde (el kernel comprueba límites).
    """
    lw = max(1, round(0.30 * ancho))
    lh = max(1, round(lw * logo_h / logo_w))
    if lh > 0.16 * alto:
        lh = max(1, round(0.16 * alto))
        lw = max(1, round(lh * logo_w / logo_h))
    margen = max(1, round(0.03 * min(ancho, alto)))
    pad = max(1, round(0.12 * lh))
    x1, y1 = ancho - margen, alto - margen
    px1, py1 = x1, y1
    px0, py0 = max(0, x1 - lw - 2 * pad), max(0, y1 - lh - 2 * pad)
    return {
        "lx": px1 - pad - lw, "ly": py1 - pad - lh, "lw": lw, "lh": lh,
        "px0": px0, "py0": py0, "px1": px1, "py1": py1, "radio": pad,
    }
