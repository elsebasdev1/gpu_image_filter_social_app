package ec.edu.ups.upsglam.social;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public final class SocialDtos {
    private SocialDtos() {}

    /** Datos públicos de un usuario tal como se muestran junto a una publicación o comentario. */
    public record AutorDto(UUID id, String username, String displayName, String avatarUrl) {}

    /** Publicación original de la que nace un remix (null en las publicaciones que no son remix o cuyo original se borró). */
    public record RemixOrigenDto(UUID postId, UUID userId, String username, String displayName) {}

    public record PostDto(UUID id, AutorDto author, String imageUrl, Integer width, Integer height, String filter, String caption,
                          long likeCount, long commentCount, boolean likedByMe, boolean mine, OffsetDateTime createdAt,
                          RemixOrigenDto remixOf, long remixCount) {}

    public record ComentarioDto(UUID id, UUID postId, AutorDto author, String body, boolean mine, OffsetDateTime createdAt) {}

    public record LikeDto(boolean liked, long likeCount) {}

    public record LikerDto(AutorDto user, OffsetDateTime likedAt) {}

    public record PerfilPublicoDto(UUID id, String username, String displayName, String bio, String avatarUrl, long postCount,
                                   boolean isMe, OffsetDateTime createdAt) {}

    /** Página por cursor: `nextCursor` es opaco y null cuando no hay más resultados. */
    public record PaginaCursor<T>(List<T> items, String nextCursor) {}

    public record PublicarRequest(@NotNull UUID jobId, @Size(max = 500) String caption) {}

    public record EditarPostRequest(@NotNull @Size(max = 500) String caption) {}

    public record ComentarioRequest(@NotBlank @Size(max = 500) String body) {}
}
