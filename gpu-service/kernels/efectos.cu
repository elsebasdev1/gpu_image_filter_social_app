// Efectos que NO son convolución: transformación de color (sepia) y composición institucional (UPS).
// Ambos operan por píxel sobre los 3 planos float32 (plano c empieza en c*n) y NO necesitan vecinos,
// por lo que no hay tratamiento de bordes: cada hilo lee y escribe solo su píxel. Distribución 1D
// (un hilo por píxel, grid.y = 1): un hilo procesa los 3 canales de su píxel.

__device__ __forceinline__ float mezcla(float a, float b, float t) { return a + (b - a) * t; }

__device__ __forceinline__ float suavizado(float e0, float e1, float x)
{
    float t = fminf(fmaxf((x - e0) / (e1 - e0), 0.0f), 1.0f);
    return t * t * (3.0f - 2.0f * t);
}

// ---------------------------------------------------------------------------------------------
// SEPIA (transformación de color).  s = clamp(M * rgb, 0, 255);  salida = mezcla(original, s, intensidad)
//   M = [0.393 0.769 0.189; 0.349 0.686 0.168; 0.272 0.534 0.131]
// ---------------------------------------------------------------------------------------------
extern "C" __global__
void sepiaGPU(const float *in, float *out, int n, float intensidad)
{
    int idx = blockIdx.x * blockDim.x + threadIdx.x;
    if (idx >= n) return;
    float r = in[idx], g = in[n + idx], b = in[2 * n + idx];
    float sr = fminf(0.393f * r + 0.769f * g + 0.189f * b, 255.0f);
    float sg = fminf(0.349f * r + 0.686f * g + 0.168f * b, 255.0f);
    float sb = fminf(0.272f * r + 0.534f * g + 0.131f * b, 255.0f);
    out[idx]         = mezcla(r, sr, intensidad);
    out[n + idx]     = mezcla(g, sg, intensidad);
    out[2 * n + idx] = mezcla(b, sb, intensidad);
}

// ---------------------------------------------------------------------------------------------
// EFECTO UPS (composición institucional). Colores del logotipo oficial:
//   AZUL #003976 = (0,57,118)   AZUL CLARO #6688AD = (102,136,173)   AMARILLO #FCC000 = (252,192,0)
// Pasos por píxel (intensidad i en [0,1]):
//   1) DUOTONO: L = (0.299R + 0.587G + 0.114B)/255; color = degradado AZUL(L=0) -> AZUL CLARO(0.5)
//      -> AMARILLO(1);  base = mezcla(original, color, i)                      [transformación de color]
//   2) VIÑETA: d = distancia al centro normalizada (esquina = 1);
//      base = mezcla(base, AZUL, i * 0.55 * suavizado(0.45, 1, d))             [transformación espacial]
//   3) COMPOSICIÓN DEL LOGO (siempre, no depende de i), esquina inferior derecha:
//      a) placa blanca de esquinas redondeadas (distancia con signo, borde antialias de 1 px):
//         base = mezcla(base, blanco, 0.88 * cobertura)
//      b) logotipo RGBA con mezcla alfa:  base = mezcla(base, rgb_logo, alfa_logo)
//         Si el logo se reduce, se promedian s*s muestras bilineales (s = min(4, ceil(escala))) con
//         pesos alfa (alfa premultiplicada) para evitar halos y aliasing.
// La geometría (lx,ly,lw,lh, placa y radio) la calcula el anfitrión (geometria_logo) y se pasa por argumento.
// ---------------------------------------------------------------------------------------------
__device__ __forceinline__ void tap_logo(const unsigned char *logo, int lw0, int lh0, float u, float v,
                                         float *acc_r, float *acc_g, float *acc_b, float *acc_a)
{
    // bilineal con "clamp to edge"; u,v en píxeles del logo (centro de píxel en +0.5)
    float fu = u - 0.5f, fv = v - 0.5f;
    int x0 = (int)floorf(fu), y0 = (int)floorf(fv);
    float tx = fu - x0, ty = fv - y0;
    for (int j = 0; j < 2; ++j) {
        for (int i = 0; i < 2; ++i) {
            int xx = min(max(x0 + i, 0), lw0 - 1);
            int yy = min(max(y0 + j, 0), lh0 - 1);
            float w = (i ? tx : 1.0f - tx) * (j ? ty : 1.0f - ty);
            const unsigned char *p = logo + 4 * (yy * lw0 + xx);
            float a = p[3] / 255.0f;
            *acc_r += w * a * p[0];
            *acc_g += w * a * p[1];
            *acc_b += w * a * p[2];
            *acc_a += w * a;
        }
    }
}

extern "C" __global__
void upsGPU(const float *in, float *out, int width, int height, float intensidad,
            const unsigned char *logo, int logo_w, int logo_h,
            int lx, int ly, int lw, int lh,
            int px0, int py0, int px1, int py1, int radio)
{
    int idx = blockIdx.x * blockDim.x + threadIdx.x;
    int n = width * height;
    if (idx >= n) return;
    int x = idx % width, y = idx / width;

    float r = in[idx], g = in[n + idx], b = in[2 * n + idx];

    // 1) duotono
    float L = (0.299f * r + 0.587f * g + 0.114f * b) / 255.0f;
    const float A0 = 0.f, A1 = 57.f, A2 = 118.f;        // azul
    const float B0 = 102.f, B1 = 136.f, B2 = 173.f;     // azul claro
    const float C0 = 252.f, C1 = 192.f, C2 = 0.f;       // amarillo
    float dr, dg, db;
    if (L < 0.5f) { float t = L / 0.5f; dr = mezcla(A0, B0, t); dg = mezcla(A1, B1, t); db = mezcla(A2, B2, t); }
    else          { float t = (L - 0.5f) / 0.5f; dr = mezcla(B0, C0, t); dg = mezcla(B1, C1, t); db = mezcla(B2, C2, t); }
    r = mezcla(r, dr, intensidad); g = mezcla(g, dg, intensidad); b = mezcla(b, db, intensidad);

    // 2) viñeta hacia el azul institucional
    float cx = 0.5f * (width - 1), cy = 0.5f * (height - 1);
    float ddx = x - cx, ddy = y - cy;
    float d = sqrtf(ddx * ddx + ddy * ddy) / sqrtf(cx * cx + cy * cy + 1e-6f);
    float vig = intensidad * 0.55f * suavizado(0.45f, 1.0f, d);
    r = mezcla(r, A0, vig); g = mezcla(g, A1, vig); b = mezcla(b, A2, vig);

    // 3a) placa blanca redondeada (distancia con signo a un rectángulo redondeado)
    if (px1 > px0 && x >= px0 - 2 && x < px1 + 2 && y >= py0 - 2 && y < py1 + 2) {
        float hx = 0.5f * (px1 - px0), hy = 0.5f * (py1 - py0);
        float qx = fabsf(x + 0.5f - (px0 + hx)) - (hx - radio);
        float qy = fabsf(y + 0.5f - (py0 + hy)) - (hy - radio);
        float sd = sqrtf(fmaxf(qx, 0.0f) * fmaxf(qx, 0.0f) + fmaxf(qy, 0.0f) * fmaxf(qy, 0.0f))
                 + fminf(fmaxf(qx, qy), 0.0f) - radio;
        float cobertura = fminf(fmaxf(0.5f - sd, 0.0f), 1.0f);
        float a = 0.88f * cobertura;
        r = mezcla(r, 255.f, a); g = mezcla(g, 255.f, a); b = mezcla(b, 255.f, a);
    }

    // 3b) logotipo con mezcla alfa
    if (lw > 0 && lh > 0 && x >= lx && x < lx + lw && y >= ly && y < ly + lh) {
        float sx = (float)logo_w / lw, sy = (float)logo_h / lh;
        int s = (int)ceilf(fmaxf(sx, sy));
        s = min(max(s, 1), 4);
        float ar = 0.f, ag = 0.f, ab = 0.f, aa = 0.f;
        for (int j = 0; j < s; ++j) {
            for (int i = 0; i < s; ++i) {
                float u = ((x - lx) + (i + 0.5f) / s) * sx;
                float v = ((y - ly) + (j + 0.5f) / s) * sy;
                tap_logo(logo, logo_w, logo_h, u, v, &ar, &ag, &ab, &aa);
            }
        }
        float inv = 1.0f / (s * s);
        float alfa = aa * inv;
        if (aa > 1e-6f) {
            float lr = ar / aa, lg = ag / aa, lb = ab / aa;   // color sin premultiplicar
            r = mezcla(r, lr, alfa); g = mezcla(g, lg, alfa); b = mezcla(b, lb, alfa);
        }
    }

    out[idx] = r; out[n + idx] = g; out[2 * n + idx] = b;
}
