package ec.edu.ups.upsglam.common;

import java.util.UUID;
import org.springframework.security.oauth2.jwt.Jwt;

/** Identidad del usuario autenticado, tomada del JWT ya validado (claim `sub`). */
public final class Usuario {
    private Usuario() {}

    public static UUID id(Jwt jwt) {
        return UUID.fromString(jwt.getSubject());
    }
}
