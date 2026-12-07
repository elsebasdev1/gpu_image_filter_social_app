package ec.edu.ups.upsglam.jobs;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.gpu.GpuClient;
import ec.edu.ups.upsglam.gpu.GpuClient.GpuJob;
import ec.edu.ups.upsglam.jobs.JobRepository.JobRow;
import ec.edu.ups.upsglam.supabase.StorageClient;
import ec.edu.ups.upsglam.support.Datos;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.util.unit.DataSize;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;

/** Orquestación de una solicitud con repositorio, GPU y Storage simulados (cada colaborador se verifica por separado). */
class JobServiceTest {
    static final UUID USER = UUID.fromString("22222222-2222-4222-8222-222222222222");
    static final byte[] JPEG = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3};

    JobRepository repo = mock(JobRepository.class);
    GpuClient gpu = mock(GpuClient.class);
    StorageClient storage = mock(StorageClient.class);
    TransactionalOperator tx = mock(TransactionalOperator.class);
    JobService service;

    @BeforeEach
    void preparar() {
        service = crear(Duration.ofSeconds(180));
        when(tx.transactional(any(Mono.class))).thenAnswer(i -> i.getArgument(0));
        when(repo.filterEnabled(anyString())).thenReturn(Mono.just(true));
        when(repo.findByIdempotencyKey(any(), any())).thenReturn(Mono.empty());
        when(repo.insert(any(), any(), any(), any(), any(), any())).thenReturn(Mono.empty());
        when(repo.markError(any(), any(), any(), any())).thenReturn(Mono.empty());
        when(repo.markDone(any(), any(), any())).thenReturn(Mono.empty());
        when(repo.insertMetrics(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.empty());
        when(storage.upload(any(), any(), any(), any())).thenReturn(Mono.empty());
        when(gpu.delete(any(), any())).thenReturn(Mono.empty());
        when(storage.signMany(any(), any(), anyLong())).thenReturn(Mono.just(Map.of()));
        when(repo.findOne(any(), any())).thenAnswer(i -> Mono.just(fila((UUID) i.getArgument(0), "PENDING")));
    }

    JobService crear(Duration timeout) {
        return new JobService(repo, gpu, storage, tx, Datos.JSON, Datos.props(timeout, DataSize.ofMegabytes(16), "http://s", "http://g"), new PipelineTracker());
    }

    static JobRow fila(UUID id, String estado) {
        return new JobRow(id, USER, "media", "{\"mask\":3}", estado, USER + "/" + id + "/original.jpg",
                "DONE".equals(estado) ? USER + "/" + id + "/result.jpg" : null, null, null, OffsetDateTime.parse("2026-11-28T20:00:00Z"),
                null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    static GpuJob gpuJob(String estado, String metricas, String error) {
        return new GpuJob(estado, "2026-11-28T20:00:00.100+00:00", error == null ? Datos.json("null") : Datos.json(error), Datos.json(metricas));
    }

    static ApiException api(HttpStatus st, String code) {
        return ApiException.of(st, code, "mensaje " + code);
    }

    // ------------------------------------------------------------------------------- validaciones previas
    @Test
    void entradasInvalidasNoTocanLaBaseNiLaGpu() {
        StepVerifier.create(service.enviar(USER, new byte[0], "media", null, null)).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("archivo_invalido")).verify();
        StepVerifier.create(service.enviar(USER, "texto".getBytes(), "media", null, null)).expectErrorSatisfies(e -> {
            assertThat(((ApiException) e).status().value()).isEqualTo(415);
            assertThat(((ApiException) e).code()).isEqualTo("formato_no_soportado");
        }).verify();
        StepVerifier.create(service.enviar(USER, JPEG, "media", "[1,2]", null)).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("parametros_invalidos")).verify();
        StepVerifier.create(service.enviar(USER, JPEG, "media", "{no json", null)).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("parametros_invalidos")).verify();
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, "corta")).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("idempotency_key_invalida")).verify();
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, "x".repeat(81))).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("idempotency_key_invalida")).verify();
        verifyNoInteractions(gpu);
        verify(repo, never()).insert(any(), any(), any(), any(), any(), any());
    }

    @Test
    void filtroDesconocidoSeRechazaAntesDeCrearElTrabajo() {
        when(repo.filterEnabled("blur9000")).thenReturn(Mono.just(false));
        StepVerifier.create(service.enviar(USER, JPEG, "blur9000", null, null)).expectErrorSatisfies(e -> {
            assertThat(((ApiException) e).status().value()).isEqualTo(422);
            assertThat(((ApiException) e).code()).isEqualTo("filtro_desconocido");
        }).verify();
        verify(repo, never()).insert(any(), any(), any(), any(), any(), any());
        verifyNoInteractions(gpu);
    }

    // ------------------------------------------------------------------------------- idempotencia
    @Test
    void mismaIdempotencyKeyDevuelveElMismoTrabajoSinReprocesar() {
        UUID existente = UUID.randomUUID();
        when(repo.findByIdempotencyKey(USER, "clave-unica-1")).thenReturn(Mono.just(fila(existente, "DONE")));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, "clave-unica-1")).assertNext(e -> {
            assertThat(e.repetido()).isTrue();
            assertThat(e.job().id()).isEqualTo(existente);
        }).verifyComplete();
        verifyNoInteractions(gpu);
        verify(repo, never()).insert(any(), any(), any(), any(), any(), any());
    }

    @Test
    void carreraEntreDosEnviosIgualesSeResuelveConElUnico() {
        UUID ganador = UUID.randomUUID();
        when(repo.findByIdempotencyKey(USER, "clave-unica-2")).thenReturn(Mono.empty(), Mono.just(fila(ganador, "PENDING")));
        when(repo.insert(any(), any(), any(), any(), any(), any())).thenReturn(Mono.error(new DuplicateKeyException("uq")));
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, "clave-unica-2")).assertNext(e -> {
            assertThat(e.repetido()).isTrue();
            assertThat(e.job().id()).isEqualTo(ganador);
        }).verifyComplete();
    }

    // ------------------------------------------------------------------------------- aceptación y flujo completo
    @Test
    void flujoFelizAceptaConRutasPorUsuarioYCompletaElPipeline() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        when(gpu.status(any(), any(), any())).thenReturn(Mono.just(gpuJob("DONE", Datos.METRICAS_OK, null)));
        when(gpu.result(any(), any())).thenReturn(Mono.just(new byte[]{9, 9}));

        StepVerifier.create(service.enviar(USER, JPEG, "ups", "{\"intensity\":0.5}", "clave-feliz-1")).assertNext(e -> {
            assertThat(e.repetido()).isFalse();
            assertThat(e.job().status()).isEqualTo("PENDING");
        }).verifyComplete();

        ArgumentCaptor<UUID> id = ArgumentCaptor.forClass(UUID.class);
        ArgumentCaptor<String> original = ArgumentCaptor.forClass(String.class);
        verify(repo).insert(id.capture(), eq(USER), eq("ups"), eq("{\"intensity\":0.5}"), original.capture(), eq("clave-feliz-1"));
        assertThat(original.getValue()).isEqualTo(USER + "/" + id.getValue() + "/original.jpg");   // aislado por usuario y job
        verify(gpu).submit(eq(id.getValue()), eq(USER), eq(JPEG), eq("original.jpg"), eq("image/jpeg"), eq("ups"), eq("{\"intensity\":0.5}"));
        // pipeline: original -> resultado -> métricas + DONE (en transacción) -> limpiar la GPU
        verify(storage, timeout(2000)).upload(StorageClient.ORIGINALS, original.getValue(), JPEG, "image/jpeg");
        verify(storage, timeout(2000)).upload(StorageClient.RESULTS, USER + "/" + id.getValue() + "/result.jpg", new byte[]{9, 9}, "image/jpeg");
        ArgumentCaptor<JsonNode> metricas = ArgumentCaptor.forClass(JsonNode.class);
        verify(repo, timeout(2000)).insertMetrics(eq(id.getValue()), eq(USER), eq("ups"), eq("DONE"), metricas.capture(), any(), any());
        assertThat(metricas.getValue().path("total_threads").asLong()).isEqualTo(960000);
        verify(repo, timeout(2000)).markDone(eq(id.getValue()), eq(USER + "/" + id.getValue() + "/result.jpg"), eq(OffsetDateTime.parse("2026-11-28T20:00:00.100+00:00")));
        verify(gpu, timeout(2000)).delete(id.getValue(), USER);
        verify(repo, never()).markError(any(), any(), any(), any());
    }

    @Test
    void esperaLargaEncadenadaHastaUnEstadoTerminal() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        when(gpu.status(any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)), Mono.just(gpuJob("RUNNING", "{}", null)),
                Mono.just(gpuJob("DONE", Datos.METRICAS_OK, null)));
        when(gpu.result(any(), any())).thenReturn(Mono.just(new byte[]{1}));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, null)).expectNextCount(1).verifyComplete();
        verify(repo, timeout(2000)).markDone(any(), any(), any());
        verify(gpu, times(3)).status(any(), eq(USER), eq(Duration.ofSeconds(25)));   // 3 consultas largas, sin sondeo en bucle
    }

    // ------------------------------------------------------------------------------- rechazos al enviar
    @Test
    void colaLlenaSeRegistraComoRechazadoSinMetricasDeLanzamiento() {
        UUID[] id = new UUID[1];
        when(repo.insert(any(), any(), any(), any(), any(), any())).thenAnswer(i -> {
            id[0] = i.getArgument(0);
            return Mono.empty();
        });
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.error(new ApiException(HttpStatus.TOO_MANY_REQUESTS, "cola_llena", "llena", Map.of("Retry-After", "2"))));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, null)).expectErrorSatisfies(e -> {
            assertThat(((ApiException) e).status().value()).isEqualTo(429);
            assertThat(((ApiException) e).headers()).containsEntry("Retry-After", "2");   // la app ve cuándo reintentar
        }).verify();
        verify(repo).markError(eq(id[0]), eq("REJECTED"), eq("cola_llena"), anyString());
        verify(repo).insertMetrics(eq(id[0]), eq(USER), eq("media"), eq("REJECTED"), isNull(), isNull(), isNull());
        verifyNoInteractions(storage);   // nada se sube a Storage si la GPU no aceptó
    }

    @Test
    void validacionDelServicioGpuSeRegistraComoRechazado() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.error(api(HttpStatus.UNPROCESSABLE_ENTITY, "parametros_invalidos")));
        StepVerifier.create(service.enviar(USER, JPEG, "media", "{\"mask\":5}", null)).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("parametros_invalidos")).verify();
        verify(repo).markError(any(), eq("REJECTED"), eq("parametros_invalidos"), anyString());
    }

    @Test
    void gpuSinServicioSeRegistraComoFallido() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.error(api(HttpStatus.SERVICE_UNAVAILABLE, "gpu_no_disponible")));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, null)).expectErrorSatisfies(e -> assertThat(((ApiException) e).status().value()).isEqualTo(503)).verify();
        verify(repo).markError(any(), eq("FAILED"), eq("gpu_no_disponible"), anyString());
        verify(repo).insertMetrics(any(), eq(USER), eq("media"), eq("FAILED"), isNull(), isNull(), isNull());
    }

    @Test
    void gpuInaccesibleEs502YQuedaFallido() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.error(api(HttpStatus.BAD_GATEWAY, "gpu_inaccesible")));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, null)).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("gpu_inaccesible")).verify();
        verify(repo).markError(any(), eq("FAILED"), eq("gpu_inaccesible"), anyString());
    }

    @Test
    void siNoSePuedeRegistrarElRechazoSeResponderIgualElErrorOriginal() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.error(api(HttpStatus.UNPROCESSABLE_ENTITY, "parametros_invalidos")));
        when(repo.markError(any(), any(), any(), any())).thenReturn(Mono.error(new IllegalStateException("BD caída")));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, null)).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("parametros_invalidos")).verify();
    }

    // ------------------------------------------------------------------------------- fallos del pipeline
    @Test
    void fallaLaGpuDespuesDeAceptarSeGuardaFailedYNoSeSubeResultado() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        when(gpu.status(any(), any(), any())).thenReturn(Mono.just(gpuJob("FAILED", Datos.METRICAS_NO_LANZADO,
                "{\"code\":\"memoria_gpu_insuficiente\",\"message\":\"VRAM agotada\"}")));
        StepVerifier.create(service.enviar(USER, JPEG, "sobel", null, null)).expectNextCount(1).verifyComplete();
        verify(repo, timeout(2000)).markError(any(), eq("FAILED"), eq("memoria_gpu_insuficiente"), eq("VRAM agotada"));
        ArgumentCaptor<JsonNode> m = ArgumentCaptor.forClass(JsonNode.class);
        verify(repo, timeout(2000)).insertMetrics(any(), eq(USER), eq("sobel"), eq("FAILED"), m.capture(), any(), any());
        assertThat(m.getValue().path("launched").asBoolean()).isFalse();   // métricas "no disponibles", no inventadas
        verify(gpu, never()).result(any(), any());
        verify(storage, never()).upload(eq(StorageClient.RESULTS), any(), any(), any());
        verify(repo, never()).markDone(any(), any(), any());
        verify(gpu, timeout(2000)).delete(any(), eq(USER));
    }

    @Test
    void fallaSubirElOriginalSeMarcaFailedYSeLimpiaLaGpu() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        when(storage.upload(eq(StorageClient.ORIGINALS), any(), any(), any())).thenReturn(Mono.error(api(HttpStatus.BAD_GATEWAY, "storage_error")));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, null)).expectNextCount(1).verifyComplete();
        verify(repo, timeout(2000)).markError(any(), eq("FAILED"), eq("storage_error"), anyString());
        verify(gpu, never()).status(any(), any(), any());
        verify(gpu, timeout(2000)).delete(any(), eq(USER));
    }

    @Test
    void fallaSubirElResultadoSeMarcaFailedYNoQuedaDone() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        when(gpu.status(any(), any(), any())).thenReturn(Mono.just(gpuJob("DONE", Datos.METRICAS_OK, null)));
        when(gpu.result(any(), any())).thenReturn(Mono.just(new byte[]{1}));
        when(storage.upload(eq(StorageClient.RESULTS), any(), any(), any())).thenReturn(Mono.error(api(HttpStatus.BAD_GATEWAY, "storage_error")));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, null)).expectNextCount(1).verifyComplete();
        verify(repo, timeout(2000)).markError(any(), eq("FAILED"), eq("storage_error"), anyString());
        verify(repo, never()).markDone(any(), any(), any());
    }

    @Test
    void siLaGpuPierdeElTrabajoSeMarcaFailed() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        when(gpu.status(any(), any(), any())).thenReturn(Mono.error(api(HttpStatus.NOT_FOUND, "gpu_job_perdido")));
        StepVerifier.create(service.enviar(USER, JPEG, "media", null, null)).expectNextCount(1).verifyComplete();
        verify(repo, timeout(2000)).markError(any(), eq("FAILED"), eq("gpu_job_perdido"), anyString());
    }

    @Test
    void superarElTiempoMaximoMarcaFailedPorTimeout() {
        JobService corto = crear(Duration.ofMillis(300));
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        when(gpu.status(any(), any(), any())).thenReturn(Mono.never());   // la GPU nunca contesta
        StepVerifier.create(corto.enviar(USER, JPEG, "media", null, null)).expectNextCount(1).verifyComplete();
        verify(repo, timeout(3000)).markError(any(), eq("FAILED"), eq("timeout"), contains("tiempo máximo"));
        verify(gpu, timeout(3000)).delete(any(), eq(USER));
    }

    // ------------------------------------------------------------------------------- consultas
    @Test
    void detalleDeUnTrabajoAjenoOInexistenteEs404() {
        when(repo.findOne(any(), any())).thenReturn(Mono.empty());
        StepVerifier.create(service.detalle(UUID.randomUUID(), USER)).expectErrorSatisfies(e -> {
            assertThat(((ApiException) e).status().value()).isEqualTo(404);
            assertThat(((ApiException) e).code()).isEqualTo("job_no_encontrado");
        }).verify();
    }

    @Test
    void detalleIncluyeUrlsFirmadasDeOriginalYResultado() {
        UUID id = UUID.randomUUID();
        JobRow r = fila(id, "DONE");
        when(repo.findOne(id, USER)).thenReturn(Mono.just(r));
        when(storage.signMany(eq(StorageClient.ORIGINALS), eq(List.of(r.originalPath())), eq(3600L))).thenReturn(Mono.just(Map.of(r.originalPath(), "http://o")));
        when(storage.signMany(eq(StorageClient.RESULTS), eq(List.of(r.resultPath())), eq(3600L))).thenReturn(Mono.just(Map.of(r.resultPath(), "http://r")));
        StepVerifier.create(service.detalle(id, USER)).assertNext(d -> {
            assertThat(d.originalUrl()).isEqualTo("http://o");
            assertThat(d.resultUrl()).isEqualTo("http://r");
            assertThat(d.params().path("mask").asInt()).isEqualTo(3);
            assertThat(d.metrics()).isNull();   // sin fila de métricas todavía
        }).verifyComplete();
    }

    @Test
    void siStorageFallaElHistorialDegradaSinUrlsPeroResponde() {
        UUID id = UUID.randomUUID();
        when(repo.findOne(id, USER)).thenReturn(Mono.just(fila(id, "DONE")));
        when(storage.signMany(any(), any(), anyLong())).thenReturn(Mono.error(api(HttpStatus.BAD_GATEWAY, "storage_error")));
        StepVerifier.create(service.detalle(id, USER)).assertNext(d -> {
            assertThat(d.status()).isEqualTo("DONE");
            assertThat(d.originalUrl()).isNull();
            assertThat(d.resultUrl()).isNull();
        }).verifyComplete();
    }

    @Test
    void jobsConLanzamientoYSinLanzamientoExponenMetricasHonestas() {
        UUID a = UUID.randomUUID(), b = UUID.randomUUID();
        JobRow lanzado = new JobRow(a, USER, "ups", "{}", "DONE", "o", "r", null, null, OffsetDateTime.now(), null, null, true, 1200, 800, 256, 1, 3750, 1,
                960000L, 0.1055, 1.2, 1.5, 0.4, 0.2, 12.0, "RTX 3060", "rgb_a_planos,upsGPU,planos_a_rgb");
        JobRow noLanzado = new JobRow(b, USER, "media", "{}", "REJECTED", "o2", null, "cola_llena", "llena", OffsetDateTime.now(), null, null, false, null, null,
                null, null, null, null, null, null, null, null, null, null, null, null, null);
        when(repo.findOne(a, USER)).thenReturn(Mono.just(lanzado));
        when(repo.findOne(b, USER)).thenReturn(Mono.just(noLanzado));
        StepVerifier.create(service.detalle(a, USER)).assertNext(d -> {
            assertThat(d.metrics().launched()).isTrue();
            assertThat(d.metrics().totalThreads()).isEqualTo((long) d.metrics().gridX() * d.metrics().gridY() * d.metrics().blockX() * d.metrics().blockY());
            assertThat(d.metrics().unit()).isEqualTo("ms");
        }).verifyComplete();
        StepVerifier.create(service.detalle(b, USER)).assertNext(d -> {
            assertThat(d.metrics().launched()).isFalse();
            assertThat(d.metrics().kernelMs()).isNull();
            assertThat(d.metrics().blockX()).isNull();
            assertThat(d.error().code()).isEqualTo("cola_llena");
        }).verifyComplete();
    }

    @Test
    void historialAcotaElLimiteYCalculaElCursor() {
        when(repo.list(eq(USER), isNull(), anyInt())).thenAnswer(i -> {
            int lim = i.getArgument(2);
            return reactor.core.publisher.Flux.range(0, lim).map(n -> fila(UUID.randomUUID(), "PENDING"));
        });
        StepVerifier.create(service.historial(USER, null, null)).assertNext(p -> {
            assertThat(p.items()).hasSize(20);
            assertThat(p.nextCursor()).isNotNull();   // página llena: hay más
        }).verifyComplete();
        verify(repo).list(eq(USER), isNull(), eq(20));
        service.historial(USER, null, 1000).block();
        verify(repo).list(eq(USER), isNull(), eq(50));   // tope
        service.historial(USER, null, 0).block();
        verify(repo).list(eq(USER), isNull(), eq(1));    // mínimo
        service.historial(USER, null, -5).block();
        verify(repo, times(2)).list(eq(USER), isNull(), eq(1));
    }

    @Test
    void historialSinMasResultadosNoDaCursor() {
        when(repo.list(any(), any(), anyInt())).thenReturn(reactor.core.publisher.Flux.just(fila(UUID.randomUUID(), "PENDING")));
        StepVerifier.create(service.historial(USER, null, 10)).assertNext(p -> assertThat(p.nextCursor()).isNull()).verifyComplete();
    }

    @Test
    void cursorInvalidoEs422() {
        StepVerifier.create(service.historial(USER, "ayer", 10)).expectErrorSatisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("cursor_invalido")).verify();
        verify(repo, never()).list(any(), any(), anyInt());
    }

    @Test
    void elBarridoUsaElTiempoMaximoMasMargen() {
        when(repo.failStale(any())).thenReturn(Mono.just(3L));
        StepVerifier.create(service.barrerHuerfanos()).expectNext(3L).verifyComplete();
        verify(repo).failStale(Duration.ofSeconds(210));   // 180 s de timeout + 30 s de margen (no mata trabajos en curso de otra réplica)
    }

    // ------------------------------------------------------------------------------------------- remix
    @Test
    void remixDeUnaPublicacionInexistenteNoCreaNada() {
        when(repo.postImagePath(any())).thenReturn(Mono.empty());
        StepVerifier.create(service.enviarDesdePost(USER, UUID.randomUUID(), "sobel", null, null)).expectErrorSatisfies(e -> {
            assertThat(((ApiException) e).status().value()).isEqualTo(404);
            assertThat(((ApiException) e).code()).isEqualTo("post_no_encontrado");
        }).verify();
        verify(repo, never()).insert(any(), any(), any(), any(), any(), any());
        verifyNoInteractions(gpu);
    }

    @Test
    void remixDescargaLaFotoDelBucketPublicoYRegistraElOrigen() {
        UUID post = UUID.randomUUID();
        when(repo.postImagePath(post)).thenReturn(Mono.just("otro/" + post + ".jpg"));
        when(storage.download(StorageClient.POSTS, "otro/" + post + ".jpg")).thenReturn(Mono.just(JPEG));
        when(repo.setSourcePost(any(), any())).thenReturn(Mono.empty());
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        when(gpu.status(any(), any(), any())).thenReturn(Mono.just(gpuJob("DONE", Datos.METRICAS_OK, null)));
        when(gpu.result(any(), any())).thenReturn(Mono.just(new byte[]{9}));

        StepVerifier.create(service.enviarDesdePost(USER, post, "sobel", null, null)).expectNextCount(1).verifyComplete();

        ArgumentCaptor<UUID> id = ArgumentCaptor.forClass(UUID.class);
        verify(repo).insert(id.capture(), eq(USER), eq("sobel"), any(), any(), isNull());
        verify(repo).setSourcePost(id.getValue(), post);
        verify(gpu).submit(eq(id.getValue()), eq(USER), eq(JPEG), any(), any(), eq("sobel"), any());   // la GPU recibe los bytes de la publicación
    }

    @Test
    void unEnvioNormalNoMarcaOrigen() {
        when(gpu.submit(any(), any(), any(), any(), any(), any(), any())).thenReturn(Mono.just(gpuJob("PENDING", "{}", null)));
        when(gpu.status(any(), any(), any())).thenReturn(Mono.just(gpuJob("DONE", Datos.METRICAS_OK, null)));
        when(gpu.result(any(), any())).thenReturn(Mono.just(new byte[]{9}));
        StepVerifier.create(service.enviar(USER, JPEG, "sobel", null, null)).expectNextCount(1).verifyComplete();
        verify(repo, never()).setSourcePost(any(), any());
    }
}
