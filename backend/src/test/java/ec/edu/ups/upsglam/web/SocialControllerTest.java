package ec.edu.ups.upsglam.web;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.social.SocialDtos.*;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.Mono;

class SocialControllerTest extends WebSliceTest {
    static final UUID POST = UUID.fromString("cccccccc-cccc-4ccc-8ccc-cccccccccccc");
    static final OffsetDateTime T0 = OffsetDateTime.parse("2026-11-28T20:00:00Z");
    static final AutorDto AUTOR = new AutorDto(USER, "ana", "Ana", null);

    static PostDto post(UUID id) {
        return new PostDto(id, AUTOR, "http://pub/p.jpg", 400, 300, "ups", "hola", 2, 1, true, true, T0, null, 0);
    }

    WebTestClient.RequestBodySpec con(WebTestClient.RequestBodySpec r) {
        return r;
    }

    private WebTestClient.ResponseSpec enviar(String metodo, String ruta, String json) {
        var req = web.method(org.springframework.http.HttpMethod.valueOf(metodo)).uri(ruta).header("Authorization", bearer());
        return (json == null ? req.exchange() : req.contentType(MediaType.APPLICATION_JSON).bodyValue(json).exchange());
    }

    // ------------------------------------------------------------------------------------------- feed y publicaciones
    @Test
    void feedPasaUsuarioDelTokenCursorYLimite() {
        when(social.feed(eq(USER), any(), any())).thenReturn(Mono.just(new PaginaCursor<>(List.of(post(POST)), "abc")));
        enviar("GET", "/api/feed?limit=5&cursor=xyz", null).expectStatus().isOk().expectBody()
                .jsonPath("$.items[0].id").isEqualTo(POST.toString()).jsonPath("$.items[0].author.username").isEqualTo("ana")
                .jsonPath("$.items[0].likeCount").isEqualTo(2).jsonPath("$.items[0].likedByMe").isEqualTo(true).jsonPath("$.nextCursor").isEqualTo("abc");
        verify(social).feed(USER, "xyz", 5);
        enviar("GET", "/api/feed", null).expectStatus().isOk();
        verify(social).feed(USER, null, null);
    }

    @Test
    void publicarResponde201ConLocation() {
        when(social.publicar(eq(USER), any(), any())).thenReturn(Mono.just(post(POST)));
        UUID job = UUID.randomUUID();
        enviar("POST", "/api/posts", "{\"jobId\":\"" + job + "\",\"caption\":\"hola\"}").expectStatus().isCreated()
                .expectHeader().valueEquals("Location", "/api/posts/" + POST).expectBody().jsonPath("$.id").isEqualTo(POST.toString());
        verify(social).publicar(USER, job, "hola");
    }

    @Test
    void publicarValidaElCuerpo() {
        for (String malo : new String[]{"{}", "{\"caption\":\"x\"}", "{\"jobId\":\"" + UUID.randomUUID() + "\",\"caption\":\"" + "x".repeat(501) + "\"}"})
            enviar("POST", "/api/posts", malo).expectStatus().isEqualTo(422).expectBody().jsonPath("$.error.code").isEqualTo("validacion");
        enviar("POST", "/api/posts", "{\"jobId\":\"no-es-uuid\"}").expectStatus().is4xxClientError();
        enviar("POST", "/api/posts", "{roto").expectStatus().is4xxClientError();
        verifyNoInteractions(social);
    }

    @Test
    void erroresDelServicioConservanEstadoYCodigo() {
        when(social.publicar(any(), any(), any())).thenReturn(Mono.error(ApiException.of(HttpStatus.CONFLICT, "ya_publicado", "Ya publicado.")),
                Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "job_no_encontrado", "No existe.")));
        String cuerpo = "{\"jobId\":\"" + UUID.randomUUID() + "\"}";
        enviar("POST", "/api/posts", cuerpo).expectStatus().isEqualTo(409).expectBody().jsonPath("$.error.code").isEqualTo("ya_publicado");
        enviar("POST", "/api/posts", cuerpo).expectStatus().isNotFound().expectBody().jsonPath("$.error.code").isEqualTo("job_no_encontrado");
    }

    @Test
    void verEditarYBorrarUnaPublicacion() {
        when(social.post(POST, USER)).thenReturn(Mono.just(post(POST)));
        when(social.editar(POST, USER, "nueva")).thenReturn(Mono.just(post(POST)));
        when(social.borrar(POST, USER)).thenReturn(Mono.empty());
        enviar("GET", "/api/posts/" + POST, null).expectStatus().isOk();
        enviar("PATCH", "/api/posts/" + POST, "{\"caption\":\"nueva\"}").expectStatus().isOk();
        enviar("DELETE", "/api/posts/" + POST, null).expectStatus().isNoContent().expectBody().isEmpty();
        verify(social).borrar(POST, USER);
    }

    @Test
    void editarValidaLaDescripcion() {
        enviar("PATCH", "/api/posts/" + POST, "{}").expectStatus().isEqualTo(422);
        enviar("PATCH", "/api/posts/" + POST, "{\"caption\":\"" + "x".repeat(501) + "\"}").expectStatus().isEqualTo(422);
        verify(social, never()).editar(any(), any(), any());
    }

    @Test
    void ajenaEs403() {
        when(social.editar(any(), any(), any())).thenReturn(Mono.error(ApiException.of(HttpStatus.FORBIDDEN, "prohibido", "No es tuya.")));
        when(social.borrar(any(), any())).thenReturn(Mono.error(ApiException.of(HttpStatus.FORBIDDEN, "prohibido", "No es tuya.")));
        enviar("PATCH", "/api/posts/" + POST, "{\"caption\":\"x\"}").expectStatus().isForbidden().expectBody().jsonPath("$.error.code").isEqualTo("prohibido");
        enviar("DELETE", "/api/posts/" + POST, null).expectStatus().isForbidden();
    }

    @Test
    void idsInvalidosSon422() {
        for (String ruta : new String[]{"/api/posts/no-es-uuid", "/api/posts/123/like", "/api/posts/x/comments", "/api/posts/" + POST + "/comments/basura"})
            enviar(ruta.endsWith("like") ? "PUT" : ruta.contains("/comments/") ? "DELETE" : "GET", ruta, null).expectStatus().isEqualTo(422).expectBody().jsonPath("$.error.code").isEqualTo("entrada_invalida");
        verifyNoInteractions(social);
    }

    // ------------------------------------------------------------------------------------------- me gusta y comentarios
    @Test
    void likeYUnlikeDevuelvenElEstado() {
        when(social.like(POST, USER)).thenReturn(Mono.just(new LikeDto(true, 3)));
        when(social.quitarLike(POST, USER)).thenReturn(Mono.just(new LikeDto(false, 2)));
        enviar("PUT", "/api/posts/" + POST + "/like", null).expectStatus().isOk().expectBody().jsonPath("$.liked").isEqualTo(true).jsonPath("$.likeCount").isEqualTo(3);
        enviar("DELETE", "/api/posts/" + POST + "/like", null).expectStatus().isOk().expectBody().jsonPath("$.liked").isEqualTo(false).jsonPath("$.likeCount").isEqualTo(2);
    }

    @Test
    void listaDeLikes() {
        when(social.likers(eq(POST), eq(USER), any(), any())).thenReturn(Mono.just(new PaginaCursor<>(List.of(new LikerDto(AUTOR, T0)), null)));
        enviar("GET", "/api/posts/" + POST + "/likes?limit=10&cursor=c1", null).expectStatus().isOk().expectBody().jsonPath("$.items[0].user.username").isEqualTo("ana");
        verify(social).likers(POST, USER, "c1", 10);
    }

    @Test
    void comentarios() {
        UUID cid = UUID.randomUUID();
        ComentarioDto c = new ComentarioDto(cid, POST, AUTOR, "bonito", true, T0);
        when(social.comentarios(eq(POST), eq(USER), any(), any())).thenReturn(Mono.just(new PaginaCursor<>(List.of(c), null)));
        when(social.comentar(POST, USER, "bonito")).thenReturn(Mono.just(c));
        when(social.borrarComentario(POST, cid, USER)).thenReturn(Mono.empty());
        enviar("GET", "/api/posts/" + POST + "/comments", null).expectStatus().isOk().expectBody().jsonPath("$.items[0].body").isEqualTo("bonito").jsonPath("$.items[0].mine").isEqualTo(true);
        enviar("POST", "/api/posts/" + POST + "/comments", "{\"body\":\"bonito\"}").expectStatus().isCreated().expectBody().jsonPath("$.id").isEqualTo(cid.toString());
        enviar("DELETE", "/api/posts/" + POST + "/comments/" + cid, null).expectStatus().isNoContent();
        verify(social).borrarComentario(POST, cid, USER);
    }

    @Test
    void comentarioInvalido() {
        for (String malo : new String[]{"{}", "{\"body\":\"\"}", "{\"body\":\"   \"}", "{\"body\":\"" + "x".repeat(501) + "\"}"})
            enviar("POST", "/api/posts/" + POST + "/comments", malo).expectStatus().isEqualTo(422).expectBody().jsonPath("$.error.code").isEqualTo("validacion");
        verify(social, never()).comentar(any(), any(), any());
    }

    // ------------------------------------------------------------------------------------------- usuarios
    @Test
    void busquedaYPerfiles() {
        when(social.buscar(eq("an"), any())).thenReturn(Mono.just(List.of(AUTOR)));
        when(social.perfil("ana", USER)).thenReturn(Mono.just(new PerfilPublicoDto(USER, "ana", "Ana", "bio", null, 4, true, T0)));
        when(social.deUsuario(eq(USER), eq("ana"), any(), any())).thenReturn(Mono.just(new PaginaCursor<>(List.of(post(POST)), null)));
        enviar("GET", "/api/users?q=an&limit=5", null).expectStatus().isOk().expectBody().jsonPath("$[0].username").isEqualTo("ana");
        verify(social).buscar("an", 5);
        enviar("GET", "/api/users", null).expectStatus().isEqualTo(422);   // falta q
        enviar("GET", "/api/users/ana", null).expectStatus().isOk().expectBody().jsonPath("$.postCount").isEqualTo(4).jsonPath("$.isMe").isEqualTo(true);
        enviar("GET", "/api/users/ana/posts?limit=2", null).expectStatus().isOk().expectBody().jsonPath("$.items[0].filter").isEqualTo("ups");
        verify(social).deUsuario(USER, "ana", null, 2);
    }

    // ------------------------------------------------------------------------------------------- seguridad
    @Test
    void ningunaRutaSocialFuncionaSinToken() {
        String id = POST.toString();
        for (String[] r : new String[][]{{"GET", "/api/feed"}, {"POST", "/api/posts"}, {"GET", "/api/posts/" + id}, {"PATCH", "/api/posts/" + id}, {"DELETE", "/api/posts/" + id},
                {"PUT", "/api/posts/" + id + "/like"}, {"DELETE", "/api/posts/" + id + "/like"}, {"GET", "/api/posts/" + id + "/likes"}, {"GET", "/api/posts/" + id + "/comments"},
                {"POST", "/api/posts/" + id + "/comments"}, {"DELETE", "/api/posts/" + id + "/comments/" + id}, {"GET", "/api/users?q=a"}, {"GET", "/api/users/ana"},
                {"GET", "/api/users/ana/posts"}, {"DELETE", "/api/me/avatar"}})
            web.method(org.springframework.http.HttpMethod.valueOf(r[0])).uri(r[1]).exchange().expectStatus().isUnauthorized();
        verifyNoInteractions(social);
    }

    // ------------------------------------------------------------------------------------------- remix
    @Test
    void remixesYCadenaUsanElUsuarioDelToken() {
        UUID padre = UUID.randomUUID();
        var origen = new ec.edu.ups.upsglam.social.SocialDtos.RemixOrigenDto(padre, USER, "ana", "Ana");
        var remix = new PostDto(POST, AUTOR, "http://pub/r.jpg", 400, 300, "sobel", "mi versión", 0, 0, false, true, T0, origen, 0);
        when(social.remixes(eq(padre), eq(USER), any(), any())).thenReturn(Mono.just(new PaginaCursor<>(List.of(remix), null)));
        when(social.cadena(POST, USER)).thenReturn(Mono.just(List.of(post(padre), remix)));
        enviar("GET", "/api/posts/" + padre + "/remixes?limit=4", null).expectStatus().isOk().expectBody()
                .jsonPath("$.items[0].remixOf.postId").isEqualTo(padre.toString()).jsonPath("$.items[0].remixOf.username").isEqualTo("ana");
        verify(social).remixes(padre, USER, null, 4);
        enviar("GET", "/api/posts/" + POST + "/chain", null).expectStatus().isOk().expectBody()
                .jsonPath("$.length()").isEqualTo(2).jsonPath("$[0].remixOf").isEmpty().jsonPath("$[1].remixOf.postId").isEqualTo(padre.toString());
        enviar("GET", "/api/posts/no-es-uuid/chain", null).expectStatus().is4xxClientError();
    }
}
