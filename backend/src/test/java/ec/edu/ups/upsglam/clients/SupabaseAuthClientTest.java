package ec.edu.ups.upsglam.clients;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.supabase.SupabaseAuthClient;
import ec.edu.ups.upsglam.support.Datos;
import java.io.IOException;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.test.StepVerifier;

class SupabaseAuthClientTest {
    MockWebServer server;
    SupabaseAuthClient client;

    @BeforeEach
    void iniciar() throws IOException {
        server = new MockWebServer();
        server.start();
        String base = server.url("/").toString().replaceAll("/$", "");
        client = new SupabaseAuthClient(WebClient.builder().baseUrl(base).build(), Datos.props(java.time.Duration.ofSeconds(1), org.springframework.util.unit.DataSize.ofMegabytes(1), base, base));
    }

    @AfterEach
    void cerrar() throws IOException {
        server.shutdown();
    }

    private static MockResponse json(int codigo, String cuerpo) {
        return new MockResponse().setResponseCode(codigo).setHeader("Content-Type", "application/json").setBody(cuerpo);
    }

    @Test
    void signUpEnviaCorreoPasswordYMetadatosConLaAnonKey() throws Exception {
        server.enqueue(json(200, "{\"access_token\":\"a\",\"refresh_token\":\"r\",\"expires_in\":3600,\"user\":{\"id\":\"u1\",\"email\":\"a@b.c\"}}"));
        StepVerifier.create(client.signUp("a@b.c", "Clave12345", "ana", "Ana")).assertNext(j -> assertThat(j.path("access_token").asText()).isEqualTo("a")).verifyComplete();
        RecordedRequest r = server.takeRequest();
        assertThat(r.getMethod()).isEqualTo("POST");
        assertThat(r.getPath()).isEqualTo("/auth/v1/signup");
        assertThat(r.getHeader("apikey")).isEqualTo("anon-key");
        var cuerpo = Datos.json(r.getBody().readUtf8());
        assertThat(cuerpo.path("email").asText()).isEqualTo("a@b.c");
        assertThat(cuerpo.path("password").asText()).isEqualTo("Clave12345");
        assertThat(cuerpo.path("data").path("username").asText()).isEqualTo("ana");
        assertThat(cuerpo.path("data").path("display_name").asText()).isEqualTo("Ana");
    }

    @Test
    void signUpOmiteMetadatosVacios() throws Exception {
        server.enqueue(json(200, "{}"));
        StepVerifier.create(client.signUp("a@b.c", "Clave12345", null, " ")).expectNextCount(1).verifyComplete();
        assertThat(Datos.json(server.takeRequest().getBody().readUtf8()).path("data").size()).isZero();
    }

    @Test
    void signInYRefreshUsanElGrantTypeCorrecto() throws Exception {
        server.enqueue(json(200, "{\"access_token\":\"a\"}"));
        server.enqueue(json(200, "{\"access_token\":\"b\"}"));
        StepVerifier.create(client.signIn("a@b.c", "x")).expectNextCount(1).verifyComplete();
        StepVerifier.create(client.refresh("rt-1")).expectNextCount(1).verifyComplete();
        assertThat(server.takeRequest().getPath()).isEqualTo("/auth/v1/token?grant_type=password");
        RecordedRequest r2 = server.takeRequest();
        assertThat(r2.getPath()).isEqualTo("/auth/v1/token?grant_type=refresh_token");
        assertThat(Datos.json(r2.getBody().readUtf8()).path("refresh_token").asText()).isEqualTo("rt-1");
    }

    @Test
    void signOutReenviaElTokenDelUsuario() throws Exception {
        server.enqueue(new MockResponse().setResponseCode(204));
        StepVerifier.create(client.signOut("jwt-del-usuario")).verifyComplete();
        RecordedRequest r = server.takeRequest();
        assertThat(r.getPath()).isEqualTo("/auth/v1/logout");
        assertThat(r.getHeader("Authorization")).isEqualTo("Bearer jwt-del-usuario");
    }

    @ParameterizedTest(name = "GoTrue {0} ({1}) -> HTTP {2} / {3}")
    @CsvSource({
            "400, invalid_credentials, 401, credenciales_invalidas",
            "422, user_already_exists, 409, usuario_existente",
            "422, email_exists, 409, usuario_existente",
            "422, weak_password, 422, password_debil",
            "422, validation_failed, 422, validacion",
            "400, refresh_token_not_found, 401, sesion_invalida",
            "400, refresh_token_already_used, 401, sesion_invalida",
            "403, session_not_found, 401, sesion_invalida",
            "429, over_request_rate_limit, 429, demasiados_intentos",
            "429, over_email_send_rate_limit, 429, demasiados_intentos",
            "500, unexpected_failure, 502, supabase_error",
            "418, algo_nuevo, 418, auth_error"})
    void traduceLosErroresDeGoTrue(int httpEntrada, String errorCode, int httpSalida, String codigo) {
        server.enqueue(json(httpEntrada, "{\"error_code\":\"" + errorCode + "\",\"msg\":\"mensaje de gotrue\"}"));
        StepVerifier.create(client.signIn("a@b.c", "x")).expectErrorSatisfies(e -> {
            assertThat(e).isInstanceOf(ApiException.class);
            ApiException a = (ApiException) e;
            assertThat(a.status().value()).isEqualTo(httpSalida);
            assertThat(a.code()).isEqualTo(codigo);
            if (httpSalida == 429) assertThat(a.headers()).containsKey("Retry-After");
        }).verify();
    }

    @Test
    void cuerpoDeErrorVacioNoRompeLaTraduccion() {
        server.enqueue(new MockResponse().setResponseCode(503));
        StepVerifier.create(client.signIn("a@b.c", "x")).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("supabase_error")).verify();
    }

    @Test
    void siSupabaseNoResponde502() throws IOException {
        server.shutdown();
        StepVerifier.create(client.signIn("a@b.c", "x")).expectErrorSatisfies(e -> {
            assertThat(((ApiException) e).status().value()).isEqualTo(502);
            assertThat(((ApiException) e).code()).isEqualTo("supabase_inaccesible");
        }).verify();
    }
}
