package ec.edu.ups.upsglam.web;

import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import ec.edu.ups.upsglam.support.Datos;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.http.MediaType;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Validación de la identidad: el backend solo acepta JWT de Supabase bien firmados, vigentes y con aud=authenticated. */
class SecurityJwtTest extends WebSliceTest {

    private void protegido(String authorization, int estado) {
        var req = web.get().uri("/api/filters");
        if (authorization != null) req = req.header("Authorization", authorization);
        var r = req.exchange().expectStatus().isEqualTo(estado);
        if (estado == 401) r.expectHeader().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)
                .expectBody().jsonPath("$.error.code").isEqualTo("no_autenticado").jsonPath("$.error.message").isNotEmpty();
    }

    @Test
    void sinTokenEs401ConCuerpoJson() {
        protegido(null, 401);
    }

    @Test
    void tokenBasuraEs401() {
        protegido("Bearer esto.no.es-un-jwt", 401);
        protegido("Bearer ", 401);
    }

    @Test
    void esquemaDistintoDeBearerEs401() {
        protegido("Basic dXNlcjpwYXNz", 401);
    }

    @Test
    void firmadoConOtroSecretoEs401() {
        protegido("Bearer " + Datos.token(UUID.randomUUID(), "authenticated", Duration.ofHours(1), "otro-secreto-distinto-de-32-caracteres-xxxxxx", null), 401);
    }

    @Test
    void tokenAlteradoEs401() {
        String t = Datos.tokenValido(USER);
        String alterado = t.substring(0, t.length() - 3) + (t.endsWith("AAA") ? "BBB" : "AAA");
        protegido("Bearer " + alterado, 401);
    }

    @Test
    void tokenExpiradoEs401() {
        protegido("Bearer " + Datos.token(USER, "authenticated", Duration.ofMinutes(-10), Datos.JWT_SECRET, null), 401);
    }

    @ParameterizedTest(name = "audiencia {0}")
    @CsvSource(value = {"anon", "service_role", "otra-app"})
    void audienciaIncorrectaEs401(String aud) {
        protegido("Bearer " + Datos.token(USER, aud, Duration.ofHours(1), Datos.JWT_SECRET, null), 401);
    }

    @Test
    void tokenSinAudienciaEs401() {
        protegido("Bearer " + Datos.token(USER, null, Duration.ofHours(1), Datos.JWT_SECRET, null), 401);
    }

    @Test
    void tokenValidoPasa() {
        when(filters.habilitados()).thenReturn(Flux.empty());
        protegido(bearer(), 200);
    }

    @Test
    void todasLasRutasDeNegocioExigenToken() {
        for (String ruta : new String[]{"/api/me", "/api/jobs", "/api/me/history", "/api/filters", "/api/jobs/" + UUID.randomUUID()})
            web.get().uri(ruta).exchange().expectStatus().isUnauthorized();
        web.post().uri("/api/auth/logout").exchange().expectStatus().isUnauthorized();
        web.patch().uri("/api/me").contentType(MediaType.APPLICATION_JSON).bodyValue("{}").exchange().expectStatus().isUnauthorized();
        web.post().uri("/api/jobs").exchange().expectStatus().isUnauthorized();
    }

    @Test
    void registroLoginYRefreshSonPublicos() {
        var sesion = JsonNodeFactory.instance.objectNode().put("access_token", "a").put("refresh_token", "r").put("expires_in", 3600);
        sesion.putObject("user").put("id", USER.toString()).put("email", "a@b.c");
        when(auth.signIn("a@b.c", "Clave12345")).thenReturn(Mono.just(sesion));
        when(auth.refresh("rt")).thenReturn(Mono.just(sesion));
        web.post().uri("/api/auth/login").contentType(MediaType.APPLICATION_JSON).bodyValue("{\"email\":\"a@b.c\",\"password\":\"Clave12345\"}").exchange().expectStatus().isOk();
        web.post().uri("/api/auth/refresh").contentType(MediaType.APPLICATION_JSON).bodyValue("{\"refreshToken\":\"rt\"}").exchange().expectStatus().isOk();
    }

    @Test
    void lasCabecerasDeSeguridadSeAplican() {
        web.get().uri("/api/me").exchange().expectHeader().valueEquals("X-Content-Type-Options", "nosniff")
                .expectHeader().exists("Cache-Control");
    }
}
