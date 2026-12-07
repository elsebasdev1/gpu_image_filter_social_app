package ec.edu.ups.upsglam.social;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.DatabaseClient.GenericExecuteSpec;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Publicaciones, "me gusta" y comentarios. Los contadores se calculan en la consulta (índices por post_id), así nunca se desincronizan. */
@Repository
public class PostRepository {
    public record PostRow(UUID id, UUID userId, String username, String displayName, String avatarPath, String filter, String caption,
                          String imagePath, Integer width, Integer height, OffsetDateTime createdAt, long likeCount, long commentCount,
                          boolean likedByMe, UUID parentId, UUID parentUserId, String parentUsername, String parentDisplayName,
                          long remixCount) {}

    public record ComentarioRow(UUID id, UUID postId, UUID userId, String body, OffsetDateTime createdAt, String username, String displayName,
                                String avatarPath, UUID postOwner) {}

    public record LikerRow(UUID userId, String username, String displayName, String avatarPath, OffsetDateTime likedAt) {}

    public record UsuarioRow(UUID id, String username, String displayName, String avatarPath) {}

    private static final String POST_SELECT = """
            select p.id, p.user_id, pr.username, pr.display_name, pr.avatar_path, p.filter_code, p.caption, p.image_path, p.width, p.height, p.created_at,
                   (select count(*) from likes l where l.post_id = p.id) as like_count,
                   (select count(*) from comments c where c.post_id = p.id) as comment_count,
                   exists (select 1 from likes l where l.post_id = p.id and l.user_id = :me) as liked_by_me,
                   p.parent_post_id, pp.user_id as parent_user_id, ppr.username as parent_username, ppr.display_name as parent_display_name,
                   (select count(*) from posts r where r.parent_post_id = p.id) as remix_count
            """;

    /** Une el autor y, si es un remix, la publicación original con su autor. */
    private static final String POST_JOINS = """
              join profiles pr on pr.id = p.user_id
              left join posts pp on pp.id = p.parent_post_id
              left join profiles ppr on ppr.id = pp.user_id
            """;

    private static final String POST = POST_SELECT + " from posts p " + POST_JOINS;

    private static final String COMENTARIO = """
            select c.id, c.post_id, c.user_id, c.body, c.created_at, pr.username, pr.display_name, pr.avatar_path, p.user_id as post_owner
              from comments c join profiles pr on pr.id = c.user_id join posts p on p.id = c.post_id
            """;

    private final DatabaseClient db;

    public PostRepository(DatabaseClient db) {
        this.db = db;
    }

    private static GenericExecuteSpec cursor(GenericExecuteSpec s, Cursor c) {
        return c == null ? s.bindNull("ts", OffsetDateTime.class).bindNull("cid", UUID.class) : s.bind("ts", c.ts()).bind("cid", c.id());
    }

    private static PostRow aPost(io.r2dbc.spi.Readable r) {
        return new PostRow(r.get("id", UUID.class), r.get("user_id", UUID.class), r.get("username", String.class), r.get("display_name", String.class),
                r.get("avatar_path", String.class), r.get("filter_code", String.class), r.get("caption", String.class), r.get("image_path", String.class),
                r.get("width", Integer.class), r.get("height", Integer.class), r.get("created_at", OffsetDateTime.class),
                r.get("like_count", Long.class), r.get("comment_count", Long.class), Boolean.TRUE.equals(r.get("liked_by_me", Boolean.class)),
                r.get("parent_post_id", UUID.class), r.get("parent_user_id", UUID.class), r.get("parent_username", String.class),
                r.get("parent_display_name", String.class), r.get("remix_count", Long.class));
    }

    private static ComentarioRow aComentario(io.r2dbc.spi.Readable r) {
        return new ComentarioRow(r.get("id", UUID.class), r.get("post_id", UUID.class), r.get("user_id", UUID.class), r.get("body", String.class),
                r.get("created_at", OffsetDateTime.class), r.get("username", String.class), r.get("display_name", String.class),
                r.get("avatar_path", String.class), r.get("post_owner", UUID.class));
    }

    // ------------------------------------------------------------------------------------------- publicaciones
    public Mono<PostRow> find(UUID id, UUID me) {
        return db.sql(POST + " where p.id = :id").bind("me", me).bind("id", id).map(PostRepository::aPost).one();
    }

    /** Feed cronológico (más reciente primero). Se piden limit+1 filas para saber si hay otra página. */
    public Flux<PostRow> feed(UUID me, Cursor c, int limitPlusOne) {
        return cursor(db.sql(POST + " where (cast(:ts as timestamptz) is null or (p.created_at, p.id) < (cast(:ts as timestamptz), cast(:cid as uuid)))"
                + " order by p.created_at desc, p.id desc limit :l").bind("me", me).bind("l", limitPlusOne), c).map(PostRepository::aPost).all();
    }

    public Flux<PostRow> deUsuario(UUID me, UUID autor, Cursor c, int limitPlusOne) {
        return cursor(db.sql(POST + " where p.user_id = :autor and (cast(:ts as timestamptz) is null or (p.created_at, p.id) < (cast(:ts as timestamptz), cast(:cid as uuid)))"
                + " order by p.created_at desc, p.id desc limit :l").bind("me", me).bind("autor", autor).bind("l", limitPlusOne), c).map(PostRepository::aPost).all();
    }

    /** Remixes directos de una publicación, del más reciente al más antiguo. */
    public Flux<PostRow> remixes(UUID me, UUID padre, Cursor c, int limitPlusOne) {
        return cursor(db.sql(POST + " where p.parent_post_id = :padre and (cast(:ts as timestamptz) is null or (p.created_at, p.id) < (cast(:ts as timestamptz), cast(:cid as uuid)))"
                + " order by p.created_at desc, p.id desc limit :l").bind("me", me).bind("padre", padre).bind("l", limitPlusOne), c).map(PostRepository::aPost).all();
    }

    /** Cadena de ascendientes de una publicación (la raíz primero y la propia publicación al final), hasta 25 niveles. */
    public Flux<PostRow> cadena(UUID me, UUID id) {
        return db.sql("""
                with recursive cadena as (
                    select id, parent_post_id, 0 as nivel from posts where id = :id
                    union all
                    select p.id, p.parent_post_id, c.nivel + 1 from posts p join cadena c on p.id = c.parent_post_id where c.nivel < 24)
                """ + POST_SELECT + ", c.nivel from cadena c join posts p on p.id = c.id " + POST_JOINS + " order by c.nivel desc")
                .bind("me", me).bind("id", id).map(PostRepository::aPost).all();
    }

    public Mono<Long> contarDeUsuario(UUID autor) {
        return db.sql("select count(*) as n from posts where user_id = :u").bind("u", autor).map(r -> r.get("n", Long.class)).one();
    }

    public Mono<Boolean> jobYaPublicado(UUID jobId) {
        return db.sql("select 1 as x from posts where job_id = :j").bind("j", jobId).map(r -> true).one().defaultIfEmpty(false);
    }

    public Mono<Void> insertar(UUID id, UUID userId, UUID jobId, String caption, String imagePath, Integer width, Integer height) {
        GenericExecuteSpec s = db.sql("""
                insert into posts (id, user_id, job_id, caption, image_path, width, height, parent_post_id)
                values (:id, :u, :j, :c, :p, :w, :h, (select source_post_id from processing_jobs where id = :j))""").bind("id", id).bind("u", userId).bind("j", jobId).bind("c", caption == null ? "" : caption).bind("p", imagePath);
        s = width == null ? s.bindNull("w", Integer.class) : s.bind("w", width);
        s = height == null ? s.bindNull("h", Integer.class) : s.bind("h", height);
        return s.then();
    }

    public Mono<Long> actualizarCaption(UUID id, UUID userId, String caption) {
        return db.sql("update posts set caption = :c where id = :id and user_id = :u").bind("c", caption).bind("id", id).bind("u", userId).fetch().rowsUpdated();
    }

    /** Borra la publicación; sus likes y comentarios caen en cascada. El procesamiento original (historial) se conserva. */
    public Mono<Long> borrar(UUID id, UUID userId) {
        return db.sql("delete from posts where id = :id and user_id = :u").bind("id", id).bind("u", userId).fetch().rowsUpdated();
    }

    // ------------------------------------------------------------------------------------------- me gusta
    public Mono<Void> darLike(UUID postId, UUID userId) {
        return db.sql("insert into likes (post_id, user_id) values (:p, :u) on conflict do nothing").bind("p", postId).bind("u", userId).then();
    }

    public Mono<Void> quitarLike(UUID postId, UUID userId) {
        return db.sql("delete from likes where post_id = :p and user_id = :u").bind("p", postId).bind("u", userId).then();
    }

    public Mono<Long> contarLikes(UUID postId) {
        return db.sql("select count(*) as n from likes where post_id = :p").bind("p", postId).map(r -> r.get("n", Long.class)).one();
    }

    public Mono<Boolean> existe(UUID postId) {
        return db.sql("select 1 as x from posts where id = :p").bind("p", postId).map(r -> true).one().defaultIfEmpty(false);
    }

    public Flux<LikerRow> likers(UUID postId, Cursor c, int limitPlusOne) {
        return cursor(db.sql("""
                select l.user_id, pr.username, pr.display_name, pr.avatar_path, l.created_at
                  from likes l join profiles pr on pr.id = l.user_id
                 where l.post_id = :p and (cast(:ts as timestamptz) is null or (l.created_at, l.user_id) < (cast(:ts as timestamptz), cast(:cid as uuid)))
                 order by l.created_at desc, l.user_id desc limit :l""").bind("p", postId).bind("l", limitPlusOne), c)
                .map(r -> new LikerRow(r.get("user_id", UUID.class), r.get("username", String.class), r.get("display_name", String.class),
                        r.get("avatar_path", String.class), r.get("created_at", OffsetDateTime.class))).all();
    }

    // ------------------------------------------------------------------------------------------- comentarios
    /** Comentarios en orden cronológico (los más antiguos primero, como Instagram). */
    public Flux<ComentarioRow> comentarios(UUID postId, Cursor c, int limitPlusOne) {
        return cursor(db.sql(COMENTARIO + " where c.post_id = :p and (cast(:ts as timestamptz) is null or (c.created_at, c.id) > (cast(:ts as timestamptz), cast(:cid as uuid)))"
                + " order by c.created_at, c.id limit :l").bind("p", postId).bind("l", limitPlusOne), c).map(PostRepository::aComentario).all();
    }

    public Mono<UUID> insertarComentario(UUID postId, UUID userId, String body) {
        return db.sql("insert into comments (post_id, user_id, body) values (:p, :u, :b) returning id").bind("p", postId).bind("u", userId).bind("b", body)
                .map(r -> r.get("id", UUID.class)).one();
    }

    public Mono<ComentarioRow> comentario(UUID id) {
        return db.sql(COMENTARIO + " where c.id = :id").bind("id", id).map(PostRepository::aComentario).one();
    }

    public Mono<Long> borrarComentario(UUID id) {
        return db.sql("delete from comments where id = :id").bind("id", id).fetch().rowsUpdated();
    }
}
