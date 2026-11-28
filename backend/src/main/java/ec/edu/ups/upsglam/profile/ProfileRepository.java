package ec.edu.ups.upsglam.profile;

import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.Parameter;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Mono;

@Repository
public class ProfileRepository {
    public record Perfil(UUID id, String username, String displayName, String bio, String avatarPath, OffsetDateTime createdAt) {}

    private final DatabaseClient db;

    public ProfileRepository(DatabaseClient db) {
        this.db = db;
    }

    public Mono<Perfil> find(UUID id) {
        return db.sql("select id, username, display_name, bio, avatar_path, created_at from profiles where id = :id")
                .bind("id", id)
                .map(r -> new Perfil(r.get("id", UUID.class), r.get("username", String.class), r.get("display_name", String.class),
                        r.get("bio", String.class), r.get("avatar_path", String.class), r.get("created_at", OffsetDateTime.class)))
                .one();
    }

    public Mono<Perfil> findByUsername(String username) {
        return db.sql("select id, username, display_name, bio, avatar_path, created_at from profiles where username = :u")
                .bind("u", username).map(r -> new Perfil(r.get("id", UUID.class), r.get("username", String.class), r.get("display_name", String.class),
                        r.get("bio", String.class), r.get("avatar_path", String.class), r.get("created_at", OffsetDateTime.class))).one();
    }

    /** Búsqueda por prefijo del nombre de usuario o del nombre visible (sin distinguir mayúsculas). `prefijo` ya viene escapado para LIKE. */
    public reactor.core.publisher.Flux<ec.edu.ups.upsglam.social.PostRepository.UsuarioRow> buscar(String prefijo, String exacto, int limite) {
        return db.sql("""
                select id, username, display_name, avatar_path from profiles
                 where username like :p escape '\\' or lower(display_name) like :p escape '\\'
                 order by (username = :e) desc, username limit :l""").bind("p", prefijo + "%").bind("e", exacto).bind("l", limite)
                .map(r -> new ec.edu.ups.upsglam.social.PostRepository.UsuarioRow(r.get("id", UUID.class), r.get("username", String.class),
                        r.get("display_name", String.class), r.get("avatar_path", String.class))).all();
    }

    public Mono<Void> fijarAvatar(UUID id, String path) {
        return (path == null ? db.sql("update profiles set avatar_path = null where id = :id") : db.sql("update profiles set avatar_path = :p where id = :id").bind("p", path))
                .bind("id", id).then();
    }

    /** Actualiza solo los campos recibidos (null = sin cambio). */
    public Mono<Perfil> update(UUID id, String displayName, String bio) {
        return db.sql("update profiles set display_name = coalesce(:d, display_name), bio = coalesce(:b, bio) where id = :id")
                .bind("id", id)
                .bind("d", displayName == null ? Parameter.empty(String.class) : displayName)
                .bind("b", bio == null ? Parameter.empty(String.class) : bio)
                .fetch().rowsUpdated().then(find(id));
    }

}
