package ec.edu.ups.upsglam.profile;

import ec.edu.ups.upsglam.common.ApiException;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.codec.multipart.FilePart;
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
    private final AvatarService avatars;

    public ProfileController(ProfileRepository repo, AvatarService avatars) {
        this.repo = repo;
        this.avatars = avatars;
    }

    public record PerfilDto(UUID id, String email, String username, String displayName, String bio, String avatarUrl, OffsetDateTime createdAt) {}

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

    /** Foto de perfil (multipart `image`, JPEG/PNG ≤ 2 MB). Reemplaza la anterior. */
    @PutMapping(path = "/avatar", consumes = org.springframework.http.MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<PerfilDto> subirAvatar(@AuthenticationPrincipal Jwt jwt, @RequestPart("image") FilePart image) {
        return DataBufferUtils.join(image.content(), AvatarService.MAX_BYTES).map(buf -> {
            byte[] b = new byte[buf.readableByteCount()];
            buf.read(b);
            DataBufferUtils.release(buf);
            return b;
        }).flatMap(bytes -> avatars.subir(Usuario.id(jwt), bytes)).map(p -> dto(p, jwt.getClaimAsString("email")));
    }

    @DeleteMapping("/avatar")
    public Mono<PerfilDto> quitarAvatar(@AuthenticationPrincipal Jwt jwt) {
        return avatars.quitar(Usuario.id(jwt)).map(p -> dto(p, jwt.getClaimAsString("email")));
    }

    /** Mis publicaciones (cuadrícula de mi perfil) se consultan con GET /api/users/{mi username}/posts. */
    private PerfilDto dto(ProfileRepository.Perfil p, String email) {
        return new PerfilDto(p.id(), email, p.username(), p.displayName(), p.bio(), avatars.url(p.avatarPath()), p.createdAt());
    }
}
