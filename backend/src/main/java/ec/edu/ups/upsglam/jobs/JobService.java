package ec.edu.ups.upsglam.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.config.AppProperties;
import ec.edu.ups.upsglam.gpu.GpuClient;
import ec.edu.ups.upsglam.gpu.GpuClient.GpuJob;
import ec.edu.ups.upsglam.jobs.JobDtos.*;
import ec.edu.ups.upsglam.jobs.JobRepository.JobRow;
import ec.edu.ups.upsglam.supabase.StorageClient;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.*;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.Mono;

/**
 * Orquesta una solicitud de procesamiento: app -> (este servicio) -> GPU -> Storage -> PostgreSQL.
 *
 * No bloqueo: ninguna etapa ocupa un hilo esperando. Las esperas (cola de la GPU, red, Storage) son suscripciones
 * reactivas; la espera del resultado usa el GET con espera larga del servicio GPU (una conexión retenida, sin sondeo
 * en bucle). La petición HTTP de la app responde 202 en cuanto la GPU acepta el trabajo; el resto del flujo corre
 * desacoplado y deja el estado en PostgreSQL, de modo que cualquier réplica del backend puede responder la consulta.
 * Los fallos y rechazos quedan en el historial (REJECTED/FAILED) con métricas "no disponibles" (launched=false).
 */
@Service
public class JobService {
    private static final Logger log = LoggerFactory.getLogger(JobService.class);

    public record Enviado(JobDto job, boolean repetido) {}

    private final JobRepository repo;
    private final GpuClient gpu;
    private final StorageClient storage;
    private final TransactionalOperator tx;
    private final ObjectMapper json;
    private final AppProperties props;
    private final PipelineTracker tracker;

    public JobService(JobRepository repo, GpuClient gpu, StorageClient storage, TransactionalOperator tx, ObjectMapper json, AppProperties props,
                      PipelineTracker tracker) {
        this.tracker = tracker;
        this.repo = repo;
        this.gpu = gpu;
        this.storage = storage;
        this.tx = tx;
        this.json = json;
        this.props = props;
    }

    // ------------------------------------------------------------------------------------------ envío
    public Mono<Enviado> enviar(UUID user, byte[] bytes, String filter, String paramsText, String idemKey) {
        return enviar(user, bytes, filter, paramsText, idemKey, null);
    }

    /** Remix: toma la foto de una publicación existente (pública) en lugar de recibir un archivo y la procesa con el filtro elegido. */
    public Mono<Enviado> enviarDesdePost(UUID user, UUID postId, String filter, String paramsText, String idemKey) {
        return repo.postImagePath(postId)
                .switchIfEmpty(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "post_no_encontrado", "La publicación que quieres remixear no existe.")))
                .flatMap(path -> storage.download(StorageClient.POSTS, path))
                .flatMap(bytes -> enviar(user, bytes, filter, paramsText, idemKey, postId));
    }

    public Mono<Enviado> enviar(UUID user, byte[] bytes, String filter, String paramsText, String idemKey, UUID sourcePostId) {
        if (idemKey != null && (idemKey.length() < 8 || idemKey.length() > 80))
            return Mono.error(ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "idempotency_key_invalida", "Idempotency-Key debe tener entre 8 y 80 caracteres."));
        if (bytes.length == 0) return Mono.error(ApiException.of(HttpStatus.BAD_REQUEST, "archivo_invalido", "El archivo está vacío."));
        final String paramsJson;
        try {
            JsonNode p = paramsText == null || paramsText.isBlank() ? json.createObjectNode() : json.readTree(paramsText);
            if (!p.isObject()) throw new IllegalArgumentException();
            paramsJson = json.writeValueAsString(p);
        } catch (Exception e) {
            return Mono.error(ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "parametros_invalidos", "'params' debe ser un objeto JSON."));
        }
        ImageSniffer.Tipo tipo = ImageSniffer.detectar(bytes);
        if (tipo == null)
            return Mono.error(ApiException.of(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "formato_no_soportado", "El archivo no es una imagen JPEG, PNG o BMP."));

        return repo.filterEnabled(filter).flatMap(ok -> ok ? Mono.<Enviado>empty()
                        : Mono.<Enviado>error(ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "filtro_desconocido", "Filtro desconocido: " + filter)))
                .switchIfEmpty(Mono.defer(() -> idemKey == null ? Mono.<Enviado>empty() : repetido(user, idemKey)))
                .switchIfEmpty(Mono.defer(() -> crear(user, bytes, tipo, filter, paramsJson, idemKey, sourcePostId)));
    }

    private Mono<Enviado> repetido(UUID user, String key) {
        return repo.findByIdempotencyKey(user, key).map(r -> new Enviado(dto(r, Map.of(), Map.of()), true));
    }

    private Mono<Enviado> crear(UUID user, byte[] bytes, ImageSniffer.Tipo tipo, String filter, String paramsJson, String idemKey, UUID sourcePostId) {
        UUID id = UUID.randomUUID();
        String original = user + "/" + id + "/original." + tipo.extension();
        return repo.insert(id, user, filter, paramsJson, original, idemKey)
                .then(Mono.defer(() -> sourcePostId == null ? Mono.<Void>empty() : repo.setSourcePost(id, sourcePostId)))
                .then(Mono.defer(() -> gpu.submit(id, user, bytes, "original." + tipo.extension(), tipo.mime(), filter, paramsJson)
                        .onErrorResume(ApiException.class, e -> registrarRechazo(id, user, filter, e).then(Mono.error(e)))))
                .flatMap(g -> {
                    log.info("job aceptado jobId={} userId={} filter={}", id, user, filter);
                    desacoplar(id, user, filter, bytes, tipo, original);
                    return repo.findOne(id, user).map(r -> new Enviado(dto(r, Map.of(), Map.of()), false));
                })
                .onErrorResume(DuplicateKeyException.class, e -> idemKey == null ? Mono.error(e) : repetido(user, idemKey));
    }

    /** REJECTED: la solicitud no se aceptó (entrada inválida, cola llena). FAILED: la GPU no está disponible / error. */
    private Mono<Void> registrarRechazo(UUID id, UUID user, String filter, ApiException e) {
        String estado = e.status().is4xxClientError() ? "REJECTED" : "FAILED";
        log.warn("job {} jobId={} userId={} code={}", estado, id, user, e.code());
        return tx.transactional(repo.markError(id, estado, e.code(), e.getMessage()).then(repo.insertMetrics(id, user, filter, estado, null, null, null)))
                .onErrorResume(x -> {
                    log.error("no se pudo registrar el rechazo jobId={}", id, x);
                    return Mono.empty();
                });
    }

    // ------------------------------------------------------------------------------------- flujo desacoplado
    private void desacoplar(UUID id, UUID user, String filter, byte[] bytes, ImageSniffer.Tipo tipo, String original) {
        tracker.rastrear(storage.upload(StorageClient.ORIGINALS, original, bytes, tipo.mime())
                .then(Mono.defer(() -> esperar(id, user)))
                .flatMap(g -> "DONE".equals(g.status()) ? completar(id, user, filter, g) : fallar(id, user, filter, g))
                .timeout(props.gpu().jobTimeout())
                .onErrorResume(e -> fallarPorError(id, user, filter, e))
                .then(Mono.defer(() -> gpu.delete(id, user))))
                .subscribe(v -> { }, e -> log.error("pipeline jobId={} terminó con error", id, e));
    }

    /** Espera larga encadenada: cada consulta se retiene hasta `long-poll`; se repite hasta un estado terminal. */
    private Mono<GpuJob> esperar(UUID id, UUID user) {
        Duration w = props.gpu().longPoll();
        return gpu.status(id, user, w).expand(g -> g.terminal() ? Mono.empty() : gpu.status(id, user, w)).filter(GpuJob::terminal).next();
    }

    private Mono<Void> completar(UUID id, UUID user, String filter, GpuJob g) {
        String resultado = user + "/" + id + "/result.jpg";
        return gpu.result(id, user)
                .flatMap(bytes -> storage.upload(StorageClient.RESULTS, resultado, bytes, "image/jpeg"))
                .then(Mono.defer(() -> tx.transactional(repo.insertMetrics(id, user, filter, "DONE", g.metrics(), null, null)
                        .then(Mono.defer(() -> repo.markDone(id, resultado, parse(g.startedAt())))))))
                .doOnSuccess(v -> log.info("job DONE jobId={} userId={} kernelMs={} totalThreads={}", id, user,
                        g.metrics().path("kernel_ms").asText(), g.metrics().path("total_threads").asText()));
    }

    private Mono<Void> fallar(UUID id, UUID user, String filter, GpuJob g) {
        String code = g.error().path("code").asText("error_procesamiento");
        String msg = g.error().path("message").asText("El procesamiento falló.");
        log.warn("job FAILED jobId={} userId={} code={}", id, user, code);
        return tx.transactional(repo.markError(id, "FAILED", code, msg).then(repo.insertMetrics(id, user, filter, "FAILED", g.metrics(), null, null)));
    }

    private Mono<Void> fallarPorError(UUID id, UUID user, String filter, Throwable e) {
        String code = e instanceof TimeoutException ? "timeout" : e instanceof ApiException a ? a.code() : "error_interno";
        String msg = e instanceof TimeoutException ? "El procesamiento superó el tiempo máximo." : e.getMessage() == null ? code : e.getMessage();
        log.error("job FAILED (pipeline) jobId={} userId={} code={}", id, user, code, e);
        return tx.transactional(repo.markError(id, "FAILED", code, msg).then(repo.insertMetrics(id, user, filter, "FAILED", null, null, null)))
                .onErrorResume(x -> Mono.empty());
    }

    private static OffsetDateTime parse(String iso) {
        try {
            return iso == null ? null : OffsetDateTime.parse(iso);
        } catch (Exception e) {
            return null;
        }
    }

    // ------------------------------------------------------------------------------------------ consultas
    public Mono<JobDto> detalle(UUID id, UUID user) {
        return repo.findOne(id, user).switchIfEmpty(Mono.error(ApiException.of(HttpStatus.NOT_FOUND, "job_no_encontrado", "No existe ese procesamiento.")))
                .flatMap(r -> urls(List.of(r)).map(u -> dto(r, u.get(0), u.get(1))));
    }

    public Mono<Pagina> historial(UUID user, String cursor, Integer limite) {
        int lim = Math.max(1, Math.min(limite == null ? props.limits().defaultPageSize() : limite, props.limits().maxPageSize()));
        final OffsetDateTime antes;
        try {
            antes = cursor == null || cursor.isBlank() ? null : OffsetDateTime.parse(cursor);
        } catch (Exception e) {
            return Mono.error(ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "cursor_invalido", "cursor debe ser un instante ISO-8601."));
        }
        return repo.list(user, antes, lim).collectList().flatMap(rows -> urls(rows).map(u -> {
            List<JobDto> items = new ArrayList<>();
            for (JobRow r : rows) items.add(dto(r, u.get(0), u.get(1)));
            String next = rows.size() == lim ? rows.get(rows.size() - 1).createdAt().toString() : null;
            return new Pagina(items, next);
        }));
    }

    /** Firma en lote las rutas de originales y resultados; si Storage falla, el historial responde sin URLs (degradación). */
    private Mono<List<Map<String, String>>> urls(List<JobRow> rows) {
        long ttl = props.limits().signedUrlTtl().toSeconds();
        List<String> originales = rows.stream().map(JobRow::originalPath).filter(Objects::nonNull).toList();
        List<String> resultados = rows.stream().filter(r -> "DONE".equals(r.status())).map(JobRow::resultPath).filter(Objects::nonNull).toList();
        Mono<Map<String, String>> o = storage.signMany(StorageClient.ORIGINALS, originales, ttl).onErrorReturn(Map.of());
        Mono<Map<String, String>> r = storage.signMany(StorageClient.RESULTS, resultados, ttl).onErrorReturn(Map.of());
        return Mono.zip(o, r).map(t -> List.of(t.getT1(), t.getT2()));
    }

    private JobDto dto(JobRow r, Map<String, String> originales, Map<String, String> resultados) {
        JsonNode params;
        try {
            params = json.readTree(r.params());
        } catch (Exception e) {
            params = json.createObjectNode();
        }
        ErrorDto err = r.errorCode() == null ? null : new ErrorDto(r.errorCode(), r.errorMessage());
        MetricasDto m = r.launched() == null ? null : new MetricasDto(r.launched(), r.width(), r.height(), r.blockX(), r.blockY(), r.gridX(),
                r.gridY(), r.totalThreads(), r.kernelMs(), r.h2dMs(), r.d2hMs(), r.auxMs(), r.queueWaitMs(), r.encodeMs(), r.gpuName(), r.kernels(), "ms");
        return new JobDto(r.id(), r.status(), r.filter(), params, r.createdAt(), r.startedAt(), r.finishedAt(), err,
                originales.get(r.originalPath()), r.resultPath() == null ? null : resultados.get(r.resultPath()), m);
    }

    /** Barrido de trabajos huérfanos (p. ej. una réplica cayó a mitad de camino): pasado el tiempo máximo se marcan FAILED. */
    public Mono<Long> barrerHuerfanos() {
        return repo.failStale(props.gpu().jobTimeout().plusSeconds(30));
    }
}
