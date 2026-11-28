package ec.edu.ups.upsglam.web;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.profile.ProfileRepository.Perfil;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.web.reactive.function.BodyInserters;
import reactor.core.publisher.Mono;

class AvatarControllerTest extends WebSliceTest {
    static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1};

    Perfil perfil(String avatar) {
        return new Perfil(USER, "ana", "Ana", null, avatar, OffsetDateTime.parse("2026-11-28T20:00:00Z"));
    }

    private org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec subir(byte[] bytes, boolean conArchivo) {
        MultipartBodyBuilder mb = new MultipartBodyBuilder();
        if (conArchivo) mb.part("image", new ByteArrayResource(bytes)).filename("a.png").contentType(MediaType.IMAGE_PNG);
        else mb.part("otro", "x");
        return web.put().uri("/api/me/avatar").header("Authorization", bearer()).contentType(MediaType.MULTIPART_FORM_DATA)
                .body(BodyInserters.fromMultipartData(mb.build())).exchange();
    }

    @Test
    void subirEntregaLosBytesAlServicioYDevuelveLaUrlPublica() {
        when(avatars.subir(eq(USER), any())).thenReturn(Mono.just(perfil("u/av.png")));
        when(avatars.url("u/av.png")).thenReturn("http://pub/u/av.png");
        subir(PNG, true).expectStatus().isOk().expectBody().jsonPath("$.avatarUrl").isEqualTo("http://pub/u/av.png").jsonPath("$.username").isEqualTo("ana");
        verify(avatars).subir(USER, PNG);   // el usuario sale del token y los bytes llegan intactos
    }

    @Test
    void masDe2MbEs413SinLlamarAlServicio() {
        subir(new byte[3 * 1024 * 1024], true).expectStatus().isEqualTo(413).expectBody().jsonPath("$.error.code").isEqualTo("archivo_demasiado_grande");
        verifyNoInteractions(avatars);
    }

    @Test
    void sinLaParteImageEs422() {
        subir(PNG, false).expectStatus().isEqualTo(422);
        verifyNoInteractions(avatars);
    }

    @Test
    void erroresDelServicioSePropagan() {
        when(avatars.subir(any(), any())).thenReturn(Mono.error(ApiException.of(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "formato_no_soportado", "JPEG o PNG.")));
        subir(PNG, true).expectStatus().isEqualTo(415).expectBody().jsonPath("$.error.code").isEqualTo("formato_no_soportado");
    }

    @Test
    void quitarDevuelveElPerfilSinFoto() {
        when(avatars.quitar(USER)).thenReturn(Mono.just(perfil(null)));
        web.delete().uri("/api/me/avatar").header("Authorization", bearer()).exchange().expectStatus().isOk().expectBody().jsonPath("$.avatarUrl").doesNotExist();
    }

    @Test
    void sinTokenNoSeSubeNada() {
        web.put().uri("/api/me/avatar").contentType(MediaType.MULTIPART_FORM_DATA).exchange().expectStatus().isUnauthorized();
        verifyNoInteractions(avatars);
    }
}
