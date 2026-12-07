package ec.edu.ups.upsglam.db;

import static org.assertj.core.api.Assertions.assertThat;

import ec.edu.ups.upsglam.jobs.JobRepository;
import ec.edu.ups.upsglam.profile.ProfileRepository;
import ec.edu.ups.upsglam.social.Cursor;
import ec.edu.ups.upsglam.social.PostRepository;
import ec.edu.ups.upsglam.social.PostRepository.*;
import ec.edu.ups.upsglam.support.Datos;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactoryOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.r2dbc.connection.R2dbcTransactionManager;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Consultas sociales contra el PostgreSQL REAL. Cada prueba corre en una transacción revertida; como `now()` es constante
 * dentro de una transacción, TODAS las filas de una prueba comparten `created_at`: es el caso límite en que solo el
 * desempate por id evita repetidos u omisiones al paginar.
 */
@EnabledIfEnvironmentVariable(named = "IT_DB", matches = "1")
class SocialDbTest {
    static DatabaseClient db;
    static TransactionalOperator tx;
    static JobRepository jobs;
    static PostRepository posts;
    static ProfileRepository perfiles;

    @BeforeAll
    static void conectar() {
        ConnectionFactoryOptions o = ConnectionFactoryOptions.parse(System.getenv().getOrDefault("DB_URL", "r2dbc:postgresql://supabase-db:5432/postgres")).mutate()
                .option(ConnectionFactoryOptions.USER, System.getenv().getOrDefault("DB_USER", "postgres"))
                .option(ConnectionFactoryOptions.PASSWORD, System.getenv("DB_PASSWORD")).build();
        var cf = ConnectionFactories.get(o);
        db = DatabaseClient.create(cf);
        tx = TransactionalOperator.create(new R2dbcTransactionManager(cf));
        jobs = new JobRepository(db);
        posts = new PostRepository(db);
        perfiles = new ProfileRepository(db);
    }

    static <T> StepVerifier.FirstStep<T> enTx(Supplier<Mono<T>> cuerpo) {
        return StepVerifier.create(tx.execute(st -> {
            st.setRollbackOnly();
            return cuerpo.get();
        }));
    }

    static Mono<UUID> usuario(String email) {
        UUID id = UUID.randomUUID();
        return db.sql("insert into auth.users (id, email) values (:id, :e)").bind("id", id).bind("e", email).fetch().rowsUpdated().thenReturn(id);
    }

    /** Procesamiento DONE + publicación. Devuelve el id de la publicación. */
    static Mono<UUID> publicacion(UUID u, String filtro, String caption) {
        UUID job = UUID.randomUUID(), post = UUID.randomUUID();
        return jobs.insert(job, u, filtro, "{}", "o", null).then(jobs.markDone(job, u + "/" + job + "/r.jpg", null))
                .then(posts.insertar(post, u, job, caption, u + "/" + post + ".jpg", 400, 300)).thenReturn(post);
    }

    static Mono<List<UUID>> publicaciones(UUID u, int n) {
        return Flux.range(0, n).concatMap(i -> publicacion(u, "media", "p" + i)).collectList();
    }

    // ------------------------------------------------------------------------------------------- feed
    @Test
    void paginarConMismoCreatedAtNoRepiteNiOmiteGraciasAlDesempatePorId() {
        enTx(() -> usuario("a@t.local").flatMap(u -> publicaciones(u, 7).flatMap(todos -> {
            List<UUID> vistos = new ArrayList<>();
            Mono<Void> paginas = Mono.empty();
            Cursor[] c = {null};
            for (int i = 0; i < 4; i++) {   // 7 publicaciones, de 2 en 2 -> 4 páginas (pagina por autor: el feed global trae datos ajenos)
                paginas = paginas.then(Mono.defer(() -> posts.deUsuario(u, u, c[0], 3).collectList().doOnNext(filas -> {
                    List<PostRow> visibles = filas.size() > 2 ? filas.subList(0, 2) : filas;
                    visibles.forEach(r -> vistos.add(r.id()));
                    if (!visibles.isEmpty()) c[0] = new Cursor(visibles.get(visibles.size() - 1).createdAt(), visibles.get(visibles.size() - 1).id());
                }).then()));
            }
            return paginas.thenReturn(List.of(todos, vistos));
        }))).assertNext(r -> {
            @SuppressWarnings("unchecked") List<UUID> todos = (List<UUID>) r.get(0);
            @SuppressWarnings("unchecked") List<UUID> vistos = (List<UUID>) r.get(1);
            assertThat(vistos).hasSize(7).doesNotHaveDuplicates().containsExactlyInAnyOrderElementsOf(todos);
            assertThat(vistos).isSortedAccordingTo(java.util.Comparator.comparing(UUID::toString).reversed());   // created_at igual -> id descendente (Postgres ordena uuid byte a byte; UUID.compareTo de Java usa longs con signo)
        }).verifyComplete();
    }

    @Test
    void elFeedGlobalEmpiezaPorLoMasRecienteYElCursorContinuaSinRepetir() {
        enTx(() -> usuario("a@t.local").flatMap(u -> publicaciones(u, 5).flatMap(todos -> posts.feed(u, null, 5).collectList().flatMap(p1 ->
                posts.feed(u, new Cursor(p1.get(2).createdAt(), p1.get(2).id()), 2).collectList().map(p2 -> List.of(todos, p1, p2)))))).assertNext(r -> {
            @SuppressWarnings("unchecked") List<UUID> propios = (List<UUID>) r.get(0);
            @SuppressWarnings("unchecked") List<PostRow> p1 = (List<PostRow>) r.get(1);
            @SuppressWarnings("unchecked") List<PostRow> p2 = (List<PostRow>) r.get(2);
            assertThat(p1).extracting(PostRow::id).containsExactlyInAnyOrderElementsOf(propios);   // lo recién publicado va primero
            assertThat(p2.get(0).id()).isEqualTo(p1.get(3).id());                                   // continúa exactamente tras el cursor
            assertThat(p2).extracting(PostRow::id).doesNotContainAnyElementsOf(p1.subList(0, 3).stream().map(PostRow::id).toList());
        }).verifyComplete();
    }

    @Test
    void elFeedMuestraDatosDelAutorContadoresYLikedByMeSegunQuienMira() {
        enTx(() -> Mono.zip(usuario("ana@t.local"), usuario("beto@t.local")).flatMap(t -> publicacion(t.getT1(), "ups", "hola").flatMap(p ->
                posts.darLike(p, t.getT2()).then(posts.insertarComentario(p, t.getT2(), "bonito")).then(posts.insertarComentario(p, t.getT1(), "gracias"))
                        .then(Mono.zip(posts.find(p, t.getT1()), posts.find(p, t.getT2())))))).assertNext(v -> {
            PostRow paraAna = v.getT1(), paraBeto = v.getT2();
            assertThat(paraAna.username()).isEqualTo("ana");
            assertThat(paraAna.filter()).isEqualTo("ups");   // copiado del procesamiento por el trigger
            assertThat(paraAna.likeCount()).isEqualTo(1);
            assertThat(paraAna.commentCount()).isEqualTo(2);
            assertThat(paraAna.likedByMe()).isFalse();
            assertThat(paraBeto.likedByMe()).isTrue();
            assertThat(paraAna.width()).isEqualTo(400);
            assertThat(paraAna.height()).isEqualTo(300);
        }).verifyComplete();
    }

    @Test
    void laCuadriculaDeUnPerfilSoloTraeSusPublicacionesYSeCuentan() {   // (el trigger completa usernames de menos de 3 caracteres: "a" -> "usera")
        enTx(() -> Mono.zip(usuario("a@t.local"), usuario("b@t.local")).flatMap(t -> publicaciones(t.getT1(), 3).then(publicaciones(t.getT2(), 2))
                .then(Mono.zip(posts.deUsuario(t.getT2(), t.getT1(), null, 10).collectList(), posts.contarDeUsuario(t.getT1()), posts.contarDeUsuario(t.getT2()))))).assertNext(v -> {
            assertThat(v.getT1()).hasSize(3).allSatisfy(r -> assertThat(r.username()).isEqualTo("usera"));
            assertThat(v.getT2()).isEqualTo(3);
            assertThat(v.getT3()).isEqualTo(2);
        }).verifyComplete();
    }

    // ------------------------------------------------------------------------------------------- restricciones de publicación
    @Test
    void unResultadoSePublicaUnaSolaVez() {
        enTx(() -> usuario("a@t.local").flatMap(u -> {
            UUID job = UUID.randomUUID();
            return jobs.insert(job, u, "media", "{}", "o", null).then(jobs.markDone(job, "r", null))
                    .then(posts.insertar(UUID.randomUUID(), u, job, "x", "p1", 1, 1)).then(posts.jobYaPublicado(job))
                    .flatMap(ya -> posts.insertar(UUID.randomUUID(), u, job, "y", "p2", 1, 1).thenReturn(ya));
        })).expectError(DuplicateKeyException.class).verify();
    }

    @Test
    void soloSePublicanProcesamientosDoneYDelMismoUsuario() {
        enTx(() -> usuario("a@t.local").flatMap(u -> {
            UUID job = UUID.randomUUID();
            return jobs.insert(job, u, "media", "{}", "o", null).then(posts.insertar(UUID.randomUUID(), u, job, "x", "p", 1, 1));   // PENDING
        })).expectError(DataIntegrityViolationException.class).verify();
        enTx(() -> Mono.zip(usuario("a@t.local"), usuario("b@t.local")).flatMap(t -> {
            UUID job = UUID.randomUUID();
            return jobs.insert(job, t.getT1(), "media", "{}", "o", null).then(jobs.markDone(job, "r", null))
                    .then(posts.insertar(UUID.randomUUID(), t.getT2(), job, "x", "p", 1, 1));   // el job es de OTRO usuario (FK compuesta)
        })).expectError(DataIntegrityViolationException.class).verify();
    }

    @Test
    void lasRestriccionesDeTextoYDimensionesSeAplican() {
        enTx(() -> usuario("a@t.local").flatMap(u -> {
            UUID job = UUID.randomUUID();
            return jobs.insert(job, u, "media", "{}", "o", null).then(jobs.markDone(job, "r", null)).then(posts.insertar(UUID.randomUUID(), u, job, "x".repeat(501), "p", 1, 1));
        })).expectError(DataIntegrityViolationException.class).verify();
        enTx(() -> usuario("a@t.local").flatMap(u -> publicacion(u, "media", "ok").flatMap(p -> posts.insertarComentario(p, u, "   ")))).expectError(DataIntegrityViolationException.class).verify();
        enTx(() -> usuario("a@t.local").flatMap(u -> {
            UUID job = UUID.randomUUID();
            return jobs.insert(job, u, "media", "{}", "o", null).then(jobs.markDone(job, "r", null)).then(posts.insertar(UUID.randomUUID(), u, job, "x", "p", 0, 10));
        })).expectError(DataIntegrityViolationException.class).verify();
    }

    @Test
    void soloElAutorActualizaOBorraYElBorradoCaeEnCascada() {
        enTx(() -> Mono.zip(usuario("a@t.local"), usuario("b@t.local")).flatMap(t -> publicacion(t.getT1(), "media", "x").flatMap(p ->
                posts.darLike(p, t.getT2()).then(posts.insertarComentario(p, t.getT2(), "hola"))
                        .then(Mono.zip(posts.actualizarCaption(p, t.getT2(), "hack"), posts.borrar(p, t.getT2())))
                        .flatMap(ajeno -> posts.actualizarCaption(p, t.getT1(), "nueva").flatMap(propio ->
                                posts.borrar(p, t.getT1()).flatMap(borrados -> db.sql("select (select count(*) from likes where post_id = :p) + (select count(*) from comments where post_id = :p) as n")
                                        .bind("p", p).map(r -> r.get("n", Long.class)).one().map(restantes -> List.of(ajeno.getT1(), ajeno.getT2(), propio, borrados, restantes)))))))).assertNext(v ->
                assertThat(v).containsExactly(0L, 0L, 1L, 1L, 0L)).verifyComplete();   // el ajeno no cambia nada; el dueño sí; likes/comentarios en cascada
    }

    // ------------------------------------------------------------------------------------------- likes
    @Test
    void darLikeEsIdempotenteYQuitarLikeTambien() {
        enTx(() -> Mono.zip(usuario("a@t.local"), usuario("b@t.local")).flatMap(t -> publicacion(t.getT1(), "media", "x").flatMap(p ->
                posts.darLike(p, t.getT2()).then(posts.darLike(p, t.getT2())).then(posts.contarLikes(p)).flatMap(dos ->
                        posts.darLike(p, t.getT1()).then(posts.contarLikes(p)).flatMap(tres ->
                                posts.quitarLike(p, t.getT2()).then(posts.quitarLike(p, t.getT2())).then(posts.contarLikes(p)).map(fin -> List.of(dos, tres, fin))))))).assertNext(v ->
                assertThat(v).containsExactly(1L, 2L, 1L)).verifyComplete();
    }

    @Test
    void likesYComentariosConMismoInstanteSePaginanSinRepetirNiOmitir() {
        enTx(() -> usuario("a@t.local").flatMap(autor -> publicacion(autor, "media", "x").flatMap(p -> Flux.range(0, 5).concatMap(i -> usuario("f" + i + "@t.local")
                .flatMap(f -> posts.darLike(p, f).then(posts.insertarComentario(p, f, "c" + i)))).then(Mono.defer(() ->
                posts.likers(p, null, 3).collectList().flatMap(l1 -> posts.likers(p, new Cursor(l1.get(1).likedAt(), l1.get(1).userId()), 3).collectList().flatMap(l2 ->
                        posts.comentarios(p, null, 3).collectList().flatMap(c1 -> posts.comentarios(p, new Cursor(c1.get(1).createdAt(), c1.get(1).id()), 3).collectList().map(c2 -> {
                            List<UUID> lk = new ArrayList<>(l1.subList(0, 2).stream().map(LikerRow::userId).toList());
                            lk.addAll(l2.stream().map(LikerRow::userId).toList());
                            List<UUID> cm = new ArrayList<>(c1.subList(0, 2).stream().map(ComentarioRow::id).toList());
                            cm.addAll(c2.stream().map(ComentarioRow::id).toList());
                            return List.of(lk, cm);
                        }))))))))).assertNext(v -> {
            @SuppressWarnings("unchecked") List<UUID> likes = (List<UUID>) ((List<?>) v).get(0);
            @SuppressWarnings("unchecked") List<UUID> comentarios = (List<UUID>) ((List<?>) v).get(1);
            assertThat(likes).hasSize(5).doesNotHaveDuplicates();         // 2 + 3 = las 5, sin repetir
            assertThat(comentarios).hasSize(5).doesNotHaveDuplicates();
            assertThat(comentarios).isSortedAccordingTo(java.util.Comparator.comparing(UUID::toString));   // mismo instante -> id ascendente (orden estable)
        }).verifyComplete();
    }

    @Test
    void comentarioConAutorYDuenoDeLaPublicacion() {
        enTx(() -> Mono.zip(usuario("ana@t.local"), usuario("beto@t.local")).flatMap(t -> publicacion(t.getT1(), "media", "x").flatMap(p ->
                posts.insertarComentario(p, t.getT2(), "hola").flatMap(posts::comentario).flatMap(c -> posts.borrarComentario(c.id()).map(n -> List.of(c, n)))))).assertNext(v -> {
            ComentarioRow c = (ComentarioRow) v.get(0);
            assertThat(c.username()).isEqualTo("beto");
            assertThat(c.postOwner()).isNotEqualTo(c.userId());
            assertThat(v.get(1)).isEqualTo(1L);
        }).verifyComplete();
    }

    @Test
    void existeDistingueLasInexistentes() {
        enTx(() -> usuario("a@t.local").flatMap(u -> publicacion(u, "media", "x").flatMap(p -> Mono.zip(posts.existe(p), posts.existe(UUID.randomUUID()))))).assertNext(v -> {
            assertThat(v.getT1()).isTrue();
            assertThat(v.getT2()).isFalse();
        }).verifyComplete();
    }

    // ------------------------------------------------------------------------------------------- perfiles
    @Test
    void busquedaPorPrefijoEscapaLosComodinesYPonePrimeroLaCoincidenciaExacta() {
        String px = "w" + UUID.randomUUID().toString().substring(0, 6);   // prefijo único: la base real tiene otros usuarios
        enTx(() -> Mono.zip(usuario(px + "_ab@t.local"), usuario(px + "xab@t.local"), usuario(px + "@t.local")).flatMap(t ->
                perfiles.update(t.getT2(), "Visible " + px, null).then(Mono.zip(
                        perfiles.buscar(px + "\\_", px + "_", 10).map(UsuarioRow::username).collectList(),      // '_' literal: no es comodín
                        perfiles.buscar(px, px, 10).map(UsuarioRow::username).collectList(),                    // prefijo; el exacto primero
                        perfiles.buscar(px + "\\%", px + "%", 10).collectList(),                              // '%' literal: nada
                        perfiles.buscar("visible " + px, "visible " + px, 10).map(UsuarioRow::username).collectList()))))  // por nombre visible
                .assertNext(v -> {
                    assertThat(v.getT1()).containsExactly(px + "_ab");
                    assertThat(v.getT2()).hasSize(3).first().isEqualTo(px);
                    assertThat(v.getT3()).isEmpty();
                    assertThat(v.getT4()).containsExactly(px + "xab");
                }).verifyComplete();
    }

    @Test
    void buscarPorUsernameYFijarAvatar() {
        enTx(() -> usuario("pepe@t.local").flatMap(u -> perfiles.fijarAvatar(u, "u/avatar.png").then(perfiles.findByUsername("pepe")).flatMap(p1 ->
                perfiles.fijarAvatar(u, null).then(perfiles.find(u)).flatMap(p2 -> perfiles.findByUsername("NOEXISTE").map(x -> "hay").defaultIfEmpty("nadie").map(n -> List.of(p1.avatarPath(), String.valueOf(p2.avatarPath()), n))))))
                .assertNext(v -> assertThat(v).containsExactly("u/avatar.png", "null", "nadie")).verifyComplete();
    }

    // ------------------------------------------------------------------------------------------- remix
    /** Publica un remix: el procesamiento nace con source_post_id y, al publicar, la publicación hereda parent_post_id. */
    static Mono<UUID> remix(UUID u, UUID padre) {
        UUID job = UUID.randomUUID(), post = UUID.randomUUID();
        return jobs.insert(job, u, "sobel", "{}", "o", null).then(jobs.setSourcePost(job, padre)).then(jobs.markDone(job, u + "/" + job + "/r.jpg", null))
                .then(posts.insertar(post, u, job, "remix", u + "/" + post + ".jpg", 400, 300)).thenReturn(post);
    }

    @Test
    void elRemixHeredaElOrigenYSeCuentaEnLaOriginal() {
        enTx(() -> Mono.zip(usuario("ana@t.local"), usuario("beto@t.local")).flatMap(t -> publicacion(t.getT1(), "ups", "original").flatMap(raiz ->
                remix(t.getT2(), raiz).flatMap(hijo -> remix(t.getT1(), hijo).flatMap(nieto ->
                        posts.find(raiz, t.getT2()).zipWith(posts.find(hijo, t.getT2())).zipWith(posts.find(nieto, t.getT2()))
                                .map(x -> List.of(x.getT1().getT1(), x.getT1().getT2(), x.getT2())))))))
                .assertNext(f -> {
                    PostRow raiz = f.get(0), hijo = f.get(1), nieto = f.get(2);
                    assertThat(raiz.parentId()).isNull();
                    assertThat(raiz.remixCount()).isEqualTo(1);
                    assertThat(hijo.parentId()).isEqualTo(raiz.id());
                    assertThat(hijo.parentUserId()).isEqualTo(raiz.userId());
                    assertThat(hijo.parentUsername()).isEqualTo(raiz.username());
                    assertThat(nieto.parentId()).isEqualTo(hijo.id());
                    assertThat(hijo.remixCount()).isEqualTo(1);
                    assertThat(nieto.remixCount()).isZero();
                }).verifyComplete();
    }

    @Test
    void laCadenaDevuelveLosAscendientesDeLaRaizALaPublicacionYRemixesPagina() {
        enTx(() -> Mono.zip(usuario("ana@t.local"), usuario("beto@t.local")).flatMap(t -> publicacion(t.getT1(), "ups", "original").flatMap(raiz ->
                remix(t.getT2(), raiz).flatMap(hijo -> remix(t.getT1(), hijo).flatMap(nieto -> remix(t.getT2(), raiz).flatMap(hermano ->
                        posts.cadena(t.getT2(), nieto).map(PostRow::id).collectList().zipWith(posts.cadena(t.getT2(), raiz).map(PostRow::id).collectList())
                                .zipWith(posts.remixes(t.getT2(), raiz, null, 10).map(PostRow::id).collectList())
                                .map(x -> List.of(List.of(raiz, hijo, nieto, hermano), x.getT1().getT1(), x.getT1().getT2(), x.getT2()))))))))
                .assertNext(r -> {
                    List<UUID> ids = r.get(0);
                    assertThat(r.get(1)).containsExactly(ids.get(0), ids.get(1), ids.get(2));   // raíz -> remix -> remix del remix
                    assertThat(r.get(2)).containsExactly(ids.get(0));                            // la raíz no tiene ascendientes
                    assertThat(r.get(3)).containsExactlyInAnyOrder(ids.get(1), ids.get(3));      // solo los remixes DIRECTOS de la raíz
                }).verifyComplete();
    }

    @Test
    void alBorrarLaOriginalElRemixQuedaComoPublicacionPropia() {
        enTx(() -> Mono.zip(usuario("ana@t.local"), usuario("beto@t.local")).flatMap(t -> publicacion(t.getT1(), "ups", "original").flatMap(raiz ->
                remix(t.getT2(), raiz).flatMap(hijo -> posts.borrar(raiz, t.getT1()).then(posts.find(hijo, t.getT2()))))))
                .assertNext(h -> {
                    assertThat(h.parentId()).isNull();
                    assertThat(h.parentUsername()).isNull();
                }).verifyComplete();
    }

    @Test
    void noSePuedeRemixearUnaPublicacionInexistente() {
        enTx(() -> usuario("ana@t.local").flatMap(u -> {
            UUID job = UUID.randomUUID();
            return jobs.insert(job, u, "sobel", "{}", "o", null).then(jobs.setSourcePost(job, UUID.randomUUID()));
        })).expectError(DataIntegrityViolationException.class).verify();
    }

    @Test
    void postImagePathDevuelveLaRutaOVacio() {
        enTx(() -> usuario("ana@t.local").flatMap(u -> publicacion(u, "ups", "x").flatMap(p -> jobs.postImagePath(p).zipWith(jobs.postImagePath(UUID.randomUUID()).defaultIfEmpty("nada"))
                .map(x -> List.of(x.getT1(), x.getT2(), u + "/" + p + ".jpg")))))
                .assertNext(v -> {
                    assertThat(v.get(0)).isEqualTo(v.get(2));
                    assertThat(v.get(1)).isEqualTo("nada");
                }).verifyComplete();
    }
}
