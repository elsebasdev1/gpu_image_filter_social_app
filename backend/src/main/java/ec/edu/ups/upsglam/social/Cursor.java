package ec.edu.ups.upsglam.social;

import ec.edu.ups.upsglam.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.UUID;
import org.springframework.http.HttpStatus;

/**
 * Cursor de paginación por clave (keyset): el par (created_at, id) del último elemento entregado. A diferencia de
 * OFFSET, no repite ni omite elementos cuando se publican nuevos mientras el usuario hace scroll, y su costo no crece
 * con la profundidad. Se entrega como texto opaco (base64url).
 */
public record Cursor(OffsetDateTime ts, UUID id) {

    public String codificar() {
        String raw = ts.toInstant() + "|" + id;
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    /** null o vacío = primera página. Un cursor mal formado es un error del cliente (422), no un 500. */
    public static Cursor decodificar(String texto) {
        if (texto == null || texto.isBlank()) return null;
        try {
            String raw = new String(Base64.getUrlDecoder().decode(texto), StandardCharsets.UTF_8);
            int i = raw.indexOf('|');
            return new Cursor(OffsetDateTime.ofInstant(Instant.parse(raw.substring(0, i)), ZoneOffset.UTC), UUID.fromString(raw.substring(i + 1)));
        } catch (RuntimeException e) {
            throw ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "cursor_invalido", "El cursor no es válido; usa el nextCursor de la respuesta anterior.");
        }
    }
}
