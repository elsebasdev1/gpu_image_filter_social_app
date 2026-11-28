"""Corrección de los filtros de convolución en GPU frente a la referencia numpy.

Qué se compara: los VALORES float32 de la GPU antes del recorte (devolver_flotantes=True) contra
float64 en CPU, y la imagen u8 final contra el recorte de esa referencia (±1 por truncamiento).
"""

import numpy as np
import pytest

from app.gpu import filtros
from app.gpu.motor import ErrorProcesamiento
from conftest import imagen_aleatoria
from referencia import a_u8, correlacion, por_canal, sobel

pytestmark = pytest.mark.gpu

CASOS = [
    ("media", {"mask": 3}),
    ("media", {"mask": 9}),
    ("media", {"mask": 21}),
    ("nitidez", {}),
    ("laplaciano", {}),
    ("sobel", {}),
]


def referencia(img, filtro, params):
    plan = filtros.planificar(filtro, params)
    if filtro == "sobel":
        return por_canal(img, sobel), plan.desplazamiento
    k = plan.tam_mascara
    m = np.array(plan.mascara, dtype=np.float64).reshape(k, k)
    return por_canal(img, lambda p: correlacion(p, m)), plan.desplazamiento


@pytest.mark.parametrize("filtro,params", CASOS)
@pytest.mark.parametrize("ancho,alto,hilos", [(17, 13, 64), (40, 40, 256), (3, 3, 1024), (33, 5, 128)])
def test_valores_float_y_u8_coinciden_con_referencia(motor, rng, filtro, params, ancho, alto, hilos):
    img = imagen_aleatoria(rng, ancho, alto)
    r = motor.procesar(img.tobytes(), ancho, alto, filtro, params, hilos, devolver_flotantes=True)
    ref, desp = referencia(img, filtro, params)
    assert r.flotantes.shape == (3, alto, ancho)
    np.testing.assert_allclose(r.flotantes, ref, rtol=1e-4, atol=1e-2)       # antes del recorte
    gpu_u8 = np.frombuffer(r.rgb, dtype=np.uint8).reshape(alto, ancho, 3)
    dif = np.abs(gpu_u8.astype(int) - a_u8(ref, desp).astype(int))
    assert dif.max() <= 1, f"u8 difiere hasta {dif.max()}"


def test_media_valores_conocidos_con_bordes(motor):
    """5x5 constante 90, media 3x3, ceros fuera: esquina 4/9, borde 6/9, interior 9/9."""
    img = np.full((5, 5, 3), 90, dtype=np.uint8)
    r = motor.procesar(img.tobytes(), 5, 5, "media", {"mask": 3}, 64, devolver_flotantes=True)
    f = r.flotantes[0]
    assert f[2, 2] == pytest.approx(90.0, abs=1e-3)
    assert f[0, 2] == pytest.approx(60.0, abs=1e-3)   # borde: 6 vecinos dentro
    assert f[0, 0] == pytest.approx(40.0, abs=1e-3)   # esquina: 4 vecinos dentro


def test_laplaciano_valores_conocidos(motor):
    """Constante 90: interior 0 (+128 visual), borde -90, esquina -180 (se recorta a 0)."""
    img = np.full((5, 5, 3), 90, dtype=np.uint8)
    r = motor.procesar(img.tobytes(), 5, 5, "laplaciano", {}, 64, devolver_flotantes=True)
    f = r.flotantes[1]
    assert f[2, 2] == pytest.approx(0.0, abs=1e-3)
    assert f[0, 2] == pytest.approx(-90.0, abs=1e-3)
    assert f[0, 0] == pytest.approx(-180.0, abs=1e-3)
    u8 = np.frombuffer(r.rgb, dtype=np.uint8).reshape(5, 5, 3)
    assert u8[2, 2, 0] == 128 and u8[0, 0, 0] == 0 and u8[0, 2, 0] == 38


def test_nitidez_constante_conserva_el_interior(motor):
    img = np.full((7, 7, 3), 50, dtype=np.uint8)
    r = motor.procesar(img.tobytes(), 7, 7, "nitidez", {}, 64, devolver_flotantes=True)
    assert r.flotantes[2, 3, 3] == pytest.approx(50.0, abs=1e-3)
    assert r.flotantes[2, 0, 0] == pytest.approx(150.0, abs=1e-3)   # 5*50 - 2*50 (solo 2 vecinos)


def test_sobel_borde_vertical(motor):
    """Escalón 0|100: en el interior, junto al borde, |G| = 400 (1+2+1 = 4 filas ponderadas)."""
    img = np.zeros((5, 6, 3), dtype=np.uint8)
    img[:, 3:, :] = 100
    r = motor.procesar(img.tobytes(), 6, 5, "sobel", {}, 64, devolver_flotantes=True)
    f = r.flotantes[0]
    assert f[2, 2] == pytest.approx(400.0, abs=1e-3) and f[2, 3] == pytest.approx(400.0, abs=1e-3)
    assert f[2, 1] == 0.0 and f[2, 4] == 0.0       # zonas planas
    assert f[2, 5] == pytest.approx(400.0, abs=1e-3)  # borde derecho: la extensión con ceros crea un salto 100 -> 0
    assert f[0, 2] == pytest.approx(np.hypot(300.0, 100.0), rel=1e-5)   # fila superior: ceros arriba
    u8 = np.frombuffer(r.rgb, dtype=np.uint8).reshape(5, 6, 3)
    assert u8[2, 2, 0] == 255   # 400 se recorta


def test_los_canales_son_independientes(motor, rng):
    """Canal c de la salida = filtro aplicado solo al canal c (equivale a la práctica en gris)."""
    gris = rng.integers(0, 256, size=(11, 9), dtype=np.uint8)
    img = np.stack([gris, np.zeros_like(gris), 255 - gris], axis=-1)
    r = motor.procesar(img.tobytes(), 9, 11, "media", {"mask": 3}, 64, devolver_flotantes=True)
    m = np.full((3, 3), 1 / 9)
    np.testing.assert_allclose(r.flotantes[0], correlacion(gris, m), rtol=1e-4, atol=1e-2)
    np.testing.assert_allclose(r.flotantes[1], 0.0, atol=1e-6)
    np.testing.assert_allclose(r.flotantes[2], correlacion(255 - gris, m), rtol=1e-4, atol=1e-2)


def test_ningun_pixel_sin_procesar(motor, rng):
    """La salida se prellena con NaN; tras el filtro no debe quedar ninguno (cobertura total de hilos)."""
    img = imagen_aleatoria(rng, 61, 37)
    r = motor.procesar(img.tobytes(), 61, 37, "media", {"mask": 3}, 128, devolver_flotantes=True)
    assert not np.isnan(r.flotantes).any()


def test_metricas_de_lanzamiento(motor, rng):
    """100x100 con 256 hilos: ceil(10000/256)=40 bloques en X, 3 canales en Y."""
    img = imagen_aleatoria(rng, 100, 100)
    r = motor.procesar(img.tobytes(), 100, 100, "nitidez", {}, 256)
    assert r.bloque == (256, 1) and r.grid == (40, 3)
    assert r.hilos_totales == 40 * 3 * 256 * 1 == 30720
    t = r.tiempos
    assert t.kernel_ms > 0 and t.h2d_ms > 0 and t.d2h_ms > 0
    assert t.gpu_total_ms == pytest.approx(t.h2d_ms + t.kernel_ms + t.auxiliares_ms + t.d2h_ms)


def test_imagen_grande_y_sin_fugas_de_vram(motor, rng):
    """16 Mpx (límite del servicio) completa, y la VRAM libre vuelve al valor inicial tras cada corrida."""
    ancho = alto = 4000
    img = rng.integers(0, 256, size=ancho * alto * 3, dtype=np.uint8).tobytes()
    antes = motor.memoria_libre_mb()
    for _ in range(3):
        r = motor.procesar(img, ancho, alto, "media", {"mask": 3}, 256)
        assert len(r.rgb) == ancho * alto * 3
    assert abs(motor.memoria_libre_mb() - antes) <= 4


def test_entradas_invalidas_no_tocan_la_gpu(motor):
    img = bytes(27)
    with pytest.raises(filtros.ParametroInvalido):
        motor.procesar(img, 3, 3, "inexistente")
    with pytest.raises(filtros.ParametroInvalido):
        motor.procesar(img, 3, 3, "media", {"mask": 5})
    with pytest.raises(filtros.ParametroInvalido):
        motor.procesar(img, 3, 3, "nitidez", {"mask": 3})
    with pytest.raises(ErrorProcesamiento):
        motor.procesar(bytes(10), 3, 3, "nitidez")           # tamaño de buffer incoherente
    with pytest.raises(ErrorProcesamiento):
        motor.procesar(img, 3, 3, "nitidez", {}, 4096)       # más hilos que el máximo de la GPU


def test_el_motor_sigue_sano_tras_un_error(motor, rng):
    with pytest.raises(filtros.ParametroInvalido):
        motor.procesar(bytes(27), 3, 3, "media", {"mask": 4})
    img = imagen_aleatoria(rng, 8, 8)
    assert len(motor.procesar(img.tobytes(), 8, 8, "sobel").rgb) == 8 * 8 * 3
