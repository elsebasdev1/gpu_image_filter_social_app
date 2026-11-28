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

    /** Actualiza solo los campos recibidos (null = sin cambio). */
    public Mono<Perfil> update(UUID id, String displayName, String bio) {
        return db.sql("update profiles set display_name = coalesce(:d, display_name), bio = coalesce(:b, bio) where id = :id")
                .bind("id", id)
                .bind("d", displayName == null ? Parameter.empty(String.class) : displayName)
                .bind("b", bio == null ? Parameter.empty(String.class) : bio)
                .fetch().rowsUpdated().then(find(id));
    }

}
