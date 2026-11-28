# syntax=docker/dockerfile:1.7
# Servicio GPU de UPSGlam (FastAPI + PyCUDA).
# La imagen aporta el TOOLKIT CUDA 13.4.3 (nvcc: PyCUDA compila los kernels en ejecución, de ahí -devel).
# El anfitrión aporta el CONTROLADOR NVIDIA; el NVIDIA Container Toolkit lo inyecta con `gpus: all`.
# Requisito: controlador del anfitrión con soporte CUDA >= 13.4.
FROM nvidia/cuda:13.4.3-devel-ubuntu24.04

ENV DEBIAN_FRONTEND=noninteractive PYTHONUNBUFFERED=1 PYTHONDONTWRITEBYTECODE=1 \
    NVIDIA_VISIBLE_DEVICES=all NVIDIA_DRIVER_CAPABILITIES=compute,utility \
    PATH="/opt/venv/bin:$PATH"

RUN apt-get update -qq && \
    apt-get install -y -qq --no-install-recommends build-essential python3 python3-dev && \
    rm -rf /var/lib/apt/lists/*

COPY --from=ghcr.io/astral-sh/uv:0.13.9 /uv /bin/uv
WORKDIR /app
COPY requirements.txt .
RUN uv venv /opt/venv --python /usr/bin/python3 && \
    uv pip install --python /opt/venv/bin/python -r requirements.txt

COPY app ./app
COPY kernels ./kernels
COPY tests ./tests
COPY pytest.ini .

# Usuario sin privilegios con HOME propio (caché de compilación de PyCUDA)
RUN useradd --create-home --uid 10001 app
USER app

EXPOSE 8000
CMD ["python", "-m", "app"]
