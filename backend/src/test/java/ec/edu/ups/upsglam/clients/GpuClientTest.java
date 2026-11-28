package ec.edu.ups.upsglam.clients;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.gpu.GpuClient;
import ec.edu.ups.upsglam.support.Datos;
import java.io.IOException;
import java.time.Duration;
import java.util.UUID;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.util.unit.DataSize;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

class GpuClientTest {
    static final UUID JOB = UUID.fromString("11111111-1111-4111-8111-111111111111");
    static final UUID USER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    MockWebServer server;
    GpuClient gpu;

    @BeforeEach
    void iniciar() throws IOException {
        server = new MockWebServer();
        server.start();
        String base = server.url("/").toString().replaceAll("/$", "");
        gpu = new GpuClient(WebClient.builder().baseUrl(base).build(), Datos.props(Duration.ofSeconds(1), DataSize.ofMegabytes(1), base, base));
    }

    @AfterEach
    void cerrar() throws IOException {
        server.shutdown();
    }

    private static MockResponse json(int c, String b) {
        return new MockResponse().setResponseCode(c).setHeader("Content-Type", "application/json").setBody(b);
    }

    @Test
    void submitEnviaMultipartConIdsFiltroParametrosYUsuario() throws Exception {
        server.enqueue(json(202, "{\"job_id\":\"" + JOB + "\",\"status\":\"PENDING\",\"started_at\":null}"));
        StepVerifier.create(gpu.submit(JOB, USER, new byte[]{1, 2, 3}, "original.jpg", "image/jpeg", "media", "{\"mask\":9}"))
                .assertNext(g -> {
                    assertThat(g.status()).isEqualTo("PENDING");
                    assertThat(g.terminal()).isFalse();
                }).verifyComplete();
        RecordedRequest r = server.takeRequest();
        assertThat(r.getMethod()).isEqualTo("POST");
        assertThat(r.getPath()).isEqualTo("/jobs?wait_s=0");
        assertThat(r.getHeader("X-User-Id")).isEqualTo(USER.toString());
        assertThat(r.getHeader("Content-Type")).startsWith("multipart/form-data");
        String cuerpo = r.getBody().readUtf8();
        assertThat(cuerpo).contains("name=\"image\"; filename=\"original.jpg\"").contains("Content-Type: image/jpeg")
                .contains("name=\"filter\"").contains("media").contains("name=\"params\"").contains("{\"mask\":9}")
                .contains("name=\"job_id\"").contains(JOB.toString()).contains("name=\"output\"").contains("jpeg");
    }

    @ParameterizedTest(name = "GPU {0} {1} -> backend {2} {3}")
    @CsvSource({
            "400, archivo_invalido, 400, archivo_invalido",
            "413, imagen_demasiado_grande, 413, imagen_demasiado_grande",
            "415, formato_no_soportado, 415, formato_no_soportado",
            "422, parametros_invalidos, 422, parametros_invalidos",
            "429, cola_llena, 429, cola_llena",
            "503, gpu_no_disponible, 503, gpu_no_disponible",
            "500, error_interno, 502, gpu_error",
            "409, job_duplicado, 409, job_duplicado"})
    void propagaLosRechazosDelServicioGpu(int http, String code, int httpEsperado, String codeEsperado) {
        server.enqueue(json(http, "{\"error\":{\"code\":\"" + code + "\",\"message\":\"detalle del servicio\"}}"));
        StepVerifier.create(gpu.submit(JOB, USER, new byte[]{1}, "a.jpg", "image/jpeg", "media", "{}")).expectErrorSatisfies(e -> {
            ApiException a = (ApiException) e;
            assertThat(a.status().value()).isEqualTo(httpEsperado);
            assertThat(a.code()).isEqualTo(codeEsperado);
        }).verify();
    }

    @Test
    void laColaLlenaConservaRetryAfter() {
        server.enqueue(json(429, "{\"error\":{\"code\":\"cola_llena\",\"message\":\"llena\"}}").setHeader("Retry-After", "7"));
        StepVerifier.create(gpu.submit(JOB, USER, new byte[]{1}, "a.jpg", "image/jpeg", "media", "{}"))
                .expectErrorSatisfies(e -> assertThat(((ApiException) e).headers()).containsEntry("Retry-After", "7")).verify();
    }

    @Test
    void trabajoInexistenteEnLaGpuSeReportaComoPerdido() {
        server.enqueue(json(404, "{\"error\":{\"code\":\"job_no_encontrado\",\"message\":\"expiró\"}}"));
        StepVerifier.create(gpu.status(JOB, USER, Duration.ofSeconds(1))).expectErrorSatisfies(e -> {
            assertThat(((ApiException) e).status().value()).isEqualTo(404);
            assertThat(((ApiException) e).code()).isEqualTo("gpu_job_perdido");
        }).verify();
    }

    @Test
    void statusUsaEsperaLargaYInterpretaEstadosTerminales() throws Exception {
        server.enqueue(json(200, "{\"status\":\"DONE\",\"started_at\":\"2026-11-28T20:00:00.000+00:00\",\"error\":null,\"metrics\":" + Datos.METRICAS_OK + "}"));
        StepVerifier.create(gpu.status(JOB, USER, Duration.ofSeconds(25))).assertNext(g -> {
            assertThat(g.terminal()).isTrue();
            assertThat(g.startedAt()).isEqualTo("2026-11-28T20:00:00.000+00:00");
            assertThat(g.metrics().path("total_threads").asLong()).isEqualTo(960000);
        }).verifyComplete();
        RecordedRequest r = server.takeRequest();
        assertThat(r.getMethod()).isEqualTo("GET");
        assertThat(r.getPath()).isEqualTo("/jobs/" + JOB + "?wait_s=25");
        assertThat(r.getHeader("X-User-Id")).isEqualTo(USER.toString());
    }

    @Test
    void estadosNoTerminales() {
        for (String s : new String[]{"PENDING", "RUNNING"}) {
            server.enqueue(json(200, "{\"status\":\"" + s + "\"}"));
            StepVerifier.create(gpu.status(JOB, USER, Duration.ofSeconds(1))).assertNext(g -> assertThat(g.terminal()).isFalse()).verifyComplete();
        }
        server.enqueue(json(200, "{\"status\":\"FAILED\",\"error\":{\"code\":\"cola_timeout\",\"message\":\"x\"}}"));
        StepVerifier.create(gpu.status(JOB, USER, Duration.ofSeconds(1))).assertNext(g -> {
            assertThat(g.terminal()).isTrue();
            assertThat(g.error().path("code").asText()).isEqualTo("cola_timeout");
        }).verifyComplete();
    }

    @Test
    void resultDevuelveLaImagen() throws Exception {
        server.enqueue(new MockResponse().setHeader("Content-Type", "image/jpeg").setBody(new okio.Buffer().write(new byte[]{(byte) 0xFF, (byte) 0xD8, 5})));
        StepVerifier.create(gpu.result(JOB, USER)).assertNext(b -> assertThat(b).hasSize(3)).verifyComplete();
        assertThat(server.takeRequest().getPath()).isEqualTo("/jobs/" + JOB + "/result");
    }

    @Test
    void resultNoListoEs409() {
        server.enqueue(json(409, "{\"error\":{\"code\":\"resultado_no_listo\",\"message\":\"PENDING\"}}"));
        StepVerifier.create(gpu.result(JOB, USER)).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("resultado_no_listo")).verify();
    }

    @Test
    void deleteEsMejorEsfuerzoYNuncaFalla() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(204));
        StepVerifier.create(gpu.delete(JOB, USER)).verifyComplete();
        assertThat(server.takeRequest().getMethod()).isEqualTo("DELETE");
        server.enqueue(json(409, "{\"error\":{\"code\":\"job_en_curso\",\"message\":\"x\"}}"));
        StepVerifier.create(gpu.delete(JOB, USER)).verifyComplete();
        server.shutdown();
        StepVerifier.create(gpu.delete(JOB, USER)).verifyComplete();   // servicio caído: no propaga
    }

    @Test
    void servicioGpuCaidoEs502GpuInaccesible() throws IOException {
        server.shutdown();
        StepVerifier.create(gpu.submit(JOB, USER, new byte[]{1}, "a.jpg", "image/jpeg", "media", "{}")).expectErrorSatisfies(e -> {
            assertThat(((ApiException) e).status().value()).isEqualTo(502);
            assertThat(((ApiException) e).code()).isEqualTo("gpu_inaccesible");
        }).verify();
    }
}
