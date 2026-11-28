package ec.edu.ups.upsglam.clients;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.supabase.StorageClient;
import ec.edu.ups.upsglam.support.Datos;
import java.io.IOException;
import java.time.Duration;
import java.util.List;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.util.unit.DataSize;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

class StorageClientTest {
    MockWebServer server;
    StorageClient storage;

    @BeforeEach
    void iniciar() throws IOException {
        server = new MockWebServer();
        server.start();
        String base = server.url("/").toString().replaceAll("/$", "");
        storage = new StorageClient(WebClient.builder().baseUrl(base).build(), Datos.props(Duration.ofSeconds(1), DataSize.ofMegabytes(1), base, base));
    }

    @AfterEach
    void cerrar() throws IOException {
        server.shutdown();
    }

    private static MockResponse json(int c, String b) {
        return new MockResponse().setResponseCode(c).setHeader("Content-Type", "application/json").setBody(b);
    }

    @Test
    void subirUsaServiceRoleTipoYRutaSinSobrescribir() throws Exception {
        server.enqueue(json(200, "{\"Key\":\"originals/u/j/original.jpg\"}"));
        StepVerifier.create(storage.upload("originals", "u/j/original.jpg", new byte[]{1, 2, 3}, "image/jpeg")).verifyComplete();
        RecordedRequest r = server.takeRequest();
        assertThat(r.getMethod()).isEqualTo("POST");
        assertThat(r.getPath()).isEqualTo("/storage/v1/object/originals/u/j/original.jpg");
        assertThat(r.getHeader("Authorization")).isEqualTo("Bearer service-key");
        assertThat(r.getHeader("apikey")).isEqualTo("service-key");
        assertThat(r.getHeader("x-upsert")).isEqualTo("false");   // nunca sobrescribe
        assertThat(r.getHeader("Content-Type")).isEqualTo("image/jpeg");
        assertThat(r.getBody().readByteArray()).containsExactly(1, 2, 3);
    }

    @Test
    void descargarDevuelveLosBytes() {
        server.enqueue(new MockResponse().setBody(new okio.Buffer().write(new byte[]{9, 8, 7})));
        StepVerifier.create(storage.download("results", "u/j/result.jpg")).assertNext(b -> assertThat(b).containsExactly(9, 8, 7)).verifyComplete();
    }

    @Test
    void firmarDevuelveUrlAbsolutaConLaBasePublica() throws Exception {
        server.enqueue(json(200, "{\"signedURL\":\"/object/sign/results/u/j/result.jpg?token=abc\"}"));
        StepVerifier.create(storage.sign("results", "u/j/result.jpg", 3600)).expectNext("http://pub.example/storage/v1/object/sign/results/u/j/result.jpg?token=abc").verifyComplete();
        RecordedRequest r = server.takeRequest();
        assertThat(r.getPath()).isEqualTo("/storage/v1/object/sign/results/u/j/result.jpg");
        assertThat(Datos.json(r.getBody().readUtf8()).path("expiresIn").asLong()).isEqualTo(3600);
    }

    @Test
    void firmarVariasEnUnaLlamadaIgnorandoLasQueFallan() throws Exception {
        server.enqueue(json(200, "[{\"error\":null,\"path\":\"a/1.jpg\",\"signedURL\":\"/object/sign/results/a/1.jpg?token=t1\"},"
                + "{\"error\":\"Either the object does not exist\",\"path\":\"a/2.jpg\",\"signedURL\":null}]"));
        StepVerifier.create(storage.signMany("results", List.of("a/1.jpg", "a/2.jpg"), 60)).assertNext(m -> {
            assertThat(m).hasSize(1);
            assertThat(m.get("a/1.jpg")).isEqualTo("http://pub.example/storage/v1/object/sign/results/a/1.jpg?token=t1");
        }).verifyComplete();
        RecordedRequest r = server.takeRequest();
        assertThat(r.getPath()).isEqualTo("/storage/v1/object/sign/results");
        assertThat(Datos.json(r.getBody().readUtf8()).path("paths").size()).isEqualTo(2);
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void firmarListaVaciaNoLlamaAStorage() {
        StepVerifier.create(storage.signMany("results", List.of(), 60)).assertNext(m -> assertThat(m).isEmpty()).verifyComplete();
        assertThat(server.getRequestCount()).isZero();
    }

    @Test
    void copiarEntreBuckets() throws Exception {
        server.enqueue(json(200, "{\"Key\":\"posts/u/p.jpg\"}"));
        StepVerifier.create(storage.copy("results", "u/j/result.jpg", "posts", "u/p.jpg")).verifyComplete();
        RecordedRequest r = server.takeRequest();
        assertThat(r.getPath()).isEqualTo("/storage/v1/object/copy");
        var b = Datos.json(r.getBody().readUtf8());
        assertThat(b.path("bucketId").asText()).isEqualTo("results");
        assertThat(b.path("sourceKey").asText()).isEqualTo("u/j/result.jpg");
        assertThat(b.path("destinationBucket").asText()).isEqualTo("posts");
        assertThat(b.path("destinationKey").asText()).isEqualTo("u/p.jpg");
    }

    @Test
    void borrarEnviaLosPrefijosYSaltaSiNoHayNada() throws Exception {
        server.enqueue(json(200, "[]"));
        StepVerifier.create(storage.delete("posts", List.of("u/p.jpg"))).verifyComplete();
        RecordedRequest r = server.takeRequest();
        assertThat(r.getMethod()).isEqualTo("DELETE");
        assertThat(Datos.json(r.getBody().readUtf8()).path("prefixes").get(0).asText()).isEqualTo("u/p.jpg");
        StepVerifier.create(storage.delete("posts", List.of())).verifyComplete();
        assertThat(server.getRequestCount()).isEqualTo(1);
    }

    @Test
    void urlPublicaDelBucketPosts() {
        assertThat(storage.publicObjectUrl("posts", "u/p.jpg")).isEqualTo("http://pub.example/storage/v1/object/public/posts/u/p.jpg");
    }

    @Test
    void errorDeStorageSeTraduceA502SinFiltrarElCuerpo() {
        server.enqueue(json(403, "{\"message\":\"new row violates row-level security policy\"}"));
        StepVerifier.create(storage.upload("originals", "x", new byte[]{1}, "image/png")).expectErrorSatisfies(e -> {
            ApiException a = (ApiException) e;
            assertThat(a.status().value()).isEqualTo(502);
            assertThat(a.code()).isEqualTo("storage_error");
            assertThat(a.getMessage()).doesNotContain("row-level");
        }).verify();
    }

    @Test
    void siStorageNoResponde502() throws IOException {
        server.shutdown();
        StepVerifier.create(storage.download("results", "x")).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("supabase_inaccesible")).verify();
    }
}
