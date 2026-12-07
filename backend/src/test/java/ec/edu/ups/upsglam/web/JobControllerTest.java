package ec.edu.ups.upsglam.web;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.jobs.JobDtos.JobDto;
import ec.edu.ups.upsglam.jobs.JobDtos.Pagina;
import ec.edu.ups.upsglam.jobs.JobService.Enviado;
import ec.edu.ups.upsglam.support.Datos;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.web.reactive.function.BodyInserters;
import reactor.core.publisher.Mono;

class JobControllerTest extends WebSliceTest {
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};

    static JobDto dto(UUID id, String estado) {
        return new JobDto(id, estado, "media", Datos.json("{\"mask\":3}"), OffsetDateTime.parse("2026-11-28T20:00:00Z"), null, null, null, null, null, null);
    }

    private org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec subir(byte[] bytes, String filtro, String params, String clave, boolean conToken) {
        MultipartBodyBuilder mb = new MultipartBodyBuilder();
        if (bytes != null) mb.part("image", new ByteArrayResource(bytes)).filename("foto.jpg").contentType(MediaType.IMAGE_JPEG);
        if (filtro != null) mb.part("filter", filtro);
        if (params != null) mb.part("params", params);
        var req = web.post().uri("/api/jobs");
        if (conToken) req = req.header("Authorization", bearer());
        if (clave != null) req = req.header("Idempotency-Key", clave);
        return req.contentType(MediaType.MULTIPART_FORM_DATA).body(BodyInserters.fromMultipartData(mb.build())).exchange();
    }

    @Test
    void crearResponde202ConLocationYUsaElUsuarioDelToken() {
        UUID id = UUID.randomUUID();
        when(jobs.enviar(eq(USER), any(), eq("media"), eq("{\"mask\":9}"), eq("clave-12345678"))).thenReturn(Mono.just(new Enviado(dto(id, "PENDING"), false)));
        subir(JPEG, " media ", "{\"mask\":9}", "clave-12345678", true).expectStatus().isAccepted()
                .expectHeader().valueEquals("Location", "/api/jobs/" + id).expectBody()
                .jsonPath("$.id").isEqualTo(id.toString()).jsonPath("$.status").isEqualTo("PENDING").jsonPath("$.filter").isEqualTo("media");
        verify(jobs).enviar(eq(USER), eq(JPEG), eq("media"), eq("{\"mask\":9}"), eq("clave-12345678"));   // filtro recortado, bytes intactos
    }

    @Test
    void reenvioConLaMismaClaveResponde200() {
        UUID id = UUID.randomUUID();
        when(jobs.enviar(any(), any(), any(), any(), any())).thenReturn(Mono.just(new Enviado(dto(id, "DONE"), true)));
        subir(JPEG, "media", null, "clave-12345678", true).expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("DONE");
    }

    @Test
    void sinParametrosNiClaveSeEnvianNull() {
        when(jobs.enviar(any(), any(), any(), any(), any())).thenReturn(Mono.just(new Enviado(dto(UUID.randomUUID(), "PENDING"), false)));
        subir(JPEG, "sobel", null, null, true).expectStatus().isAccepted();
        verify(jobs).enviar(eq(USER), any(), eq("sobel"), isNull(), isNull());
    }

    @Test
    void faltaImagenOFiltroEs422() {
        subir(null, "media", null, null, true).expectStatus().isEqualTo(422).expectBody().jsonPath("$.error.code").isEqualTo("entrada_invalida");
        subir(JPEG, null, null, null, true).expectStatus().isEqualTo(422).expectBody().jsonPath("$.error.code").isEqualTo("entrada_invalida");
        verifyNoInteractions(jobs);
    }

    @Test
    void archivoMasGrandeQueElLimiteEs413SinLlamarAlServicio() {
        subir(new byte[5 * 1024], "media", null, null, true).expectStatus().isEqualTo(413).expectBody()
                .jsonPath("$.error.code").isEqualTo("archivo_demasiado_grande");
        verifyNoInteractions(jobs);
    }

    @Test
    void sinTokenNoSeProcesaNada() {
        subir(JPEG, "media", null, null, false).expectStatus().isUnauthorized();
        verifyNoInteractions(jobs);
    }

    @Test
    void contenidoQueNoEsMultipartEsRechazado() {
        web.post().uri("/api/jobs").header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON).bodyValue("{}")
                .exchange().expectStatus().is4xxClientError();
        verifyNoInteractions(jobs);
    }

    @Test
    void loserroresDelServicioConservanEstadoCodigoYCabeceras() {
        when(jobs.enviar(any(), any(), any(), any(), any())).thenReturn(
                Mono.error(new ApiException(HttpStatus.TOO_MANY_REQUESTS, "cola_llena", "La cola de la GPU está llena.", Map.of("Retry-After", "2"))),
                Mono.error(ApiException.of(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "formato_no_soportado", "Solo JPEG, PNG o BMP.")),
                Mono.error(ApiException.of(HttpStatus.SERVICE_UNAVAILABLE, "gpu_no_disponible", "Sin GPU.")));
        subir(JPEG, "media", null, null, true).expectStatus().isEqualTo(429).expectHeader().valueEquals("Retry-After", "2")
                .expectBody().jsonPath("$.error.code").isEqualTo("cola_llena");
        subir(JPEG, "media", null, null, true).expectStatus().isEqualTo(415).expectBody().jsonPath("$.error.code").isEqualTo("formato_no_soportado");
        subir(JPEG, "media", null, null, true).expectStatus().isEqualTo(503).expectBody().jsonPath("$.error.message").isEqualTo("Sin GPU.");
    }

    @Test
    void unErrorInesperadoNoFiltraDetallesInternos() {
        when(jobs.enviar(any(), any(), any(), any(), any())).thenReturn(Mono.error(new IllegalStateException("password=secreta jdbc://interno")));
        subir(JPEG, "media", null, null, true).expectStatus().is5xxServerError().expectBody()
                .jsonPath("$.error.code").isEqualTo("error_interno").jsonPath("$.error.message").isEqualTo("Error interno del servidor.");
    }

    @Test
    void detalleUsaElUsuarioDelToken() {
        UUID id = UUID.randomUUID();
        when(jobs.detalle(id, USER)).thenReturn(Mono.just(dto(id, "DONE")));
        web.get().uri("/api/jobs/{id}", id).header("Authorization", bearer()).exchange().expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("DONE");
        verify(jobs).detalle(id, USER);
    }

    @Test
    void detalleAjenoEs404YUnIdInvalidoEs422() {
        UUID id = UUID.randomUUID();
        when(jobs.detalle(id, USER)).thenReturn(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "job_no_encontrado", "No existe ese procesamiento.")));
        web.get().uri("/api/jobs/{id}", id).header("Authorization", bearer()).exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.error.code").isEqualTo("job_no_encontrado");
        web.get().uri("/api/jobs/no-es-uuid").header("Authorization", bearer()).exchange().expectStatus().isEqualTo(422)
                .expectBody().jsonPath("$.error.code").isEqualTo("entrada_invalida");
    }

    @Test
    void historialPasaCursorYLimiteYTieneAlias() {
        when(jobs.historial(eq(USER), any(), any())).thenReturn(Mono.just(new Pagina(List.of(dto(UUID.randomUUID(), "DONE")), "2026-11-28T19:00:00Z")));
        web.get().uri("/api/jobs?limit=5&cursor=2026-11-28T20:00:00Z").header("Authorization", bearer()).exchange().expectStatus().isOk()
                .expectBody().jsonPath("$.items.length()").isEqualTo(1).jsonPath("$.nextCursor").isEqualTo("2026-11-28T19:00:00Z");
        verify(jobs).historial(USER, "2026-11-28T20:00:00Z", 5);
        web.get().uri("/api/me/history").header("Authorization", bearer()).exchange().expectStatus().isOk();
        verify(jobs).historial(USER, null, null);
    }

    @Test
    void limiteNoNumericoEs422() {
        web.get().uri("/api/jobs?limit=muchos").header("Authorization", bearer()).exchange().expectStatus().isEqualTo(422);
        verifyNoInteractions(jobs);
    }

    // ------------------------------------------------------------------------------------------- remix
    private org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec subirRemix(byte[] bytes, String sourcePostId, String filtro) {
        MultipartBodyBuilder mb = new MultipartBodyBuilder();
        if (bytes != null) mb.part("image", new ByteArrayResource(bytes)).filename("foto.jpg").contentType(MediaType.IMAGE_JPEG);
        if (sourcePostId != null) mb.part("sourcePostId", sourcePostId);
        mb.part("filter", filtro);
        return web.post().uri("/api/jobs").header("Authorization", bearer()).contentType(MediaType.MULTIPART_FORM_DATA)
                .body(BodyInserters.fromMultipartData(mb.build())).exchange();
    }

    @Test
    void remixUsaLaFotoDeLaPublicacionEnVezDeUnArchivo() {
        UUID id = UUID.randomUUID(), post = UUID.randomUUID();
        when(jobs.enviarDesdePost(eq(USER), eq(post), eq("sobel"), isNull(), isNull())).thenReturn(Mono.just(new Enviado(dto(id, "PENDING"), false)));
        subirRemix(null, post.toString(), "sobel").expectStatus().isAccepted().expectHeader().valueEquals("Location", "/api/jobs/" + id);
        verify(jobs).enviarDesdePost(USER, post, "sobel", null, null);
        verify(jobs, never()).enviar(any(), any(), any(), any(), any());
    }

    @Test
    void imagenYPublicacionAlMismoTiempoEsAmbiguoYNingunaDeLasDosFalta() {
        subirRemix(JPEG, UUID.randomUUID().toString(), "sobel").expectStatus().isEqualTo(422).expectBody().jsonPath("$.error.code").isEqualTo("origen_ambiguo");
        subirRemix(null, null, "sobel").expectStatus().isEqualTo(422).expectBody().jsonPath("$.error.code").isEqualTo("entrada_invalida");
        subirRemix(null, "no-es-uuid", "sobel").expectStatus().isEqualTo(422).expectBody().jsonPath("$.error.code").isEqualTo("post_invalido");
        verifyNoInteractions(jobs);
    }

    @Test
    void remixDeUnaPublicacionInexistenteEs404() {
        when(jobs.enviarDesdePost(any(), any(), any(), any(), any())).thenReturn(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "post_no_encontrado", "No existe.")));
        subirRemix(null, UUID.randomUUID().toString(), "sobel").expectStatus().isNotFound().expectBody().jsonPath("$.error.code").isEqualTo("post_no_encontrado");
    }
}
