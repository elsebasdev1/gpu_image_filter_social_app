"""Referencia CPU SOLO PARA PRUEBAS (numpy, float64). No forma parte del servicio.

Implementa la misma definición matemática que los kernels: correlación con la máscara sin voltear
y extensión con ceros fuera de la imagen. Sirve para comparar los valores en float ANTES del
recorte a [0,255], no solo la imagen final.
"""

import numpy as np


def correlacion(plano: np.ndarray, mascara: np.ndarray) -> np.ndarray:
    k = mascara.shape[0]
    o = k // 2
    h, w = plano.shape
    pad = np.pad(plano.astype(np.float64), o)  # ceros
    salida = np.zeros((h, w))
    for mr in range(-o, o + 1):
        for mc in range(-o, o + 1):
            salida += mascara[mr + o, mc + o] * pad[o + mr:o + mr + h, o + mc:o + mc + w]
    return salida


def por_canal(rgb_hwc: np.ndarray, f) -> np.ndarray:
    """Aplica f a cada canal; devuelve (3, alto, ancho) float64."""
    return np.stack([f(rgb_hwc[:, :, c].astype(np.float64)) for c in range(3)])


def sobel(plano: np.ndarray) -> np.ndarray:
    gx = np.array([[-1, 0, 1], [-2, 0, 2], [-1, 0, 1]], dtype=np.float64)
    gy = np.array([[-1, -2, -1], [0, 0, 0], [1, 2, 1]], dtype=np.float64)
    return np.sqrt(correlacion(plano, gx) ** 2 + correlacion(plano, gy) ** 2)


def a_u8(valores: np.ndarray, desplazamiento: float = 0.0) -> np.ndarray:
    """Truncar hacia cero y recortar, como planos_a_rgb. Devuelve (alto, ancho, 3) uint8."""
    v = np.clip(np.trunc(valores + desplazamiento), 0, 255).astype(np.uint8)
    return np.transpose(v, (1, 2, 0))


SEPIA = np.array([[0.393, 0.769, 0.189], [0.349, 0.686, 0.168], [0.272, 0.534, 0.131]])
AZUL, AZUL_CLARO, AMARILLO = (np.array(c, dtype=np.float64) for c in ((0, 57, 118), (102, 136, 173), (252, 192, 0)))


def sepia(img_hwc: np.ndarray, intensidad: float) -> np.ndarray:
    """(3, alto, ancho) float64: clip(M*rgb, 0, 255) mezclado con el original (antes del recorte final)."""
    f = img_hwc.astype(np.float64)
    s = np.minimum(f @ SEPIA.T, 255.0)
    return np.transpose(f + (s - f) * intensidad, (2, 0, 1))


def ups_base(img_hwc: np.ndarray, i: float) -> np.ndarray:
    """Duotono + viñeta del efecto UPS (sin placa ni logo). Devuelve (3, alto, ancho) float64."""
    f = img_hwc.astype(np.float64)
    h, w, _ = f.shape
    L = ((0.299 * f[..., 0] + 0.587 * f[..., 1] + 0.114 * f[..., 2]) / 255.0)[..., None]
    duo = np.where(L < 0.5, AZUL + (AZUL_CLARO - AZUL) * (L / 0.5),
                   AZUL_CLARO + (AMARILLO - AZUL_CLARO) * ((L - 0.5) / 0.5))
    base = f + (duo - f) * i
    cx, cy = (w - 1) / 2, (h - 1) / 2
    yy, xx = np.mgrid[0:h, 0:w]
    d = np.sqrt((xx - cx) ** 2 + (yy - cy) ** 2) / np.sqrt(cx ** 2 + cy ** 2 + 1e-6)
    t = np.clip((d - 0.45) / 0.55, 0, 1)
    v = (i * 0.55 * t * t * (3 - 2 * t))[..., None]
    base = base + (AZUL - base) * v
    return np.transpose(base, (2, 0, 1))
