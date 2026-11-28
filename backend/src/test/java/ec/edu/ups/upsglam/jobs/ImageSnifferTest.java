package ec.edu.ups.upsglam.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class ImageSnifferTest {
    private static byte[] bytes(int... v) {
        byte[] b = new byte[v.length];
        for (int i = 0; i < v.length; i++) b[i] = (byte) v[i];
        return b;
    }

    @Test
    void detectaJpegPngYBmpPorContenido() {
        assertThat(ImageSniffer.detectar(bytes(0xFF, 0xD8, 0xFF, 0xE0))).isEqualTo(new ImageSniffer.Tipo("jpg", "image/jpeg"));
        assertThat(ImageSniffer.detectar(bytes(0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A))).isEqualTo(new ImageSniffer.Tipo("png", "image/png"));
        assertThat(ImageSniffer.detectar(bytes('B', 'M', 0, 0))).isEqualTo(new ImageSniffer.Tipo("bmp", "image/bmp"));
    }

    @Test
    void rechazaOtrosFormatosYBasura() {
        assertThat(ImageSniffer.detectar("GIF89a".getBytes())).isNull();
        assertThat(ImageSniffer.detectar("<html>".getBytes())).isNull();
        assertThat(ImageSniffer.detectar("%PDF-1.7".getBytes())).isNull();
        assertThat(ImageSniffer.detectar(bytes('R', 'I', 'F', 'F', 0, 0, 0, 0, 'W', 'E', 'B', 'P'))).isNull();
    }

    @Test
    void entradasCortasOVaciasNoLanzanExcepcion() {
        assertThat(ImageSniffer.detectar(new byte[0])).isNull();
        assertThat(ImageSniffer.detectar(bytes(0xFF))).isNull();
        assertThat(ImageSniffer.detectar(bytes(0xFF, 0xD8))).isNull();
        assertThat(ImageSniffer.detectar(bytes(0x89, 'P', 'N', 'G'))).isNull();   // PNG truncado (<8 bytes)
        assertThat(ImageSniffer.detectar(bytes('B'))).isNull();
    }

    @Test
    void laExtensionDelNombreNoImportaSoloElContenido() {
        // un texto renombrado .jpg sigue sin ser imagen: aquí solo llegan bytes
        assertThat(ImageSniffer.detectar("esto no es una imagen.jpg".getBytes())).isNull();
    }
}
