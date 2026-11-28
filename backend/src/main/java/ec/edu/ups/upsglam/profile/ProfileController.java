package ec.edu.ups.upsglam.profile;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.common.Usuario;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

@RestController
@RequestMapping("/api/me")
public class ProfileController {
    private final ProfileRepository repo;

    public ProfileController(ProfileRepository repo) {
        this.repo = repo;
    }

    public record PerfilDto(UUID id, String email, String username, String displayName, String bio, OffsetDateTime createdAt) {}

    public record ActualizarPerfil(@Size(max = 60) String displayName, @Size(max = 200) String bio) {}

    /** Usuario autenticado + su perfil (relación 1:1 con auth.users). */
    @GetMapping
    public Mono<PerfilDto> yo(@AuthenticationPrincipal Jwt jwt) {
        return repo.find(Usuario.id(jwt)).map(p -> dto(p, jwt.getClaimAsString("email")))
                .switchIfEmpty(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "perfil_no_encontrado", "El usuario no tiene perfil.")));
    }

    @PatchMapping
    public Mono<PerfilDto> actualizar(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody ActualizarPerfil r) {
        return repo.update(Usuario.id(jwt), r.displayName(), r.bio()).map(p -> dto(p, jwt.getClaimAsString("email")));
    }

    private static PerfilDto dto(ProfileRepository.Perfil p, String email) {
        return new PerfilDto(p.id(), email, p.username(), p.displayName(), p.bio(), p.createdAt());
    }
}
