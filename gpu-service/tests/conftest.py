import sys
from pathlib import Path

import numpy as np
import pytest

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

from app.gpu.motor import MotorGPU, SinGPU  # noqa: E402


@pytest.fixture(scope="session")
def motor():
    """Un único contexto CUDA para toda la sesión, en el hilo principal (el dueño del contexto)."""
    m = MotorGPU(0)
    try:
        m.iniciar()
    except SinGPU as e:
        pytest.skip(f"Sin GPU: {e}")
    yield m
    m.cerrar()


@pytest.fixture
def rng():
    return np.random.default_rng(20260428)


def imagen_aleatoria(rng, ancho, alto):
    """(alto, ancho, 3) uint8"""
    return rng.integers(0, 256, size=(alto, ancho, 3), dtype=np.uint8)
