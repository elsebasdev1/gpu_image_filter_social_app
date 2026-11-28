package ec.edu.ups.upsglam.config;

import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Configuración PÚBLICA para la app: así la APK solo necesita la URL de la API (se cambia de entorno sin recompilar) y obtiene de aquí
 * la dirección de Realtime, la clave `anon` de Supabase (pública por diseño: solo habilita lo que RLS permite) y las políticas de imágenes.
 * Nunca expone secretos de servidor.
 */
@RestController
public class ConfigController {
    private final AppProperties props;
    private final int maxLongSide;
    private final int jpegQuality;

    public ConfigController(AppProperties props, @Value("${upsglam.client.max-long-side:1920}") int maxLongSide,
                            @Value("${upsglam.client.jpeg-quality:85}") int jpegQuality) {
        this.props = props;
        this.maxLongSide = maxLongSide;
        this.jpegQuality = jpegQuality;
    }

    @GetMapping("/api/config")
    public Map<String, Object> config() {
        String base = props.supabase().publicUrl().replaceAll("/+$", "");
        return Map.of(
                "apiVersion", "1.0.0",
                "supabase", Map.of("url", base, "anonKey", props.supabase().anonKey(),
                        "realtimeUrl", base.replaceFirst("^http", "ws") + "/realtime/v1/websocket"),
                "images", Map.of("maxLongSidePx", maxLongSide, "jpegQuality", jpegQuality, "maxUploadBytes", props.limits().maxUpload().toBytes(),
                        "accepted", List.of("image/jpeg", "image/png", "image/bmp"), "avatarMaxBytes", 2 * 1024 * 1024),
                "processing", Map.of("suggestedPollMs", List.of(100, 150, 250, 500), "timeoutSeconds", props.gpu().jobTimeout().toSeconds()),
                "limits", Map.of("captionMax", 500, "commentMax", 500, "defaultPageSize", props.limits().defaultPageSize(), "maxPageSize", props.limits().maxPageSize()));
    }
}
