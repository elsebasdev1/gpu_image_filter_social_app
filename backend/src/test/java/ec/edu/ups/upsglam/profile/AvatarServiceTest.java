package ec.edu.ups.upsglam.profile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.profile.ProfileRepository.Perfil;
import ec.edu.ups.upsglam.supabase.StorageClient;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

class AvatarServiceTest {
    static final UUID ME = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2};

    ProfileRepository perfiles = mock(ProfileRepository.class);
    StorageClient storage = mock(StorageClient.class);
    AvatarService service = new AvatarService(perfiles, storage);

    static Perfil perfil(String avatar) {
        return new Perfil(ME, "ana", "Ana", null, avatar, OffsetDateTime.parse("2026-11-28T20:00:00Z"));
    }

    @BeforeEach
    void preparar() {
        when(storage.upload(any(), any(), any(), any())).thenReturn(Mono.empty());
        when(storage.delete(any(), any())).thenReturn(Mono.empty());
        when(perfiles.fijarAvatar(any(), any())).thenReturn(Mono.empty());
        when(storage.publicObjectUrl(any(), any())).thenAnswer(i -> "http://pub/" + i.getArgument(1));
    }

    @Test
    void subirReemplazaLaFotoYBorraLaAnteriorEnEseOrden() {
        when(perfiles.find(ME)).thenReturn(Mono.just(perfil(ME + "/avatar-viejo.png")), Mono.just(perfil(ME + "/avatar-nuevo.jpg")));
        StepVerifier.create(service.subir(ME, JPEG)).expectNextCount(1).verifyComplete();
        ArgumentCaptor<String> ruta = ArgumentCaptor.forClass(String.class);
        InOrder orden = inOrder(storage, perfiles);
        orden.verify(storage).upload(eq(StorageClient.POSTS), ruta.capture(), eq(JPEG), eq("image/jpeg"));
        orden.verify(perfiles).fijarAvatar(ME, ruta.getValue());
        orden.verify(storage).delete(StorageClient.POSTS, List.of(ME + "/avatar-viejo.png"));   // solo después de fijar la nueva
        assertThat(ruta.getValue()).matches(ME + "/avatar-[0-9a-f]{8}\\.jpg");   // ruta nueva en cada cambio (evita cachés viejas)
    }

    @Test
    void sinFotoAnteriorNoHayNadaQueBorrar() {
        when(perfiles.find(ME)).thenReturn(Mono.just(perfil(null)));
        StepVerifier.create(service.subir(ME, PNG)).expectNextCount(1).verifyComplete();
        verify(storage, never()).delete(any(), any());
        verify(storage).upload(eq(StorageClient.POSTS), endsWith(".png"), eq(PNG), eq("image/png"));
    }

    @Test
    void siFallaLaSubidaElPerfilNoCambia() {
        when(perfiles.find(ME)).thenReturn(Mono.just(perfil("viejo.png")));
        when(storage.upload(any(), any(), any(), any())).thenReturn(Mono.error(ApiException.of(org.springframework.http.HttpStatus.BAD_GATEWAY, "storage_error", "x")));
        StepVerifier.create(service.subir(ME, PNG)).expectError(ApiException.class).verify();
        verify(perfiles, never()).fijarAvatar(any(), any());
        verify(storage, never()).delete(any(), any());   // la foto anterior sigue intacta
    }

    @Test
    void siNoSePuedeBorrarLaAnteriorElCambioIgualSeCompleta() {
        when(perfiles.find(ME)).thenReturn(Mono.just(perfil("viejo.png")));
        when(storage.delete(any(), any())).thenReturn(Mono.error(new RuntimeException("storage caído")));
        StepVerifier.create(service.subir(ME, PNG)).expectNextCount(1).verifyComplete();
    }

    @Test
    void validaTamanoYFormatoSinTocarStorage() {
        StepVerifier.create(service.subir(ME, new byte[0])).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("archivo_invalido")).verify();
        byte[] grande = new byte[AvatarService.MAX_BYTES + 1];
        System.arraycopy(PNG, 0, grande, 0, PNG.length);
        StepVerifier.create(service.subir(ME, grande)).expectErrorSatisfies(e -> assertThat(((ApiException) e).status().value()).isEqualTo(413)).verify();
        for (byte[] malo : new byte[][]{"GIF89a....".getBytes(), "BM......".getBytes(), "texto".getBytes()})
            StepVerifier.create(service.subir(ME, malo)).expectErrorSatisfies(e -> assertThat(((ApiException) e).status().value()).isEqualTo(415)).verify();
        verifyNoInteractions(storage);
    }

    @Test
    void justoEnElLimiteDe2MbSeAcepta() {
        byte[] limite = new byte[AvatarService.MAX_BYTES];
        System.arraycopy(PNG, 0, limite, 0, PNG.length);
        when(perfiles.find(ME)).thenReturn(Mono.just(perfil(null)));
        StepVerifier.create(service.subir(ME, limite)).expectNextCount(1).verifyComplete();
    }

    @Test
    void quitarLaFotoLaBorraDeStorageYDelPerfil() {
        when(perfiles.find(ME)).thenReturn(Mono.just(perfil("viejo.png")), Mono.just(perfil(null)));
        StepVerifier.create(service.quitar(ME)).assertNext(p -> assertThat(p.avatarPath()).isNull()).verifyComplete();
        verify(perfiles).fijarAvatar(ME, null);
        verify(storage).delete(StorageClient.POSTS, List.of("viejo.png"));
    }

    @Test
    void urlSoloSiHayFoto() {
        assertThat(service.url(null)).isNull();
        assertThat(service.url("u/a.png")).isEqualTo("http://pub/u/a.png");
    }
}
