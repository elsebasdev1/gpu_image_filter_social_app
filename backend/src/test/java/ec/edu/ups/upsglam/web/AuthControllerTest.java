package ec.edu.ups.upsglam.web;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.support.Datos;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import reactor.core.publisher.Mono;

class AuthControllerTest extends WebSliceTest {
    static JsonNode sesion() {
        var n = JsonNodeFactory.instance.objectNode().put("access_token", "AT").put("refresh_token", "RT").put("expires_in", 3600).put("token_type", "bearer");
        n.putObject("user").put("id", USER.toString()).put("email", "ana@test.local");
        return n;
    }

    private WebTestClientBody post(String ruta, String cuerpo) {
        return new WebTestClientBody(web.post().uri(ruta).contentType(MediaType.APPLICATION_JSON).bodyValue(cuerpo).exchange());
    }

    record WebTestClientBody(org.springframework.test.web.reactive.server.WebTestClient.ResponseSpec r) {}

    @Test
    void registroCreaLaCuentaYDevuelveLaSesionSinContrasena() {
        when(auth.signUp(eq("ana@test.local"), eq("Clave12345"), eq("ana_01"), eq("Ana"))).thenReturn(Mono.just(sesion()));
        post("/api/auth/register", "{\"email\":\"ana@test.local\",\"password\":\"Clave12345\",\"username\":\"Ana_01\",\"displayName\":\"Ana\"}").r()
                .expectStatus().isCreated().expectBody()
                .jsonPath("$.accessToken").isEqualTo("AT").jsonPath("$.refreshToken").isEqualTo("RT").jsonPath("$.expiresIn").isEqualTo(3600)
                .jsonPath("$.user.id").isEqualTo(USER.toString()).jsonPath("$.user.email").isEqualTo("ana@test.local")
                .jsonPath("$.password").doesNotExist();
        verify(auth).signUp("ana@test.local", "Clave12345", "ana_01", "Ana");   // el username se normaliza a minúsculas
    }

    @Test
    void registroSinSesionInmediataIntentaIniciarSesion() {
        var sinSesion = JsonNodeFactory.instance.objectNode().put("id", USER.toString());
        when(auth.signUp(any(), any(), any(), any())).thenReturn(Mono.just(sinSesion));
        when(auth.signIn("ana@test.local", "Clave12345")).thenReturn(Mono.just(sesion()));
        post("/api/auth/register", "{\"email\":\"ana@test.local\",\"password\":\"Clave12345\"}").r().expectStatus().isCreated()
                .expectBody().jsonPath("$.accessToken").isEqualTo("AT");
    }

    @Test
    void registroConCorreoSinConfirmarDevuelveMensaje() {
        when(auth.signUp(any(), any(), any(), any())).thenReturn(Mono.just(JsonNodeFactory.instance.objectNode().put("id", USER.toString())));
        when(auth.signIn(any(), any())).thenReturn(Mono.error(new ApiException(HttpStatus.UNAUTHORIZED, "credenciales_invalidas", "x")));
        post("/api/auth/register", "{\"email\":\"ana@test.local\",\"password\":\"Clave12345\"}").r().expectStatus().isCreated()
                .expectBody().jsonPath("$.message").isNotEmpty().jsonPath("$.accessToken").doesNotExist();
    }

    @Test
    void registroValidaCorreoPasswordYUsername() {
        for (String malo : new String[]{
                "{\"email\":\"no-es-correo\",\"password\":\"Clave12345\"}",
                "{\"email\":\"a@b.c\",\"password\":\"corta\"}",
                "{\"email\":\"a@b.c\",\"password\":\"" + "x".repeat(73) + "\"}",
                "{\"email\":\"a@b.c\",\"password\":\"Clave12345\",\"username\":\"a b\"}",
                "{\"email\":\"a@b.c\",\"password\":\"Clave12345\",\"username\":\"ab\"}",
                "{\"email\":\"a@b.c\",\"password\":\"Clave12345\",\"displayName\":\"" + "n".repeat(61) + "\"}",
                "{\"password\":\"Clave12345\"}", "{}"}) {
            post("/api/auth/register", malo).r().expectStatus().isEqualTo(422).expectBody()
                    .jsonPath("$.error.code").isEqualTo("validacion").jsonPath("$.error.message").isNotEmpty();
        }
        verifyNoInteractions(auth);   // nada llega a Supabase con datos inválidos
    }

    @Test
    void jsonMalFormadoEsErrorDeEntrada() {
        post("/api/auth/login", "{no es json").r().expectStatus().is4xxClientError().expectBody().jsonPath("$.error.code").isNotEmpty();
        verifyNoInteractions(auth);
    }

    @Test
    void erroresDeSupabaseSePropaganConSuCodigo() {
        when(auth.signUp(any(), any(), any(), any())).thenReturn(Mono.error(new ApiException(HttpStatus.CONFLICT, "usuario_existente", "Ya existe una cuenta con ese correo.")));
        post("/api/auth/register", "{\"email\":\"ana@test.local\",\"password\":\"Clave12345\"}").r().expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.error.code").isEqualTo("usuario_existente");
        when(auth.signIn(any(), any())).thenReturn(Mono.error(new ApiException(HttpStatus.UNAUTHORIZED, "credenciales_invalidas", "Correo o contraseña incorrectos.")));
        post("/api/auth/login", "{\"email\":\"ana@test.local\",\"password\":\"mala\"}").r().expectStatus().isUnauthorized()
                .expectBody().jsonPath("$.error.code").isEqualTo("credenciales_invalidas");
        when(auth.signIn(any(), any())).thenReturn(Mono.error(new ApiException(HttpStatus.BAD_GATEWAY, "supabase_inaccesible", "No se pudo contactar a Supabase Auth.")));
        post("/api/auth/login", "{\"email\":\"ana@test.local\",\"password\":\"Clave12345\"}").r().expectStatus().isEqualTo(502);
    }

    @Test
    void loginYRefreshDevuelvenLaSesion() {
        when(auth.signIn("ana@test.local", "Clave12345")).thenReturn(Mono.just(sesion()));
        when(auth.refresh("RT")).thenReturn(Mono.just(sesion()));
        post("/api/auth/login", "{\"email\":\"ana@test.local\",\"password\":\"Clave12345\"}").r().expectStatus().isOk().expectBody().jsonPath("$.accessToken").isEqualTo("AT");
        post("/api/auth/refresh", "{\"refreshToken\":\"RT\"}").r().expectStatus().isOk().expectBody().jsonPath("$.refreshToken").isEqualTo("RT");
        post("/api/auth/refresh", "{\"refreshToken\":\"\"}").r().expectStatus().isEqualTo(422);
        post("/api/auth/login", "{\"email\":\"ana@test.local\"}").r().expectStatus().isEqualTo(422);
    }

    @Test
    void logoutReenviaElTokenDelUsuarioYResponde204() {
        String token = Datos.tokenValido(USER);
        when(auth.signOut(token)).thenReturn(Mono.empty());
        web.post().uri("/api/auth/logout").header("Authorization", "Bearer " + token).exchange().expectStatus().isNoContent();
        verify(auth).signOut(token);
    }
}
