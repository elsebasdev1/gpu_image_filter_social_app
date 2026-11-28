// Convolución 2D (media, nitidez, laplaciano). ES EL KERNEL DE LA PRÁCTICA 02 con una única
// modificación, justificada y validada en tests/test_filtros.py:
//   * la práctica procesaba UN canal (gris); aquí blockIdx.y selecciona el canal (0=R,1=G,2=B)
//     y se desplaza `plano` elementos en la entrada y en la salida. Para un solo canal el
//     resultado es bit a bit el de la práctica.
// Conservado: un píxel de salida por hilo, distribución 1D en X, extensión con CEROS en los
// bordes (los vecinos fuera de la imagen no suman), acumulación en float32, máscara en orden fila-columna.
//
// Convolución (correlación, máscara sin voltear, como en la práctica): salida = Σ entrada*máscara.

extern "C" __global__
void convolucionGPU(const float *img_in, float *img_out, const float *mascara,
                    int mask_size, int width, int height)
{
    int idx = blockIdx.x * blockDim.x + threadIdx.x;
    int n = width * height;
    if (idx >= n) return;

    const float *entrada = img_in  + (size_t)blockIdx.y * n;   // plano del canal
    float       *salida  = img_out + (size_t)blockIdx.y * n;

    int row = idx / width;
    int col = idx % width;
    int offset = mask_size / 2;
    float suma = 0.0f;

    for (int mr = -offset; mr <= offset; ++mr) {
        for (int mc = -offset; mc <= offset; ++mc) {
            int img_r = row + mr;
            int img_c = col + mc;
            if (img_r >= 0 && img_r < height && img_c >= 0 && img_c < width) {
                suma += entrada[img_r * width + img_c]
                      * mascara[(mr + offset) * mask_size + (mc + offset)];
            }
        }
    }
    salida[idx] = suma;
}
