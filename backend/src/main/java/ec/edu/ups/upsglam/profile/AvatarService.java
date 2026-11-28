package ec.edu.ups.upsglam.profile;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.jobs.ImageSniffer;
import ec.edu.ups.upsglam.supabase.StorageClient;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

/** Foto de perfil: JPEG/PNG ≤ 2 MB (la app la reduce a ~320 px antes de subir). Cada cambio usa una ruta nueva y borra la anterior. */
@Service
public class AvatarService {
    public static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final Logger log = LoggerFactory.getLogger(AvatarService.class);

    private final ProfileRepository perfiles;
    private final StorageClient storage;

    public AvatarService(ProfileRepository perfiles, StorageClient storage) {
        this.perfiles = perfiles;
        this.storage = storage;
    }

    public String url(String path) {
        return path == null ? null : storage.publicObjectUrl(StorageClient.POSTS, path);
    }

    public Mono<ProfileRepository.Perfil> subir(UUID usuario, byte[] bytes) {
        if (bytes.length == 0) return Mono.error(ApiException.of(HttpStatus.BAD_REQUEST, "archivo_invalido", "El archivo está vacío."));
        if (bytes.length > MAX_BYTES) return Mono.error(ApiException.of(HttpStatus.PAYLOAD_TOO_LARGE, "archivo_demasiado_grande", "La foto de perfil no puede superar 2 MB."));
        ImageSniffer.Tipo tipo = ImageSniffer.detectar(bytes);
        if (tipo == null || tipo.extension().equals("bmp"))
            return Mono.error(ApiException.of(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "formato_no_soportado", "La foto de perfil debe ser JPEG o PNG."));
        String nuevo = usuario + "/avatar-" + UUID.randomUUID().toString().substring(0, 8) + "." + tipo.extension();
        return perfiles.find(usuario).switchIfEmpty(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "perfil_no_encontrado", "El usuario no tiene perfil.")))
                .flatMap(actual -> storage.upload(StorageClient.POSTS, nuevo, bytes, tipo.mime())
                        .then(Mono.defer(() -> perfiles.fijarAvatar(usuario, nuevo)))
                        .then(Mono.defer(() -> borrarAnterior(actual.avatarPath())))
                        .then(Mono.defer(() -> perfiles.find(usuario))));
    }

    public Mono<ProfileRepository.Perfil> quitar(UUID usuario) {
        return perfiles.find(usuario).flatMap(actual -> perfiles.fijarAvatar(usuario, null).then(Mono.defer(() -> borrarAnterior(actual.avatarPath())))
                .then(Mono.defer(() -> perfiles.find(usuario))));
    }

    private Mono<Void> borrarAnterior(String path) {
        if (path == null) return Mono.empty();
        return storage.delete(StorageClient.POSTS, java.util.List.of(path)).onErrorResume(e -> {
            log.warn("no se pudo borrar el avatar anterior {}: {}", path, e.getMessage());
            return Mono.empty();
        });
    }
}
