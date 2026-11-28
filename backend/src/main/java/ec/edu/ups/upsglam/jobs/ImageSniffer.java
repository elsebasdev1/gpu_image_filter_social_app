package ec.edu.ups.upsglam.jobs;

/** Detección barata del formato por los primeros bytes (no se confía en la extensión ni en el Content-Type). */
public final class ImageSniffer {
    public record Tipo(String extension, String mime) {}

    private ImageSniffer() {}

    public static Tipo detectar(byte[] b) {
        if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) return new Tipo("jpg", "image/jpeg");
        if (b.length >= 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return new Tipo("png", "image/png");
        if (b.length >= 2 && b[0] == 'B' && b[1] == 'M') return new Tipo("bmp", "image/bmp");
        return null;
    }
}
