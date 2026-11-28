package ec.edu.ups.upsglam.auth;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.upsglam.supabase.SupabaseAuthClient;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/**
 * Registro, inicio y cierre de sesión mediante Supabase Auth. El backend solo reenvía credenciales a Supabase y
 * devuelve sus tokens; no almacena contraseñas. El perfil se crea en la base con un trigger sobre auth.users.
 */
@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final SupabaseAuthClient auth;

    public AuthController(SupabaseAuthClient auth) {
        this.auth = auth;
    }

    public record RegistroRequest(
            @NotBlank @Email String email,
            @NotBlank @Size(min = 8, max = 72, message = "debe tener entre 8 y 72 caracteres") String password,
            @Pattern(regexp = "^[A-Za-z0-9_.]{3,30}$", message = "3-30 caracteres: letras, números, _ o .") String username,
            @Size(max = 60) String displayName) {}

    public record LoginRequest(@NotBlank @Email String email, @NotBlank String password) {}

    public record RefreshRequest(@NotBlank String refreshToken) {}

    public record Sesion(String accessToken, String refreshToken, long expiresIn, String tokenType, UsuarioAuth user) {}

    public record UsuarioAuth(String id, String email) {}

    @PostMapping("/register")
    public Mono<ResponseEntity<Object>> register(@Valid @RequestBody RegistroRequest r) {
        String username = r.username() == null ? null : r.username().toLowerCase();
        return auth.signUp(r.email(), r.password(), username, r.displayName()).flatMap(j -> {
            if (j.hasNonNull("access_token")) {   // confirmación automática activa: sesión inmediata
                return Mono.just(ResponseEntity.status(HttpStatus.CREATED).<Object>body(sesion(j)));
            }
            // sin sesión (requiere confirmar el correo): se inicia sesión explícitamente si es posible
            return auth.signIn(r.email(), r.password()).map(s -> ResponseEntity.status(HttpStatus.CREATED).<Object>body(sesion(s)))
                    .onErrorResume(e -> Mono.just(ResponseEntity.status(HttpStatus.CREATED).<Object>body(
                            java.util.Map.of("user", new UsuarioAuth(j.path("id").asText(j.path("user").path("id").asText()), r.email()),
                                    "message", "Cuenta creada; confirma tu correo para iniciar sesión."))));
        });
    }

    @PostMapping("/login")
    public Mono<Sesion> login(@Valid @RequestBody LoginRequest r) {
        return auth.signIn(r.email(), r.password()).map(AuthController::sesion);
    }

    @PostMapping("/refresh")
    public Mono<Sesion> refresh(@Valid @RequestBody RefreshRequest r) {
        return auth.refresh(r.refreshToken()).map(AuthController::sesion);
    }

    @PostMapping("/logout")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> logout(@AuthenticationPrincipal Jwt jwt) {
        return auth.signOut(jwt.getTokenValue());
    }

    private static Sesion sesion(JsonNode j) {
        JsonNode u = j.path("user");
        return new Sesion(j.path("access_token").asText(), j.path("refresh_token").asText(), j.path("expires_in").asLong(),
                j.path("token_type").asText("bearer"), new UsuarioAuth(u.path("id").asText(), u.path("email").asText()));
    }
}
