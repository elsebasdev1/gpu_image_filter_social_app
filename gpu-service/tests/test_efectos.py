"""Sepia (transformación de color) y efecto UPS (composición): valores, región afectada y regla de mezcla."""

import numpy as np
import pytest

from app.gpu import filtros
from app.gpu.motor import RecursoNoDisponible
from conftest import imagen_aleatoria
from referencia import a_u8, sepia, ups_base

# ----------------------------------------------------------------------------- sin GPU
GEOMETRIAS = [(3, 3), (20, 10), (640, 480), (480, 640), (6000, 4000), (4000, 6000), (4000, 4000)]


@pytest.mark.parametrize("ancho,alto", GEOMETRIAS)
def test_geometria_logo_cabe_y_conserva_proporcion(ancho, alto):
    g = filtros.geometria_logo(ancho, alto, 1024, 281)
    assert 0 <= g["px0"] < g["px1"] <= ancho and 0 <= g["py0"] < g["py1"] <= alto
    assert g["px1"] <= ancho and g["py1"] <= alto
    if ancho >= 100 and alto >= 100:   # imágenes de tamaño real: el logo queda dentro de su placa
        assert g["px0"] <= g["lx"] and g["lx"] + g["lw"] <= g["px1"]
        assert g["py0"] <= g["ly"] and g["ly"] + g["lh"] <= g["py1"]
        assert abs(g["lw"] / g["lh"] - 1024 / 281) < 0.06
        assert g["lh"] <= 0.16 * alto + 1 and g["lw"] <= 0.30 * ancho + 1
        assert g["px1"] > ancho * 0.6 and g["py1"] > alto * 0.6   # esquina inferior derecha


def test_parametros_de_sepia_y_ups():
    assert filtros.validar_params("sepia", {}) == {"intensity": 1.0}
    assert filtros.validar_params("ups", {}) == {"intensity": 0.8}
    assert filtros.validar_params("ups", {"intensity": 0}) == {"intensity": 0.0}
    for malo in (1.5, -0.1, "alta", None, True, float("nan")):
        with pytest.raises(filtros.ParametroInvalido):
            filtros.validar_params("sepia", {"intensity": malo})
    with pytest.raises(filtros.ParametroInvalido):
        filtros.validar_params("ups", {"mask": 3})


# ----------------------------------------------------------------------------- GPU: sepia
@pytest.mark.gpu
@pytest.mark.parametrize("intensidad", [0.0, 0.3, 1.0])
def test_sepia_contra_referencia(motor, rng, intensidad):
    img = imagen_aleatoria(rng, 37, 21)
    r = motor.procesar(img.tobytes(), 37, 21, "sepia", {"intensity": intensidad}, 64, devolver_flotantes=True)
    ref = sepia(img, intensidad)
    np.testing.assert_allclose(r.flotantes, ref, rtol=1e-4, atol=1e-2)
    gpu = np.frombuffer(r.rgb, dtype=np.uint8).reshape(21, 37, 3)
    assert np.abs(gpu.astype(int) - a_u8(ref).astype(int)).max() <= 1
    if intensidad == 0.0:
        assert np.array_equal(gpu, img)   # intensidad 0 = identidad exacta


@pytest.mark.gpu
def test_sepia_valores_conocidos(motor):
    img = np.zeros((3, 3, 3), dtype=np.uint8)
    img[0, 0] = (100, 100, 100)
    img[0, 1] = (255, 255, 255)
    r = motor.procesar(img.tobytes(), 3, 3, "sepia", {}, 64, devolver_flotantes=True)
    assert r.flotantes[:, 0, 0] == pytest.approx([135.1, 120.3, 93.7], abs=1e-3)
    assert r.flotantes[:, 0, 1] == pytest.approx([255.0, 255.0, 238.935], abs=1e-3)   # R y G saturan antes de mezclar
    u8 = np.frombuffer(r.rgb, dtype=np.uint8).reshape(3, 3, 3)
    assert tuple(u8[0, 0]) == (135, 120, 93)


@pytest.mark.gpu
def test_sepia_y_ups_lanzan_grid_de_una_fila(motor, rng):
    img = imagen_aleatoria(rng, 100, 100).tobytes()
    for f in ("sepia", "ups"):
        r = motor.procesar(img, 100, 100, f, {}, 256)
        assert r.grid == (40, 1) and r.hilos_totales == 40 * 1 * 256 == 10240


# ----------------------------------------------------------------------------- GPU: efecto UPS
ANCHO, ALTO = 400, 300


def _ejecutar_ups(motor, rng, intensidad):
    img = imagen_aleatoria(rng, ANCHO, ALTO)
    r = motor.procesar(img.tobytes(), ANCHO, ALTO, "ups", {"intensity": intensidad}, 256, devolver_flotantes=True)
    g = r.detalles["logo"]
    return img, r, g


def _fuera_de_placa(g, margen=2):
    m = np.ones((ALTO, ANCHO), dtype=bool)
    m[max(0, g["py0"] - margen):g["py1"] + margen, max(0, g["px0"] - margen):g["px1"] + margen] = False
    return m


@pytest.mark.gpu
@pytest.mark.parametrize("intensidad", [0.0, 0.8, 1.0])
def test_ups_fuera_de_la_placa_es_duotono_mas_vineta(motor, rng, intensidad):
    img, r, g = _ejecutar_ups(motor, rng, intensidad)
    ref = ups_base(img, intensidad)
    fuera = _fuera_de_placa(g)
    np.testing.assert_allclose(r.flotantes[:, fuera], ref[:, fuera], rtol=1e-4, atol=5e-2)
    if intensidad == 0.0:   # sin duotono ni viñeta la imagen no cambia fuera de la placa
        gpu = np.frombuffer(r.rgb, dtype=np.uint8).reshape(ALTO, ANCHO, 3)
        assert np.array_equal(gpu[fuera], img[fuera])


@pytest.mark.gpu
def test_ups_la_region_afectada_es_solo_la_placa(motor, rng):
    img, r, g = _ejecutar_ups(motor, rng, 0.0)   # i=0: toda diferencia proviene de placa + logo
    gpu = np.frombuffer(r.rgb, dtype=np.uint8).reshape(ALTO, ANCHO, 3).astype(int)
    cambiado = (np.abs(gpu - img.astype(int)).max(axis=2) > 0)
    ys, xs = np.nonzero(cambiado)
    assert xs.min() >= g["px0"] - 1 and xs.max() <= g["px1"] and ys.min() >= g["py0"] - 1 and ys.max() <= g["py1"]
    interior = cambiado[g["py0"] + g["radio"]:g["py1"] - g["radio"], g["px0"] + g["radio"]:g["px1"] - g["radio"]]
    assert interior.mean() > 0.95   # la placa cubre (casi) todo su interior


@pytest.fixture
def logo_sintetico(motor):
    """Sustituye el logo por uno de prueba y restaura el oficial al terminar."""
    def poner(alfa):
        logo = np.zeros((20, 40, 4), dtype=np.uint8)
        logo[..., 0] = 255                  # rojo puro
        logo[..., 3] = alfa
        motor.cargar_logo(logo)
    yield poner
    motor._cargar_logo_por_defecto()


@pytest.mark.gpu
def test_ups_regla_de_mezcla_con_logo_opaco(motor, rng, logo_sintetico):
    logo_sintetico(255)
    img, r, g = _ejecutar_ups(motor, rng, 0.8)
    ref = ups_base(img, 0.8)
    gpu = np.frombuffer(r.rgb, dtype=np.uint8).reshape(ALTO, ANCHO, 3)
    # centro del logo, alfa = 1  ->  rojo puro
    cy, cx = g["ly"] + g["lh"] // 2, g["lx"] + g["lw"] // 2
    assert tuple(gpu[cy, cx]) == (255, 0, 0)
    # relleno de la placa (fuera del logo, lejos de las esquinas redondeadas)  ->  base*(1-0.88) + 255*0.88
    y, x = g["ly"] + g["lh"] // 2, g["px0"] + max(1, g["radio"] // 2)
    esperado = ref[:, y, x] * 0.12 + 255 * 0.88
    np.testing.assert_allclose(r.flotantes[:, y, x], esperado, atol=0.1)


@pytest.mark.gpu
def test_ups_logo_transparente_deja_solo_la_placa(motor, rng, logo_sintetico):
    logo_sintetico(0)
    img, r, g = _ejecutar_ups(motor, rng, 0.8)
    ref = ups_base(img, 0.8)
    cy, cx = g["ly"] + g["lh"] // 2, g["lx"] + g["lw"] // 2
    np.testing.assert_allclose(r.flotantes[:, cy, cx], ref[:, cy, cx] * 0.12 + 255 * 0.88, atol=0.1)


@pytest.mark.gpu
def test_ups_con_logo_oficial_dibuja_azul_y_amarillo(motor, rng):
    img, r, g = _ejecutar_ups(motor, rng, 0.8)
    gpu = np.frombuffer(r.rgb, dtype=np.uint8).reshape(ALTO, ANCHO, 3).astype(int)
    caja = gpu[g["ly"]:g["ly"] + g["lh"], g["lx"]:g["lx"] + g["lw"]].reshape(-1, 3)
    azul = (np.abs(caja - (0, 57, 118)).max(axis=1) < 40).mean()
    amarillo = (np.abs(caja - (252, 192, 0)).max(axis=1) < 40).mean()
    assert azul > 0.05 and amarillo > 0.005, (azul, amarillo)


@pytest.mark.gpu
def test_ups_sin_logo_falla_claro_y_el_resto_sigue(motor, rng):
    motor.cargar_logo(None)
    try:
        img = imagen_aleatoria(rng, 16, 16).tobytes()
        with pytest.raises(RecursoNoDisponible):
            motor.procesar(img, 16, 16, "ups", {})
        assert len(motor.procesar(img, 16, 16, "sepia").rgb) == 16 * 16 * 3
    finally:
        motor._cargar_logo_por_defecto()
    assert len(motor.procesar(img, 16, 16, "ups").rgb) == 16 * 16 * 3


@pytest.mark.gpu
@pytest.mark.parametrize("filtro", ["media", "nitidez", "laplaciano", "sobel", "sepia", "ups"])
@pytest.mark.parametrize("ancho,alto", [(3, 3), (5, 40), (1000, 7)])
def test_los_seis_filtros_en_tamanos_extremos(motor, rng, filtro, ancho, alto):
    img = imagen_aleatoria(rng, ancho, alto)
    r = motor.procesar(img.tobytes(), ancho, alto, filtro, {}, 256, devolver_flotantes=True)
    assert not np.isnan(r.flotantes).any()
    assert len(r.rgb) == ancho * alto * 3


@pytest.mark.gpu
def test_ups_16_megapixeles(motor, rng):
    img = rng.integers(0, 256, size=4000 * 4000 * 3, dtype=np.uint8).tobytes()
    antes = motor.memoria_libre_mb()
    r = motor.procesar(img, 4000, 4000, "ups", {})
    assert len(r.rgb) == 4000 * 4000 * 3 and r.tiempos.kernel_ms > 0
    assert abs(motor.memoria_libre_mb() - antes) <= 4
