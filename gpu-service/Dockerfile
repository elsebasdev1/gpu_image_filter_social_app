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
    apt-get install -y -qq --no-install-recommends build-essential python3 python3-dev curl ca-certificates librsvg2-bin && \
    rm -rf /var/lib/apt/lists/*

COPY --from=ghcr.io/astral-sh/uv:0.13.9 /uv /bin/uv
WORKDIR /app
COPY requirements.txt .
RUN uv venv /opt/venv --python /usr/bin/python3 && \
    uv pip install --python /opt/venv/bin/python -r requirements.txt

# Logotipo oficial UPS (SVG -> PNG RGBA 1024 px). Se descarga al construir; el repositorio no versiona imágenes.
ARG LOGO_URL=https://www.ups.edu.ec/documents/20121/50266/logoupscolor.svg
RUN mkdir -p /app/recursos && curl -fsSL "$LOGO_URL" -o /tmp/logo.svg && \
    rsvg-convert -w 1024 /tmp/logo.svg -o /app/recursos/ups_logo.png && rm /tmp/logo.svg

COPY app ./app
COPY kernels ./kernels
COPY tests ./tests
COPY pytest.ini .

# Usuario sin privilegios con HOME propio (caché de compilación de PyCUDA)
RUN useradd --create-home --uid 10001 app
USER app

EXPOSE 8000
HEALTHCHECK --interval=15s --timeout=5s --start-period=60s --retries=3 \
  CMD python -c "import urllib.request,sys; sys.exit(0 if urllib.request.urlopen('http://127.0.0.1:8000/health').status==200 else 1)"
CMD ["python", "-m", "app"]
