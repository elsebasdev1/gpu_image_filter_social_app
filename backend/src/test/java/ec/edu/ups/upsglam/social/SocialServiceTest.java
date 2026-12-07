package ec.edu.ups.upsglam.social;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.jobs.JobRepository;
import ec.edu.ups.upsglam.jobs.JobRepository.JobRow;
import ec.edu.ups.upsglam.profile.ProfileRepository;
import ec.edu.ups.upsglam.profile.ProfileRepository.Perfil;
import ec.edu.ups.upsglam.social.PostRepository.*;
import ec.edu.ups.upsglam.supabase.StorageClient;
import ec.edu.ups.upsglam.support.Datos;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Reglas sociales con repositorios y Storage simulados: autorización, compensación y paginación. */
class SocialServiceTest {
    static final UUID ME = UUID.fromString("aaaaaaaa-aaaa-4aaa-8aaa-aaaaaaaaaaaa");
    static final UUID OTRO = UUID.fromString("bbbbbbbb-bbbb-4bbb-8bbb-bbbbbbbbbbbb");
    static final OffsetDateTime T0 = OffsetDateTime.parse("2026-11-28T20:00:00Z");

    PostRepository posts = mock(PostRepository.class);
    JobRepository jobs = mock(JobRepository.class);
    ProfileRepository profiles = mock(ProfileRepository.class);
    StorageClient storage = mock(StorageClient.class);
    SocialService social;

    @BeforeEach
    void preparar() {
        social = new SocialService(posts, jobs, profiles, storage, Datos.props());
        when(storage.publicObjectUrl(anyString(), anyString())).thenAnswer(i -> "http://pub/" + i.getArgument(0) + "/" + i.getArgument(1));
        when(storage.copy(any(), any(), any(), any())).thenReturn(Mono.empty());
        when(storage.delete(any(), any())).thenReturn(Mono.empty());
        when(posts.insertar(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.empty());
        when(posts.jobYaPublicado(any())).thenReturn(Mono.just(false));
    }

    static JobRow job(String estado, String resultado, Integer w, Integer h) {
        return new JobRow(UUID.randomUUID(), ME, "ups", "{}", estado, "o", resultado, null, null, T0, null, null, true, w, h, 256, 1, 100, 1, 1L, 1.0, 1.0, 1.0, 1.0, 1.0, 1.0, "g", "k");
    }

    static PostRow post(UUID id, UUID dueno, long likes, long comentarios, boolean likedByMe) {
        return new PostRow(id, dueno, "ana", "Ana", "u/avatar.png", "ups", "hola", dueno + "/" + id + ".jpg", 400, 300, T0, likes, comentarios, likedByMe, null, null, null, null, 0);
    }

    static ComentarioRow comentario(UUID id, UUID post, UUID autor, UUID duenoPost) {
        return new ComentarioRow(id, post, autor, "texto", T0, "beto", null, null, duenoPost);
    }

    static void error(Throwable e, int http, String code) {
        assertThat(e).isInstanceOf(ApiException.class);
        assertThat(((ApiException) e).status().value()).isEqualTo(http);
        assertThat(((ApiException) e).code()).isEqualTo(code);
    }

    // ------------------------------------------------------------------------------------------- publicar
    @Test
    void publicarCopiaDentroDeStorageEInsertaConLasDimensionesDelProcesamiento() {
        JobRow j = job("DONE", ME + "/j/result.jpg", 400, 300);
        when(jobs.findOne(j.id(), ME)).thenReturn(Mono.just(j));
        when(posts.find(any(), eq(ME))).thenAnswer(i -> Mono.just(post(i.getArgument(0), ME, 0, 0, false)));
        StepVerifier.create(social.publicar(ME, j.id(), "  hola  ")).assertNext(p -> {
            assertThat(p.mine()).isTrue();
            assertThat(p.imageUrl()).startsWith("http://pub/posts/" + ME + "/").endsWith(".jpg");
            assertThat(p.author().avatarUrl()).isEqualTo("http://pub/posts/u/avatar.png");
            assertThat(p.filter()).isEqualTo("ups");
        }).verifyComplete();
        ArgumentCaptor<UUID> postId = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<String> destino = ArgumentCaptor.forClass(String.class);
        InOrder orden = inOrder(storage, posts);
        orden.verify(storage).copy(eq(StorageClient.RESULTS), eq(ME + "/j/result.jpg"), eq(StorageClient.POSTS), destino.capture());
        orden.verify(posts).insertar(postId.capture(), eq(ME), eq(j.id()), eq("hola"), eq(destino.getValue()), eq(400), eq(300));   // primero la copia, luego la fila
        assertThat(destino.getValue()).isEqualTo(ME + "/" + postId.getValue() + ".jpg");
        verify(storage, never()).delete(any(), any());
    }

    @Test
    void captionNuloSeGuardaVacio() {
        JobRow j = job("DONE", "r", 10, 10);
        when(jobs.findOne(j.id(), ME)).thenReturn(Mono.just(j));
        when(posts.find(any(), any())).thenAnswer(i -> Mono.just(post(i.getArgument(0), ME, 0, 0, false)));
        StepVerifier.create(social.publicar(ME, j.id(), null)).expectNextCount(1).verifyComplete();
        verify(posts).insertar(any(), any(), any(), eq(""), any(), any(), any());
    }

    @Test
    void publicarElResultadoDeOtroUsuarioOInexistenteEs404() {
        when(jobs.findOne(any(), eq(ME))).thenReturn(Mono.empty());   // findOne ya filtra por usuario
        StepVerifier.create(social.publicar(ME, UUID.randomUUID(), "x")).expectErrorSatisfies(e -> error(e, 404, "job_no_encontrado")).verify();
        verifyNoInteractions(storage);
    }

    @Test
    void soloSePublicanProcesamientosTerminados() {
        for (String estado : new String[]{"PENDING", "RUNNING", "FAILED", "REJECTED"}) {
            JobRow j = job(estado, null, null, null);
            when(jobs.findOne(j.id(), ME)).thenReturn(Mono.just(j));
            StepVerifier.create(social.publicar(ME, j.id(), "x")).expectErrorSatisfies(e -> error(e, 409, "job_no_listo")).verify();
        }
        verifyNoInteractions(storage);
        verify(posts, never()).insertar(any(), any(), any(), any(), any(), any(), any());
    }

    @Test
    void siYaEstaPublicadoNoCopiaNada() {
        JobRow j = job("DONE", "r", 10, 10);
        when(jobs.findOne(j.id(), ME)).thenReturn(Mono.just(j));
        when(posts.jobYaPublicado(j.id())).thenReturn(Mono.just(true));
        StepVerifier.create(social.publicar(ME, j.id(), "x")).expectErrorSatisfies(e -> error(e, 409, "ya_publicado")).verify();
        verifyNoInteractions(storage);
    }

    @Test
    void siGanaOtraPublicacionSimultaneaSeBorraLaCopiaYSeResponde409() {
        JobRow j = job("DONE", "r", 10, 10);
        when(jobs.findOne(j.id(), ME)).thenReturn(Mono.just(j));
        when(posts.insertar(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.error(new DuplicateKeyException("uq_job")));
        StepVerifier.create(social.publicar(ME, j.id(), "x")).expectErrorSatisfies(e -> error(e, 409, "ya_publicado")).verify();
        ArgumentCaptor<List<String>> borrados = ArgumentCaptor.forClass(List.class);
        verify(storage).delete(eq(StorageClient.POSTS), borrados.capture());   // compensación: no quedan archivos huérfanos
        assertThat(borrados.getValue()).hasSize(1).allSatisfy(p -> assertThat(p).startsWith(ME + "/"));
    }

    @Test
    void siFallaElInsertPorOtroMotivoTambienSeCompensaYSePropagaElError() {
        JobRow j = job("DONE", "r", 10, 10);
        when(jobs.findOne(j.id(), ME)).thenReturn(Mono.just(j));
        when(posts.insertar(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.error(new IllegalStateException("BD caída")));
        StepVerifier.create(social.publicar(ME, j.id(), "x")).expectError(IllegalStateException.class).verify();
        verify(storage).delete(eq(StorageClient.POSTS), anyList());
    }

    @Test
    void siFallaLaCopiaNoSeInsertaNiSeBorraNada() {
        JobRow j = job("DONE", "r", 10, 10);
        when(jobs.findOne(j.id(), ME)).thenReturn(Mono.just(j));
        when(storage.copy(any(), any(), any(), any())).thenReturn(Mono.error(ApiException.of(HttpStatus.BAD_GATEWAY, "storage_error", "x")));
        StepVerifier.create(social.publicar(ME, j.id(), "x")).expectErrorSatisfies(e -> error(e, 502, "storage_error")).verify();
        verify(posts, never()).insertar(any(), any(), any(), any(), any(), any(), any());
        verify(storage, never()).delete(any(), any());
    }

    @Test
    void siFallaLaCompensacionIgualSeDevuelveElErrorOriginal() {
        JobRow j = job("DONE", "r", 10, 10);
        when(jobs.findOne(j.id(), ME)).thenReturn(Mono.just(j));
        when(posts.insertar(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.error(new DuplicateKeyException("uq")));
        when(storage.delete(any(), any())).thenReturn(Mono.error(new RuntimeException("storage caído")));
        StepVerifier.create(social.publicar(ME, j.id(), "x")).expectErrorSatisfies(e -> error(e, 409, "ya_publicado")).verify();
    }

    // ------------------------------------------------------------------------------------------- editar y borrar
    @Test
    void soloElAutorEditaYLaDescripcionSeRecorta() {
        UUID id = UUID.randomUUID();
        when(posts.find(id, ME)).thenReturn(Mono.just(post(id, ME, 0, 0, false)));
        when(posts.actualizarCaption(id, ME, "nueva")).thenReturn(Mono.just(1L));
        StepVerifier.create(social.editar(id, ME, "  nueva  ")).expectNextCount(1).verifyComplete();
        verify(posts).actualizarCaption(id, ME, "nueva");
    }

    @Test
    void editarUnaPublicacionAjenaEs403YNoTocaLaBase() {
        UUID id = UUID.randomUUID();
        when(posts.find(id, OTRO)).thenReturn(Mono.just(post(id, ME, 0, 0, false)));
        StepVerifier.create(social.editar(id, OTRO, "x")).expectErrorSatisfies(e -> error(e, 403, "prohibido")).verify();
        verify(posts, never()).actualizarCaption(any(), any(), any());
    }

    @Test
    void editarOBorrarUnaInexistenteEs404() {
        when(posts.find(any(), any())).thenReturn(Mono.empty());
        StepVerifier.create(social.editar(UUID.randomUUID(), ME, "x")).expectErrorSatisfies(e -> error(e, 404, "post_no_encontrado")).verify();
        StepVerifier.create(social.borrar(UUID.randomUUID(), ME)).expectErrorSatisfies(e -> error(e, 404, "post_no_encontrado")).verify();
    }

    @Test
    void borrarEliminaLaFilaYDespuesElArchivo() {
        UUID id = UUID.randomUUID();
        PostRow p = post(id, ME, 0, 0, false);
        when(posts.find(id, ME)).thenReturn(Mono.just(p));
        when(posts.borrar(id, ME)).thenReturn(Mono.just(1L));
        StepVerifier.create(social.borrar(id, ME)).verifyComplete();
        InOrder orden = inOrder(posts, storage);
        orden.verify(posts).borrar(id, ME);
        orden.verify(storage).delete(StorageClient.POSTS, List.of(p.imagePath()));
    }

    @Test
    void siFallaElBorradoDelArchivoLaPublicacionIgualSeElimina() {
        UUID id = UUID.randomUUID();
        when(posts.find(id, ME)).thenReturn(Mono.just(post(id, ME, 0, 0, false)));
        when(posts.borrar(id, ME)).thenReturn(Mono.just(1L));
        when(storage.delete(any(), any())).thenReturn(Mono.error(new RuntimeException("storage caído")));
        StepVerifier.create(social.borrar(id, ME)).verifyComplete();   // mejor esfuerzo: el usuario ya no la ve
    }

    @Test
    void borrarUnaPublicacionAjenaEs403ySeConserva() {
        UUID id = UUID.randomUUID();
        when(posts.find(id, OTRO)).thenReturn(Mono.just(post(id, ME, 0, 0, false)));
        StepVerifier.create(social.borrar(id, OTRO)).expectErrorSatisfies(e -> error(e, 403, "prohibido")).verify();
        verify(posts, never()).borrar(any(), any());
        verifyNoInteractions(storage);
    }

    // ------------------------------------------------------------------------------------------- me gusta
    @Test
    void likeEsIdempotenteYDevuelveElContadorActual() {
        UUID id = UUID.randomUUID();
        when(posts.find(id, OTRO)).thenReturn(Mono.just(post(id, ME, 0, 0, false)));
        when(posts.darLike(id, OTRO)).thenReturn(Mono.empty());
        when(posts.quitarLike(id, OTRO)).thenReturn(Mono.empty());
        when(posts.contarLikes(id)).thenReturn(Mono.just(7L));
        StepVerifier.create(social.like(id, OTRO)).expectNext(new SocialDtos.LikeDto(true, 7)).verifyComplete();
        StepVerifier.create(social.quitarLike(id, OTRO)).expectNext(new SocialDtos.LikeDto(false, 7)).verifyComplete();
    }

    @Test
    void likeEnUnaPublicacionInexistenteEs404SinEscribir() {
        when(posts.find(any(), any())).thenReturn(Mono.empty());
        StepVerifier.create(social.like(UUID.randomUUID(), ME)).expectErrorSatisfies(e -> error(e, 404, "post_no_encontrado")).verify();
        StepVerifier.create(social.quitarLike(UUID.randomUUID(), ME)).expectErrorSatisfies(e -> error(e, 404, "post_no_encontrado")).verify();
        verify(posts, never()).darLike(any(), any());
        verify(posts, never()).quitarLike(any(), any());
    }

    @Test
    void listaDeLikesPaginadaConCursorDelUltimoEntregado() {
        UUID id = UUID.randomUUID();
        when(posts.find(id, ME)).thenReturn(Mono.just(post(id, ME, 3, 0, false)));
        List<LikerRow> filas = new ArrayList<>();
        for (int i = 0; i < 3; i++) filas.add(new LikerRow(UUID.randomUUID(), "u" + i, null, null, T0.minusMinutes(i)));
        when(posts.likers(eq(id), isNull(), eq(3))).thenReturn(Flux.fromIterable(filas));   // pidió limit+1 = 3
        StepVerifier.create(social.likers(id, ME, null, 2)).assertNext(p -> {
            assertThat(p.items()).hasSize(2);
            assertThat(p.nextCursor()).isNotNull();
            Cursor c = Cursor.decodificar(p.nextCursor());
            assertThat(c.id()).isEqualTo(filas.get(1).userId());   // el cursor apunta al último VISIBLE, no al sobrante
            assertThat(c.ts()).isEqualTo(filas.get(1).likedAt());
        }).verifyComplete();
    }

    // ------------------------------------------------------------------------------------------- feed y paginación
    @Test
    void feedConExactamenteUnaPaginaNoDaCursor() {
        when(posts.feed(eq(ME), isNull(), eq(3))).thenReturn(Flux.just(post(UUID.randomUUID(), ME, 0, 0, false), post(UUID.randomUUID(), OTRO, 1, 2, true)));
        StepVerifier.create(social.feed(ME, null, 2)).assertNext(p -> {
            assertThat(p.items()).hasSize(2);
            assertThat(p.nextCursor()).isNull();   // limit=2 y solo hay 2: no hay página siguiente (no se adivina por tamaño)
            assertThat(p.items().get(0).mine()).isTrue();
            assertThat(p.items().get(1).mine()).isFalse();
            assertThat(p.items().get(1).likedByMe()).isTrue();
            assertThat(p.items().get(1).commentCount()).isEqualTo(2);
        }).verifyComplete();
    }

    @Test
    void feedPidiendoUnoDeMasDetectaLaSiguientePagina() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID(), c = UUID.randomUUID();
        when(posts.feed(eq(ME), isNull(), eq(3))).thenReturn(Flux.just(post(a, ME, 0, 0, false), post(b, ME, 0, 0, false), post(c, ME, 0, 0, false)));
        StepVerifier.create(social.feed(ME, null, 2)).assertNext(p -> {
            assertThat(p.items()).extracting(SocialDtos.PostDto::id).containsExactly(a, b);
            assertThat(Cursor.decodificar(p.nextCursor()).id()).isEqualTo(b);
        }).verifyComplete();
    }

    @Test
    void feedAcotaElLimiteYPasaElCursorDecodificado() {
        Cursor c = new Cursor(T0, UUID.randomUUID());
        when(posts.feed(any(), any(), anyInt())).thenReturn(Flux.empty());
        social.feed(ME, c.codificar(), 1000).block();
        verify(posts).feed(ME, c, 51);          // tope 50 (+1)
        social.feed(ME, null, null).block();
        verify(posts).feed(ME, null, 21);       // por defecto 20 (+1)
        social.feed(ME, null, -3).block();
        verify(posts).feed(ME, null, 2);        // mínimo 1 (+1)
    }

    @Test
    void feedConCursorInvalidoEsErrorDelClienteSinConsultar() {
        assertThat(org.junit.jupiter.api.Assertions.assertThrows(ApiException.class, () -> social.feed(ME, "basura", 10))).extracting(ApiException::code).isEqualTo("cursor_invalido");
        verify(posts, never()).feed(any(), any(), anyInt());
    }

    @Test
    void cuadriculaDeUnPerfilBuscaPorUsernameEnMinusculas() {
        UUID autor = UUID.randomUUID();
        when(profiles.findByUsername("beto")).thenReturn(Mono.just(new Perfil(autor, "beto", null, null, null, T0)));
        when(posts.deUsuario(eq(ME), eq(autor), isNull(), eq(21))).thenReturn(Flux.empty());
        StepVerifier.create(social.deUsuario(ME, "BETO", null, null)).assertNext(p -> assertThat(p.items()).isEmpty()).verifyComplete();
        when(profiles.findByUsername("nadie")).thenReturn(Mono.empty());
        StepVerifier.create(social.deUsuario(ME, "nadie", null, null)).expectErrorSatisfies(e -> error(e, 404, "usuario_no_encontrado")).verify();
    }

    // ------------------------------------------------------------------------------------------- comentarios
    @Test
    void comentarRecortaElTextoYDevuelveElComentarioConSuAutor() {
        UUID id = UUID.randomUUID(), cid = UUID.randomUUID();
        when(posts.find(id, ME)).thenReturn(Mono.just(post(id, OTRO, 0, 0, false)));
        when(posts.insertarComentario(id, ME, "qué bonito")).thenReturn(Mono.just(cid));
        when(posts.comentario(cid)).thenReturn(Mono.just(comentario(cid, id, ME, OTRO)));
        StepVerifier.create(social.comentar(id, ME, "  qué bonito  ")).assertNext(c -> {
            assertThat(c.mine()).isTrue();
            assertThat(c.postId()).isEqualTo(id);
        }).verifyComplete();
    }

    @Test
    void comentarEnUnaInexistenteEs404SinInsertar() {
        when(posts.find(any(), any())).thenReturn(Mono.empty());
        StepVerifier.create(social.comentar(UUID.randomUUID(), ME, "hola")).expectErrorSatisfies(e -> error(e, 404, "post_no_encontrado")).verify();
        verify(posts, never()).insertarComentario(any(), any(), any());
    }

    @Test
    void comentariosEnOrdenCronologicoConMineSegunQuienMira() {
        UUID id = UUID.randomUUID();
        when(posts.find(id, ME)).thenReturn(Mono.just(post(id, ME, 0, 2, false)));
        when(posts.comentarios(eq(id), isNull(), eq(21))).thenReturn(Flux.just(comentario(UUID.randomUUID(), id, ME, ME), comentario(UUID.randomUUID(), id, OTRO, ME)));
        StepVerifier.create(social.comentarios(id, ME, null, null)).assertNext(p -> assertThat(p.items()).extracting(SocialDtos.ComentarioDto::mine).containsExactly(true, false)).verifyComplete();
    }

    @Test
    void borrarComentarioPermitidoAlAutorYAlDuenoDeLaPublicacion() {
        UUID post = UUID.randomUUID(), cid = UUID.randomUUID();
        when(posts.borrarComentario(cid)).thenReturn(Mono.just(1L));
        when(posts.comentario(cid)).thenReturn(Mono.just(comentario(cid, post, OTRO, ME)));   // comentario de OTRO en el post de ME
        StepVerifier.create(social.borrarComentario(post, cid, OTRO)).verifyComplete();        // el autor
        StepVerifier.create(social.borrarComentario(post, cid, ME)).verifyComplete();          // el dueño del post modera
        verify(posts, times(2)).borrarComentario(cid);
    }

    @Test
    void borrarComentarioDeUnTerceroEs403() {
        UUID post = UUID.randomUUID(), cid = UUID.randomUUID(), tercero = UUID.randomUUID();
        when(posts.comentario(cid)).thenReturn(Mono.just(comentario(cid, post, OTRO, ME)));
        StepVerifier.create(social.borrarComentario(post, cid, tercero)).expectErrorSatisfies(e -> error(e, 403, "prohibido")).verify();
        verify(posts, never()).borrarComentario(any());
    }

    @Test
    void borrarComentarioDeOtraPublicacionOInexistenteEs404() {
        UUID post = UUID.randomUUID(), cid = UUID.randomUUID();
        when(posts.comentario(cid)).thenReturn(Mono.just(comentario(cid, UUID.randomUUID(), ME, ME)));   // pertenece a OTRO post
        StepVerifier.create(social.borrarComentario(post, cid, ME)).expectErrorSatisfies(e -> error(e, 404, "comentario_no_encontrado")).verify();
        when(posts.comentario(cid)).thenReturn(Mono.empty());
        StepVerifier.create(social.borrarComentario(post, cid, ME)).expectErrorSatisfies(e -> error(e, 404, "comentario_no_encontrado")).verify();
        verify(posts, never()).borrarComentario(any());
    }

    // ------------------------------------------------------------------------------------------- usuarios
    @Test
    void perfilPublicoConContadorYBanderaIsMe() {
        UUID id = UUID.randomUUID();
        when(profiles.findByUsername("ana")).thenReturn(Mono.just(new Perfil(id, "ana", "Ana", "bio", "u/a.png", T0)));
        when(posts.contarDeUsuario(id)).thenReturn(Mono.just(12L));
        StepVerifier.create(social.perfil("ANA", id)).assertNext(p -> {
            assertThat(p.postCount()).isEqualTo(12);
            assertThat(p.isMe()).isTrue();
            assertThat(p.avatarUrl()).isEqualTo("http://pub/posts/u/a.png");
        }).verifyComplete();
        StepVerifier.create(social.perfil("ana", OTRO)).assertNext(p -> assertThat(p.isMe()).isFalse()).verifyComplete();
        when(profiles.findByUsername("nadie")).thenReturn(Mono.empty());
        StepVerifier.create(social.perfil("nadie", ME)).expectErrorSatisfies(e -> error(e, 404, "usuario_no_encontrado")).verify();
    }

    @Test
    void busquedaEscapaLosComodinesDeLike() {
        when(profiles.buscar(anyString(), anyString(), anyInt())).thenReturn(Flux.just(new UsuarioRow(UUID.randomUUID(), "a_b", "AB", null)));
        StepVerifier.create(social.buscar("  A_b%\\ ", 5)).assertNext(l -> assertThat(l).extracting(SocialDtos.AutorDto::username).containsExactly("a_b")).verifyComplete();
        verify(profiles).buscar("a\\_b\\%\\\\", "a_b%\\", 5);   // _ % y \ escapados; el texto exacto sin escapar
    }

    @Test
    void busquedaAcotaElLimiteA20YRechazaConsultasInvalidas() {
        when(profiles.buscar(any(), any(), anyInt())).thenReturn(Flux.empty());
        social.buscar("ana", 50).block();
        verify(profiles).buscar("ana", "ana", 20);
        social.buscar("ana", null).block();
        verify(profiles, times(2)).buscar("ana", "ana", 20);
        for (String mala : new String[]{null, "", "   ", "x".repeat(31)})
            StepVerifier.create(social.buscar(mala, 5)).expectErrorSatisfies(e -> error(e, 422, "consulta_invalida")).verify();
    }

    // ------------------------------------------------------------------------------------------- remix
    static PostRow remix(UUID id, UUID dueno, UUID padre, UUID duenoPadre, long remixes) {
        return new PostRow(id, dueno, "beto", "Beto", null, "sobel", "mi versión", dueno + "/" + id + ".jpg", 400, 300, T0, 0, 0, false,
                padre, duenoPadre, "ana", "Ana", remixes);
    }

    @Test
    void unRemixExponeSuOriginalYUnaPublicacionNormalNo() {
        UUID padre = UUID.randomUUID(), hijo = UUID.randomUUID();
        when(posts.find(hijo, ME)).thenReturn(Mono.just(remix(hijo, ME, padre, OTRO, 0)));
        when(posts.find(padre, ME)).thenReturn(Mono.just(post(padre, OTRO, 1, 0, false)));
        StepVerifier.create(social.post(hijo, ME)).assertNext(p -> {
            assertThat(p.remixOf()).isNotNull();
            assertThat(p.remixOf().postId()).isEqualTo(padre);
            assertThat(p.remixOf().userId()).isEqualTo(OTRO);
            assertThat(p.remixOf().username()).isEqualTo("ana");
            assertThat(p.remixCount()).isZero();
        }).verifyComplete();
        StepVerifier.create(social.post(padre, ME)).assertNext(p -> assertThat(p.remixOf()).isNull()).verifyComplete();
    }

    @Test
    void elContadorDeRemixesLlegaEnLaPublicacionOriginal() {
        UUID padre = UUID.randomUUID();
        when(posts.find(padre, ME)).thenReturn(Mono.just(new PostRow(padre, OTRO, "ana", "Ana", null, "ups", "x", "p", 1, 1, T0, 0, 0, false, null, null, null, null, 3)));
        StepVerifier.create(social.post(padre, ME)).assertNext(p -> assertThat(p.remixCount()).isEqualTo(3)).verifyComplete();
    }

    @Test
    void remixesPaginaPorCursorYDetectaLaSiguientePagina() {
        UUID padre = UUID.randomUUID();
        when(posts.find(padre, ME)).thenReturn(Mono.just(post(padre, OTRO, 0, 0, false)));
        when(posts.remixes(eq(ME), eq(padre), isNull(), eq(3))).thenReturn(Flux.just(remix(UUID.randomUUID(), ME, padre, OTRO, 0),
                remix(UUID.randomUUID(), OTRO, padre, OTRO, 0), remix(UUID.randomUUID(), OTRO, padre, OTRO, 0)));
        StepVerifier.create(social.remixes(padre, ME, null, 2)).assertNext(pg -> {
            assertThat(pg.items()).hasSize(2);
            assertThat(pg.nextCursor()).isNotNull();
            assertThat(pg.items().get(0).mine()).isTrue();
        }).verifyComplete();
    }

    @Test
    void remixesDeUnaPublicacionInexistenteEs404() {
        when(posts.find(any(), any())).thenReturn(Mono.empty());
        StepVerifier.create(social.remixes(UUID.randomUUID(), ME, null, null)).expectErrorSatisfies(e -> error(e, 404, "post_no_encontrado")).verify();
        StepVerifier.create(social.cadena(UUID.randomUUID(), ME)).expectErrorSatisfies(e -> error(e, 404, "post_no_encontrado")).verify();
    }

    @Test
    void laCadenaVieneEnOrdenDeLaRaizALaPublicacion() {
        UUID raiz = UUID.randomUUID(), medio = UUID.randomUUID(), hoja = UUID.randomUUID();
        when(posts.find(hoja, ME)).thenReturn(Mono.just(remix(hoja, ME, medio, OTRO, 0)));
        when(posts.cadena(ME, hoja)).thenReturn(Flux.just(post(raiz, OTRO, 0, 0, false), remix(medio, OTRO, raiz, OTRO, 1), remix(hoja, ME, medio, OTRO, 0)));
        StepVerifier.create(social.cadena(hoja, ME)).assertNext(c -> {
            assertThat(c).extracting(PostDto -> PostDto.id()).containsExactly(raiz, medio, hoja);
            assertThat(c.get(0).remixOf()).isNull();
            assertThat(c.get(2).mine()).isTrue();
        }).verifyComplete();
    }
}
