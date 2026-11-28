// Sobel: magnitud del gradiente, sqrt(Gx^2 + Gy^2), por canal (blockIdx.y = canal).
// Son DOS convoluciones 3x3 (Gx, Gy) más una combinación no lineal (raíz de la suma de cuadrados);
// se calculan en el mismo hilo para leer cada vecino una sola vez.
// Mismo esquema que convolucionGPU: un píxel por hilo, 1D en X, ceros fuera de la imagen, float32.
//   Gx = [-1 0 1; -2 0 2; -1 0 1]     Gy = [-1 -2 -1; 0 0 0; 1 2 1]
// La magnitud puede superar 255 (máx. teórico 1140); en la visualización se recorta a [0,255].

extern "C" __global__
void sobelGPU(const float *img_in, float *img_out, int width, int height)
{
    int idx = blockIdx.x * blockDim.x + threadIdx.x;
    int n = width * height;
    if (idx >= n) return;

    const float *entrada = img_in  + (size_t)blockIdx.y * n;
    float       *salida  = img_out + (size_t)blockIdx.y * n;

    const float GX[9] = {-1.f, 0.f, 1.f, -2.f, 0.f, 2.f, -1.f, 0.f, 1.f};
    const float GY[9] = {-1.f, -2.f, -1.f, 0.f, 0.f, 0.f, 1.f, 2.f, 1.f};

    int row = idx / width;
    int col = idx % width;
    float gx = 0.0f, gy = 0.0f;

    for (int mr = -1; mr <= 1; ++mr) {
        for (int mc = -1; mc <= 1; ++mc) {
            int img_r = row + mr;
            int img_c = col + mc;
            if (img_r >= 0 && img_r < height && img_c >= 0 && img_c < width) {
                float v = entrada[img_r * width + img_c];
                gx += v * GX[(mr + 1) * 3 + (mc + 1)];
                gy += v * GY[(mr + 1) * 3 + (mc + 1)];
            }
        }
    }
    salida[idx] = sqrtf(gx * gx + gy * gy);
}
