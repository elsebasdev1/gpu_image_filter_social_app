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
}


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
    raise ParametroInvalido(filtro)  # inalcanzable: validar_params ya lo rechazó
