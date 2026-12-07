package ec.edu.ups.upsglam.social;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.config.AppProperties;
import ec.edu.ups.upsglam.jobs.JobRepository;
import ec.edu.ups.upsglam.profile.ProfileRepository;
import ec.edu.ups.upsglam.social.PostRepository.*;
import ec.edu.ups.upsglam.social.SocialDtos.*;
import ec.edu.ups.upsglam.supabase.StorageClient;
import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/**
 * Lógica social estilo Instagram. Autorización en el servidor: el usuario siempre sale del JWT; editar/borrar exige ser el
 * dueño (403 si la publicación existe pero es ajena, 404 si no existe); el dueño de una publicación también puede borrar
 * comentarios ajenos en ella. Todas las operaciones son no bloqueantes.
 */
@Service
public class SocialService {
    private static final Logger log = LoggerFactory.getLogger(SocialService.class);

    private final PostRepository posts;
    private final JobRepository jobs;
    private final ProfileRepository profiles;
    private final StorageClient storage;
    private final AppProperties props;

    public SocialService(PostRepository posts, JobRepository jobs, ProfileRepository profiles, StorageClient storage, AppProperties props) {
        this.posts = posts;
        this.jobs = jobs;
        this.profiles = profiles;
        this.storage = storage;
        this.props = props;
    }

    // ------------------------------------------------------------------------------------------- utilidades
    int limite(Integer pedido) {
        return Math.max(1, Math.min(pedido == null ? props.limits().defaultPageSize() : pedido, props.limits().maxPageSize()));
    }

    String avatarUrl(String path) {
        return path == null ? null : storage.publicObjectUrl(StorageClient.POSTS, path);
    }

    AutorDto autor(UUID id, String username, String displayName, String avatarPath) {
        return new AutorDto(id, username, displayName, avatarUrl(avatarPath));
    }

    PostDto dto(PostRow r, UUID me) {
        return new PostDto(r.id(), autor(r.userId(), r.username(), r.displayName(), r.avatarPath()),
                storage.publicObjectUrl(StorageClient.POSTS, r.imagePath()), r.width(), r.height(), r.filter(), r.caption(),
                r.likeCount(), r.commentCount(), r.likedByMe(), r.userId().equals(me), r.createdAt(),
                r.parentId() == null ? null : new RemixOrigenDto(r.parentId(), r.parentUserId(), r.parentUsername(), r.parentDisplayName()), r.remixCount());
    }

    ComentarioDto dto(ComentarioRow r, UUID me) {
        return new ComentarioDto(r.id(), r.postId(), autor(r.userId(), r.username(), r.displayName(), r.avatarPath()), r.body(), r.userId().equals(me), r.createdAt());
    }

    /** Recibe limit+1 filas: si hay una de más existe otra página, y el cursor apunta al último elemento entregado. */
    <R, T> PaginaCursor<T> pagina(List<R> filas, int limite, Function<R, T> aDto, Function<R, Cursor> aCursor) {
        boolean hayMas = filas.size() > limite;
        List<R> visibles = hayMas ? filas.subList(0, limite) : filas;
        return new PaginaCursor<>(visibles.stream().map(aDto).toList(), hayMas ? aCursor.apply(visibles.get(visibles.size() - 1)).codificar() : null);
    }

    private Mono<PostRow> existente(UUID postId, UUID me) {
        return posts.find(postId, me).switchIfEmpty(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "post_no_encontrado", "La publicación no existe.")));
    }

    // ------------------------------------------------------------------------------------------- publicaciones
    /**
     * Publica el resultado de un procesamiento propio. La copia a `posts` (público) se hace dentro de Storage, sin pasar los
     * bytes por el backend. Si el INSERT falla después de copiar, se borra la copia (compensación) para no dejar huérfanos.
     */
    public Mono<PostDto> publicar(UUID me, UUID jobId, String caption) {
        String texto = caption == null ? "" : caption.strip();
        return jobs.findOne(jobId, me)
                .switchIfEmpty(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "job_no_encontrado", "No existe ese procesamiento.")))
                .flatMap(job -> {
                    if (!"DONE".equals(job.status()) || job.resultPath() == null)
                        return Mono.<PostDto>error(ApiException.of(HttpStatus.CONFLICT, "job_no_listo", "Solo se publican procesamientos terminados (estado actual: " + job.status() + ")."));
                    return posts.jobYaPublicado(jobId).flatMap(ya -> {
                        if (ya) return Mono.<PostDto>error(yaPublicado());
                        UUID postId = UUID.randomUUID();
                        String destino = me + "/" + postId + ".jpg";
                        return storage.copy(StorageClient.RESULTS, job.resultPath(), StorageClient.POSTS, destino)
                                .then(Mono.defer(() -> posts.insertar(postId, me, jobId, texto, destino, job.width(), job.height())))
                                .onErrorResume(DuplicateKeyException.class, e -> compensar(destino).then(Mono.error(yaPublicado())))   // carrera: otro envío ganó
                                .onErrorResume(e -> !(e instanceof ApiException), e -> compensar(destino).then(Mono.error(e)))
                                .then(Mono.defer(() -> post(postId, me)))
                                .doOnSuccess(p -> log.info("post publicado postId={} userId={} jobId={}", postId, me, jobId));
                    });
                });
    }

    private static ApiException yaPublicado() {
        return ApiException.of(HttpStatus.CONFLICT, "ya_publicado", "Este resultado ya fue publicado.");
    }

    private Mono<Void> compensar(String path) {
        return storage.delete(StorageClient.POSTS, List.of(path)).onErrorResume(e -> {
            log.warn("no se pudo borrar la copia huérfana {}: {}", path, e.getMessage());
            return Mono.empty();
        });
    }

    public Mono<PostDto> post(UUID id, UUID me) {
        return existente(id, me).map(r -> dto(r, me));
    }

    public Mono<PostDto> editar(UUID id, UUID me, String caption) {
        return existente(id, me).flatMap(p -> p.userId().equals(me)
                ? posts.actualizarCaption(id, me, caption.strip()).then(Mono.defer(() -> post(id, me)))
                : Mono.<PostDto>error(ApiException.of(HttpStatus.FORBIDDEN, "prohibido", "Solo el autor puede editar la publicación.")));
    }

    public Mono<Void> borrar(UUID id, UUID me) {
        return existente(id, me).flatMap(p -> {
            if (!p.userId().equals(me)) return Mono.<Void>error(ApiException.of(HttpStatus.FORBIDDEN, "prohibido", "Solo el autor puede borrar la publicación."));
            return posts.borrar(id, me).then(Mono.defer(() -> compensar(p.imagePath())));   // archivo: mejor esfuerzo
        });
    }

    public Mono<PaginaCursor<PostDto>> feed(UUID me, String cursor, Integer limite) {
        int l = limite(limite);
        Cursor c = Cursor.decodificar(cursor);
        return posts.feed(me, c, l + 1).collectList().map(filas -> pagina(filas, l, r -> dto(r, me), r -> new Cursor(r.createdAt(), r.id())));
    }

    public Mono<PaginaCursor<PostDto>> deUsuario(UUID me, String username, String cursor, Integer limite) {
        int l = limite(limite);
        Cursor c = Cursor.decodificar(cursor);
        return profiles.findByUsername(username.toLowerCase())
                .switchIfEmpty(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "usuario_no_encontrado", "No existe ese usuario.")))
                .flatMap(u -> posts.deUsuario(me, u.id(), c, l + 1).collectList())
                .map(filas -> pagina(filas, l, r -> dto(r, me), r -> new Cursor(r.createdAt(), r.id())));
    }

    // ------------------------------------------------------------------------------------------- remix
    /** Remixes directos de una publicación (las que se hicieron aplicando un filtro sobre su foto). */
    public Mono<PaginaCursor<PostDto>> remixes(UUID postId, UUID me, String cursor, Integer limite) {
        int l = limite(limite);
        Cursor c = Cursor.decodificar(cursor);
        return existente(postId, me).then(Mono.defer(() -> posts.remixes(me, postId, c, l + 1).collectList()))
                .map(filas -> pagina(filas, l, r -> dto(r, me), r -> new Cursor(r.createdAt(), r.id())));
    }

    /** Linaje de una publicación: de la foto original a la propia publicación, pasando por cada remix. */
    public Mono<List<PostDto>> cadena(UUID postId, UUID me) {
        return existente(postId, me).then(Mono.defer(() -> posts.cadena(me, postId).collectList())).map(filas -> filas.stream().map(r -> dto(r, me)).toList());
    }

    // ------------------------------------------------------------------------------------------- me gusta
    /** Idempotente: dar "me gusta" dos veces deja un solo like (PUT). Devuelve el estado y el contador actual. */
    public Mono<LikeDto> like(UUID postId, UUID me) {
        return existente(postId, me).then(Mono.defer(() -> posts.darLike(postId, me))).then(Mono.defer(() -> posts.contarLikes(postId))).map(n -> new LikeDto(true, n));
    }

    public Mono<LikeDto> quitarLike(UUID postId, UUID me) {
        return existente(postId, me).then(Mono.defer(() -> posts.quitarLike(postId, me))).then(Mono.defer(() -> posts.contarLikes(postId))).map(n -> new LikeDto(false, n));
    }

    public Mono<PaginaCursor<LikerDto>> likers(UUID postId, UUID me, String cursor, Integer limite) {
        int l = limite(limite);
        Cursor c = Cursor.decodificar(cursor);
        return existente(postId, me).then(Mono.defer(() -> posts.likers(postId, c, l + 1).collectList()))
                .map(filas -> pagina(filas, l, r -> new LikerDto(autor(r.userId(), r.username(), r.displayName(), r.avatarPath()), r.likedAt()),
                        r -> new Cursor(r.likedAt(), r.userId())));
    }

    // ------------------------------------------------------------------------------------------- comentarios
    public Mono<PaginaCursor<ComentarioDto>> comentarios(UUID postId, UUID me, String cursor, Integer limite) {
        int l = limite(limite);
        Cursor c = Cursor.decodificar(cursor);
        return existente(postId, me).then(Mono.defer(() -> posts.comentarios(postId, c, l + 1).collectList()))
                .map(filas -> pagina(filas, l, r -> dto(r, me), r -> new Cursor(r.createdAt(), r.id())));
    }

    public Mono<ComentarioDto> comentar(UUID postId, UUID me, String body) {
        return existente(postId, me).then(Mono.defer(() -> posts.insertarComentario(postId, me, body.strip())))
                .flatMap(posts::comentario).map(r -> dto(r, me));
    }

    /** Puede borrar el autor del comentario o el dueño de la publicación (moderación, como Instagram). */
    public Mono<Void> borrarComentario(UUID postId, UUID comentarioId, UUID me) {
        return posts.comentario(comentarioId).filter(c -> c.postId().equals(postId))
                .switchIfEmpty(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "comentario_no_encontrado", "El comentario no existe en esa publicación.")))
                .flatMap(c -> c.userId().equals(me) || c.postOwner().equals(me)
                        ? posts.borrarComentario(comentarioId).then()
                        : Mono.<Void>error(ApiException.of(HttpStatus.FORBIDDEN, "prohibido", "Solo el autor del comentario o el dueño de la publicación pueden borrarlo.")));
    }

    // ------------------------------------------------------------------------------------------- usuarios
    public Mono<PerfilPublicoDto> perfil(String username, UUID me) {
        return profiles.findByUsername(username.toLowerCase())
                .switchIfEmpty(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "usuario_no_encontrado", "No existe ese usuario.")))
                .flatMap(p -> posts.contarDeUsuario(p.id()).map(n -> new PerfilPublicoDto(p.id(), p.username(), p.displayName(), p.bio(),
                        avatarUrl(p.avatarPath()), n, p.id().equals(me), p.createdAt())));
    }

    /** Búsqueda por prefijo del usuario o nombre visible. Se escapan los comodines de LIKE (`_` es válido en un username). */
    public Mono<List<AutorDto>> buscar(String q, Integer limite) {
        String texto = q == null ? "" : q.strip().toLowerCase();
        if (texto.isEmpty() || texto.length() > 30)
            return Mono.error(ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "consulta_invalida", "q debe tener entre 1 y 30 caracteres."));
        String escapado = texto.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
        return profiles.buscar(escapado, texto, Math.min(limite(limite), 20)).collectList()
                .map(l -> l.stream().map(u -> autor(u.id(), u.username(), u.displayName(), u.avatarPath())).toList());
    }
}
