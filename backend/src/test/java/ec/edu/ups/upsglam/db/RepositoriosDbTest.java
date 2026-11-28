package ec.edu.ups.upsglam.db;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.upsglam.filters.FilterRepository;
import ec.edu.ups.upsglam.jobs.JobRepository;
import ec.edu.ups.upsglam.jobs.JobRepository.JobRow;
import ec.edu.ups.upsglam.profile.ProfileRepository;
import ec.edu.ups.upsglam.support.Datos;
import io.r2dbc.spi.ConnectionFactories;
import io.r2dbc.spi.ConnectionFactory;
import io.r2dbc.spi.ConnectionFactoryOptions;
import java.time.Duration;
import java.time.OffsetDateTime;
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
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/**
 * Repositorios contra el PostgreSQL REAL de Supabase (mismas migraciones que producción): restricciones, FKs, trigger de
 * perfiles y consultas. Cada prueba corre en una transacción que se revierte, así que no deja datos.
 * Se ejecutan con IT_DB=1 y las variables DB_URL / DB_USER / DB_PASSWORD (ver README).
 */
@EnabledIfEnvironmentVariable(named = "IT_DB", matches = "1")
class RepositoriosDbTest {
    static DatabaseClient db;
    static TransactionalOperator tx;
    static JobRepository jobs;
    static ProfileRepository perfiles;
    static FilterRepository filtros;

    @BeforeAll
    static void conectar() {
        ConnectionFactoryOptions o = ConnectionFactoryOptions.parse(System.getenv().getOrDefault("DB_URL", "r2dbc:postgresql://supabase-db:5432/postgres")).mutate()
                .option(ConnectionFactoryOptions.USER, System.getenv().getOrDefault("DB_USER", "postgres"))
                .option(ConnectionFactoryOptions.PASSWORD, System.getenv("DB_PASSWORD")).build();
        ConnectionFactory cf = ConnectionFactories.get(o);
        db = DatabaseClient.create(cf);
        tx = TransactionalOperator.create(new R2dbcTransactionManager(cf));
        jobs = new JobRepository(db);
        perfiles = new ProfileRepository(db);
        filtros = new FilterRepository(db, Datos.JSON);
    }

    /** Ejecuta el cuerpo en una transacción y la revierte siempre. */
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

    static Mono<UUID> trabajo(UUID u, String filtro) {
        UUID id = UUID.randomUUID();
        return jobs.insert(id, u, filtro, "{\"mask\":9}", u + "/" + id + "/original.jpg", null).thenReturn(id);
    }

    // ------------------------------------------------------------------------------- perfiles (trigger de la migración 004)
    @Test
    void elTriggerCreaElPerfilConUsernameDerivadoDelCorreo() {
        enTx(() -> usuario("Ana.Perez+x@test.local").flatMap(perfiles::find)).assertNext(p -> {
            assertThat(p.username()).isEqualTo("ana.perezx");   // minúsculas y solo [a-z0-9_.]
            assertThat(p.displayName()).isNull();
            assertThat(p.createdAt()).isNotNull();
        }).verifyComplete();
    }

    @Test
    void dosCorreosConLaMismaParteLocalObtienenUsernamesDistintos() {
        enTx(() -> Mono.zip(usuario("mismo@uno.local").flatMap(perfiles::find), usuario("mismo@dos.local").flatMap(perfiles::find)))
                .assertNext(t -> {
                    assertThat(t.getT1().username()).isEqualTo("mismo");
                    assertThat(t.getT2().username()).startsWith("mismo").isNotEqualTo("mismo");
                }).verifyComplete();
    }

    @Test
    void actualizarPerfilConservaLosCamposNoEnviados() {
        enTx(() -> usuario("edit@test.local").flatMap(id -> perfiles.update(id, "Nombre", null).then(perfiles.update(id, null, "mi bio")).then(perfiles.find(id))))
                .assertNext(p -> {
                    assertThat(p.displayName()).isEqualTo("Nombre");   // el segundo update (null) no lo borró
                    assertThat(p.bio()).isEqualTo("mi bio");
                }).verifyComplete();
    }

    @Test
    void perfilInexistenteNoDevuelveNada() {
        enTx(() -> perfiles.find(UUID.randomUUID())).verifyComplete();
    }

    // ------------------------------------------------------------------------------- catálogo
    @Test
    void catalogoConLosSeisFiltrosEnOrdenYSinLosDeshabilitados() {
        enTx(() -> filtros.habilitados().collectList()).assertNext(l -> {
            assertThat(l).extracting(FilterRepository.Filtro::code).containsExactly("media", "nitidez", "laplaciano", "sobel", "sepia", "ups");
            assertThat(l.get(0).params().path("mask").path("values")).hasSize(3);
            assertThat(l.get(5).kind()).isEqualTo("composition");
        }).verifyComplete();
        enTx(() -> db.sql("update filters set enabled = false where code = 'sobel'").fetch().rowsUpdated().then(filtros.habilitados().collectList())).assertNext(l -> assertThat(l).hasSize(5)).verifyComplete();
    }

    @Test
    void filterEnabledDistingueExistentesDeshabilitadosYDesconocidos() {
        enTx(() -> Mono.zip(jobs.filterEnabled("media"), jobs.filterEnabled("blur9000"),
                db.sql("update filters set enabled = false where code = 'ups'").fetch().rowsUpdated().then(jobs.filterEnabled("ups"))))
                .assertNext(t -> {
                    assertThat(t.getT1()).isTrue();
                    assertThat(t.getT2()).isFalse();
                    assertThat(t.getT3()).isFalse();
                }).verifyComplete();
    }

    // ------------------------------------------------------------------------------- trabajos
    @Test
    void insertarYLeerConservaParametrosJsonbYAislaPorUsuario() {
        enTx(() -> Mono.zip(usuario("a@t.local"), usuario("b@t.local")).flatMap(t -> trabajo(t.getT1(), "media").flatMap(id ->
                Mono.zip(jobs.findOne(id, t.getT1()), jobs.findOne(id, t.getT2()).map(r -> "visible").defaultIfEmpty("oculto"))))).assertNext(t -> {
            JobRow r = t.getT1();
            assertThat(r.status()).isEqualTo("PENDING");
            assertThat(Datos.json(r.params()).path("mask").asInt()).isEqualTo(9);
            assertThat(r.filter()).isEqualTo("media");
            assertThat(r.launched()).isNull();   // aún sin métricas
            assertThat(t.getT2()).isEqualTo("oculto");   // otro usuario no lo ve
        }).verifyComplete();
    }

    @Test
    void laMismaIdempotencyKeyEnElMismoUsuarioViolaLaUnicidad() {
        enTx(() -> usuario("a@t.local").flatMap(u -> jobs.insert(UUID.randomUUID(), u, "media", "{}", "o1", "clave-12345678")
                .then(jobs.insert(UUID.randomUUID(), u, "media", "{}", "o2", "clave-12345678"))))
                .expectError(DuplicateKeyException.class).verify();   // el servicio lo traduce en "devolver el trabajo existente"
    }

    @Test
    void laIdempotencyKeyDeOtroUsuarioEsIndependienteYSeBuscaPorUsuario() {
        enTx(() -> Mono.zip(usuario("a@t.local"), usuario("b@t.local")).flatMap(t -> {
            UUID a = UUID.randomUUID(), b = UUID.randomUUID();
            return jobs.insert(a, t.getT1(), "media", "{}", "o1", "clave-12345678")
                    .then(jobs.insert(b, t.getT2(), "media", "{}", "o2", "clave-12345678"))
                    .then(Mono.zip(jobs.findByIdempotencyKey(t.getT1(), "clave-12345678"), jobs.findByIdempotencyKey(t.getT2(), "clave-12345678"),
                            jobs.findByIdempotencyKey(t.getT1(), "otra-clave-9999").map(r -> "hay").defaultIfEmpty("no hay")).map(r ->
                            (r.getT1().id().equals(a) ? "a" : "?") + (r.getT2().id().equals(b) ? "b" : "?") + ":" + r.getT3()));
        })).expectNext("ab:no hay").verifyComplete();
    }

    @Test
    void lasRestriccionesDeIntegridadSeAplican() {
        enTx(() -> usuario("c@t.local").flatMap(u -> jobs.insert(UUID.randomUUID(), UUID.randomUUID(), "media", "{}", "o", null)    // usuario inexistente
                .then(Mono.just("ok")).onErrorReturn(DataIntegrityViolationException.class, "fk_usuario"))).expectNext("fk_usuario").verifyComplete();
        enTx(() -> usuario("c@t.local").flatMap(u -> jobs.insert(UUID.randomUUID(), u, "no_existe", "{}", "o", null)                  // filtro inexistente
                .then(Mono.just("ok")).onErrorReturn(DataIntegrityViolationException.class, "fk_filtro"))).expectNext("fk_filtro").verifyComplete();
        enTx(() -> usuario("c@t.local").flatMap(u -> trabajo(u, "media").flatMap(id -> jobs.markDone(id, null, null)                  // DONE sin resultado
                .then(Mono.just("ok")).onErrorReturn(DataIntegrityViolationException.class, "done_sin_resultado")))).expectNext("done_sin_resultado").verifyComplete();
        enTx(() -> usuario("c@t.local").flatMap(u -> trabajo(u, "media").flatMap(id -> jobs.markError(id, "FAILED", "x", null)         // FAILED sin mensaje
                .then(Mono.just("ok")).onErrorReturn(DataIntegrityViolationException.class, "failed_sin_mensaje")))).expectNext("failed_sin_mensaje").verifyComplete();
    }

    @Test
    void markDoneConInicioAnteriorALaCreacionLoAjustaSinRomperLaRestriccion() {
        enTx(() -> usuario("d2@t.local").flatMap(u -> trabajo(u, "media").flatMap(id ->
                jobs.markDone(id, u + "/" + id + "/result.jpg", OffsetDateTime.parse("2020-01-01T00:00:00Z")).then(jobs.findOne(id, u)))))
                .assertNext(r -> assertThat(r.startedAt()).isEqualTo(r.createdAt())).verifyComplete();   // desfase de reloj: se ajusta a created_at
    }

    @Test
    void markDoneGuardaResultadoYTiempos() {
        OffsetDateTime inicio = OffsetDateTime.now().plusSeconds(1).truncatedTo(java.time.temporal.ChronoUnit.MICROS);   // Postgres guarda microsegundos
        enTx(() -> usuario("d@t.local").flatMap(u -> trabajo(u, "media").flatMap(id -> jobs.markDone(id, u + "/" + id + "/result.jpg", inicio).then(jobs.findOne(id, u)))))
                .assertNext(r -> {
                    assertThat(r.status()).isEqualTo("DONE");
                    assertThat(r.resultPath()).endsWith("/result.jpg");
                    assertThat(r.startedAt().toInstant()).isEqualTo(inicio.toInstant());
                    assertThat(r.finishedAt()).isNotNull();
                    assertThat(r.errorCode()).isNull();
                }).verifyComplete();
    }

    @Test
    void markErrorDistingueRejectedDeFailed() {
        enTx(() -> usuario("e@t.local").flatMap(u -> Mono.zip(
                trabajo(u, "media").flatMap(id -> jobs.markError(id, "REJECTED", "cola_llena", "llena").then(jobs.findOne(id, u))),
                trabajo(u, "media").flatMap(id -> jobs.markError(id, "FAILED", "timeout", "tardó").then(jobs.findOne(id, u))))))
                .assertNext(t -> {
                    assertThat(t.getT1().status()).isEqualTo("REJECTED");
                    assertThat(t.getT1().errorCode()).isEqualTo("cola_llena");
                    assertThat(t.getT2().status()).isEqualTo("FAILED");
                    assertThat(t.getT2().finishedAt()).isNotNull();
                }).verifyComplete();
    }

    @Test
    void markRunningSoloAvanzaDesdePending() {
        enTx(() -> usuario("f@t.local").flatMap(u -> trabajo(u, "media").flatMap(id -> jobs.markRunning(id).then(jobs.findOne(id, u)).flatMap(r1 ->
                jobs.markError(id, "FAILED", "x", "y").then(jobs.markRunning(id)).then(jobs.findOne(id, u)).map(r2 -> r1.status() + ">" + r2.status())))))
                .expectNext("RUNNING>FAILED").verifyComplete();   // un FAILED no vuelve a RUNNING
    }

    // ------------------------------------------------------------------------------- métricas
    @Test
    void metricasDeUnProcesamientoExitosoSeUnenAlTrabajo() {
        JsonNode m = Datos.json(Datos.METRICAS_OK);
        enTx(() -> usuario("g@t.local").flatMap(u -> trabajo(u, "ups").flatMap(id -> jobs.insertMetrics(id, u, "ups", "DONE", m, null, null).then(jobs.findOne(id, u)))))
                .assertNext(r -> {
                    assertThat(r.launched()).isTrue();
                    assertThat(r.width()).isEqualTo(1200);
                    assertThat(r.height()).isEqualTo(800);
                    assertThat(r.blockX()).isEqualTo(256);
                    assertThat(r.gridX()).isEqualTo(3750);
                    assertThat(r.totalThreads()).isEqualTo(960000L);
                    assertThat(r.totalThreads()).isEqualTo((long) r.gridX() * r.gridY() * r.blockX() * r.blockY());
                    assertThat(r.kernelMs()).isEqualTo(0.1055);
                    assertThat(r.kernels()).isEqualTo("rgb_a_planos,upsGPU,planos_a_rgb");
                    assertThat(r.gpuName()).isEqualTo("RTX 3060");
                }).verifyComplete();
    }

    @Test
    void sinLanzamientoLosCamposDeLanzamientoQuedanNull() {
        enTx(() -> usuario("h@t.local").flatMap(u -> trabajo(u, "media").flatMap(id -> jobs.insertMetrics(id, u, "media", "FAILED", Datos.json(Datos.METRICAS_NO_LANZADO), null, null)
                .then(jobs.findOne(id, u))))).assertNext(r -> {
            assertThat(r.launched()).isFalse();
            assertThat(r.width()).isEqualTo(1200);   // dimensiones conocidas
            assertThat(r.blockX()).isNull();
            assertThat(r.gridX()).isNull();
            assertThat(r.totalThreads()).isNull();
            assertThat(r.kernelMs()).isNull();       // no se inventan valores
        }).verifyComplete();
        enTx(() -> usuario("h@t.local").flatMap(u -> trabajo(u, "media").flatMap(id -> jobs.insertMetrics(id, u, "media", "REJECTED", null, null, null).then(jobs.findOne(id, u)))))
                .assertNext(r -> {
                    assertThat(r.launched()).isFalse();
                    assertThat(r.width()).isNull();
                }).verifyComplete();
    }

    @Test
    void metricasIncoherentesLasRechazaLaBase() {
        JsonNode mala = Datos.json(Datos.METRICAS_OK.replace("\"total_threads\":960000", "\"total_threads\":999"));
        enTx(() -> usuario("i@t.local").flatMap(u -> trabajo(u, "ups").flatMap(id -> jobs.insertMetrics(id, u, "ups", "DONE", mala, null, null)
                .then(Mono.just("aceptada")).onErrorReturn(DataIntegrityViolationException.class, "rechazada")))).expectNext("rechazada").verifyComplete();
    }

    @Test
    void insertarMetricasDosVecesNoDuplicaNiFalla() {
        JsonNode m = Datos.json(Datos.METRICAS_OK);
        enTx(() -> usuario("j@t.local").flatMap(u -> trabajo(u, "ups").flatMap(id -> jobs.insertMetrics(id, u, "ups", "DONE", m, null, null)
                .then(jobs.insertMetrics(id, u, "ups", "DONE", m, null, null))
                .then(db.sql("select count(*) as n from gpu_metrics where job_id = :j").bind("j", id).map(r -> r.get("n", Long.class)).one())))).expectNext(1L).verifyComplete();
    }

    // ------------------------------------------------------------------------------- historial
    @Test
    void historialOrdenadoPaginadoYAisladoPorUsuario() {
        enTx(() -> Mono.zip(usuario("k@t.local"), usuario("l@t.local")).flatMap(t -> {
            UUID u = t.getT1();
            Mono<Void> cargar = Mono.empty();
            for (int i = 0; i < 5; i++) {
                int n = i;
                UUID id = UUID.randomUUID();
                cargar = cargar.then(jobs.insert(id, u, "media", "{}", "o" + n, null))
                        .then(db.sql("update processing_jobs set created_at = :c where id = :id").bind("c", OffsetDateTime.parse("2026-11-28T20:00:00Z").plusMinutes(n)).bind("id", id).fetch().rowsUpdated().then());
            }
            return cargar.then(trabajo(t.getT2(), "sepia")).then(Mono.defer(() -> jobs.list(u, null, 3).collectList().flatMap(p1 ->
                    jobs.list(u, p1.get(2).createdAt(), 3).collectList().flatMap(p2 -> jobs.list(t.getT2(), null, 10).collectList().map(deB ->
                            List.of(p1.stream().map(JobRow::originalPath).toList(), p2.stream().map(JobRow::originalPath).toList(), deB.size()))))));
        })).assertNext(r -> {
            assertThat(r.get(0)).isEqualTo(List.of("o4", "o3", "o2"));   // más reciente primero
            assertThat(r.get(1)).isEqualTo(List.of("o1", "o0"));         // la siguiente página no repite ni se salta
            assertThat(r.get(2)).isEqualTo(1);                           // B solo ve lo suyo
        }).verifyComplete();
    }

    // ------------------------------------------------------------------------------- huérfanos
    @Test
    void elBarridoSoloMarcaLosPendientesViejos() {
        enTx(() -> usuario("m@t.local").flatMap(u -> Mono.zip(trabajo(u, "media"), trabajo(u, "media"), trabajo(u, "media")).flatMap(t ->
                db.sql("update processing_jobs set created_at = now() - interval '10 minutes' where id = :id").bind("id", t.getT1()).fetch().rowsUpdated()
                        .then(jobs.markDone(t.getT3(), u + "/x/result.jpg", null))
                        .then(db.sql("update processing_jobs set created_at = now() - interval '10 minutes' where id = :id").bind("id", t.getT3()).fetch().rowsUpdated())
                        .then(jobs.failStale(Duration.ofMinutes(3)))
                        .flatMap(n -> Mono.zip(jobs.findOne(t.getT1(), u), jobs.findOne(t.getT2(), u), jobs.findOne(t.getT3(), u)).map(r ->
                                n + ":" + r.getT1().status() + ":" + r.getT1().errorCode() + ":" + r.getT2().status() + ":" + r.getT3().status())))))
                .expectNext("1:FAILED:interrumpido:PENDING:DONE").verifyComplete();   // viejo -> FAILED; reciente y DONE intactos
    }
}
