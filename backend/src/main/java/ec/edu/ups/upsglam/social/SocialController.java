package ec.edu.ups.upsglam.social;

import ec.edu.ups.upsglam.common.Usuario;
import ec.edu.ups.upsglam.social.SocialDtos.*;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

/** API social estilo Instagram. Ver docs/api.md. El usuario siempre se toma del JWT, nunca de parámetros. */
@RestController
public class SocialController {
    private final SocialService social;

    public SocialController(SocialService social) {
        this.social = social;
    }

    // ---- feed y publicaciones
    @GetMapping("/api/feed")
    public Mono<PaginaCursor<PostDto>> feed(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String cursor, @RequestParam(required = false) Integer limit) {
        return social.feed(Usuario.id(jwt), cursor, limit);
    }

    @PostMapping("/api/posts")
    public Mono<ResponseEntity<PostDto>> publicar(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody PublicarRequest r) {
        return social.publicar(Usuario.id(jwt), r.jobId(), r.caption())
                .map(p -> ResponseEntity.status(HttpStatus.CREATED).location(URI.create("/api/posts/" + p.id())).body(p));
    }

    @GetMapping("/api/posts/{id}")
    public Mono<PostDto> post(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return social.post(id, Usuario.id(jwt));
    }

    @PatchMapping("/api/posts/{id}")
    public Mono<PostDto> editar(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @Valid @RequestBody EditarPostRequest r) {
        return social.editar(id, Usuario.id(jwt), r.caption());
    }

    @DeleteMapping("/api/posts/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> borrar(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return social.borrar(id, Usuario.id(jwt));
    }

    // ---- remix
    @GetMapping("/api/posts/{id}/remixes")
    public Mono<PaginaCursor<PostDto>> remixes(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestParam(required = false) String cursor,
                                               @RequestParam(required = false) Integer limit) {
        return social.remixes(id, Usuario.id(jwt), cursor, limit);
    }

    @GetMapping("/api/posts/{id}/chain")
    public Mono<List<PostDto>> cadena(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return social.cadena(id, Usuario.id(jwt));
    }

    // ---- me gusta
    @PutMapping("/api/posts/{id}/like")
    public Mono<LikeDto> like(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return social.like(id, Usuario.id(jwt));
    }

    @DeleteMapping("/api/posts/{id}/like")
    public Mono<LikeDto> quitarLike(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return social.quitarLike(id, Usuario.id(jwt));
    }

    @GetMapping("/api/posts/{id}/likes")
    public Mono<PaginaCursor<LikerDto>> likers(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestParam(required = false) String cursor,
                                               @RequestParam(required = false) Integer limit) {
        return social.likers(id, Usuario.id(jwt), cursor, limit);
    }

    // ---- comentarios
    @GetMapping("/api/posts/{id}/comments")
    public Mono<PaginaCursor<ComentarioDto>> comentarios(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @RequestParam(required = false) String cursor,
                                                         @RequestParam(required = false) Integer limit) {
        return social.comentarios(id, Usuario.id(jwt), cursor, limit);
    }

    @PostMapping("/api/posts/{id}/comments")
    public Mono<ResponseEntity<ComentarioDto>> comentar(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @Valid @RequestBody ComentarioRequest r) {
        return social.comentar(id, Usuario.id(jwt), r.body()).map(c -> ResponseEntity.status(HttpStatus.CREATED).body(c));
    }

    @DeleteMapping("/api/posts/{id}/comments/{commentId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public Mono<Void> borrarComentario(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id, @PathVariable UUID commentId) {
        return social.borrarComentario(id, commentId, Usuario.id(jwt));
    }

    // ---- usuarios
    @GetMapping("/api/users")
    public Mono<List<AutorDto>> buscar(@RequestParam String q, @RequestParam(required = false) Integer limit) {
        return social.buscar(q, limit);
    }

    @GetMapping("/api/users/{username}")
    public Mono<PerfilPublicoDto> perfil(@AuthenticationPrincipal Jwt jwt, @PathVariable String username) {
        return social.perfil(username, Usuario.id(jwt));
    }

    @GetMapping("/api/users/{username}/posts")
    public Mono<PaginaCursor<PostDto>> postsDeUsuario(@AuthenticationPrincipal Jwt jwt, @PathVariable String username, @RequestParam(required = false) String cursor,
                                                      @RequestParam(required = false) Integer limit) {
        return social.deUsuario(Usuario.id(jwt), username, cursor, limit);
    }
}
