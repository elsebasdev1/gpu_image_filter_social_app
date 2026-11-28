// Kernels auxiliares: no son filtros. Pasan la imagen RGB entrelazada (u8) a TRES PLANOS float32
// (R, G, B contiguos: plano c empieza en c*n) y de vuelta, para que los filtros usen el mismo
// patrón "un píxel de salida por hilo" en cada canal.
// Distribución: 1D, un hilo por píxel, idx = blockIdx.x*blockDim.x + threadIdx.x, guardia idx >= n.

extern "C" __global__
void rgb_a_planos(const unsigned char *rgb, float *planos, int n)
{
    int idx = blockIdx.x * blockDim.x + threadIdx.x;
    if (idx >= n) return;
    planos[idx]         = (float)rgb[3 * idx];
    planos[n + idx]     = (float)rgb[3 * idx + 1];
    planos[2 * n + idx] = (float)rgb[3 * idx + 2];
}

// Visualización: sumar desplazamiento (128 en el laplaciano), truncar hacia cero como int() y
// recortar a [0,255]. Un NaN (píxel no procesado) se convierte en 0 por la comparación negada.
extern "C" __global__
void planos_a_rgb(const float *planos, unsigned char *rgb, int n, float desplazamiento)
{
    int idx = blockIdx.x * blockDim.x + threadIdx.x;
    if (idx >= n) return;
    for (int c = 0; c < 3; ++c) {
        int v = (int)(planos[c * n + idx] + desplazamiento);
        if (!(v > 0)) v = 0;
        if (v > 255) v = 255;
        rgb[3 * idx + c] = (unsigned char)v;
    }
}
