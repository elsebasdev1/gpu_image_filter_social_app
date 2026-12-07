package ec.edu.ups.upsglam.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.r2dbc.core.DatabaseClient.GenericExecuteSpec;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

/** Historial (`processing_jobs`) y métricas (`gpu_metrics`). Todas las consultas se acotan por user_id. */
@Repository
public class JobRepository {
    public record JobRow(UUID id, UUID userId, String filter, String params, String status, String originalPath, String resultPath,
                         String errorCode, String errorMessage, OffsetDateTime createdAt, OffsetDateTime startedAt,
                         OffsetDateTime finishedAt, Boolean launched, Integer width, Integer height, Integer blockX, Integer blockY,
                         Integer gridX, Integer gridY, Long totalThreads, Double kernelMs, Double h2dMs, Double d2hMs, Double auxMs,
                         Double queueWaitMs, Double encodeMs, String gpuName, String kernels) {}

    private static final String SELECT = """
            select j.id, j.user_id, j.filter_code, j.params::text as params, j.status::text as status, j.original_path, j.result_path,
                   j.error_code, j.error_message, j.created_at, j.started_at, j.finished_at,
                   m.launched, m.width, m.height, m.block_x, m.block_y, m.grid_x, m.grid_y, m.total_threads,
                   m.kernel_ms, m.h2d_ms, m.d2h_ms, m.aux_ms, m.queue_wait_ms, m.encode_ms, m.gpu_name, m.kernels
              from processing_jobs j left join gpu_metrics m on m.job_id = j.id
            """;

    private final DatabaseClient db;

    public JobRepository(DatabaseClient db) {
        this.db = db;
    }

    private static JobRow map(io.r2dbc.spi.Readable r) {
        return new JobRow(r.get("id", UUID.class), r.get("user_id", UUID.class), r.get("filter_code", String.class),
                r.get("params", String.class), r.get("status", String.class), r.get("original_path", String.class),
                r.get("result_path", String.class), r.get("error_code", String.class), r.get("error_message", String.class),
                r.get("created_at", OffsetDateTime.class), r.get("started_at", OffsetDateTime.class), r.get("finished_at", OffsetDateTime.class),
                r.get("launched", Boolean.class), r.get("width", Integer.class), r.get("height", Integer.class),
                r.get("block_x", Integer.class), r.get("block_y", Integer.class), r.get("grid_x", Integer.class), r.get("grid_y", Integer.class),
                r.get("total_threads", Long.class), r.get("kernel_ms", Double.class), r.get("h2d_ms", Double.class), r.get("d2h_ms", Double.class),
                r.get("aux_ms", Double.class), r.get("queue_wait_ms", Double.class), r.get("encode_ms", Double.class),
                r.get("gpu_name", String.class), r.get("kernels", String.class));
    }

    private static GenericExecuteSpec bind(GenericExecuteSpec s, String name, Object v, Class<?> type) {
        return v == null ? s.bindNull(name, type) : s.bind(name, v);
    }

    public Mono<Boolean> filterEnabled(String code) {
        return db.sql("select 1 as x from filters where code = :c and enabled").bind("c", code).map(r -> true).one().defaultIfEmpty(false);
    }

    public Mono<JobRow> findOne(UUID id, UUID userId) {
        return db.sql(SELECT + " where j.id = :id and j.user_id = :u").bind("id", id).bind("u", userId).map(JobRepository::map).one();
    }

    public Mono<JobRow> findByIdempotencyKey(UUID userId, String key) {
        return db.sql(SELECT + " where j.user_id = :u and j.idempotency_key = :k").bind("u", userId).bind("k", key)
                .map(JobRepository::map).one();
    }

    /** Historial del usuario, del más reciente al más antiguo (paginación por cursor sobre created_at). */
    public Flux<JobRow> list(UUID userId, OffsetDateTime before, int limit) {
        GenericExecuteSpec s = db.sql(SELECT + " where j.user_id = :u and (cast(:b as timestamptz) is null or j.created_at < cast(:b as timestamptz))"
                + " order by j.created_at desc, j.id desc limit :l").bind("u", userId).bind("l", limit);
        return bind(s, "b", before, OffsetDateTime.class).map(JobRepository::map).all();
    }

    public Mono<Void> insert(UUID id, UUID userId, String filter, String paramsJson, String originalPath, String idemKey) {
        GenericExecuteSpec s = db.sql("""
                insert into processing_jobs (id, user_id, filter_code, params, original_path, idempotency_key)
                values (:id, :u, :f, cast(:p as jsonb), :o, :k)""")
                .bind("id", id).bind("u", userId).bind("f", filter).bind("p", paramsJson).bind("o", originalPath);
        return bind(s, "k", idemKey, String.class).then();
    }

    /** Registra de qué publicación se tomó la imagen (remix). Si la publicación ya no existe, la restricción lo rechaza. */
    public Mono<Void> setSourcePost(UUID id, UUID postId) {
        return db.sql("update processing_jobs set source_post_id = :p where id = :id").bind("p", postId).bind("id", id).then();
    }

    /** Ruta de la foto de una publicación en el bucket `posts` (vacío si no existe). */
    public Mono<String> postImagePath(UUID postId) {
        return db.sql("select image_path from posts where id = :id").bind("id", postId).map(r -> r.get("image_path", String.class)).one();
    }

    public Mono<Void> markRunning(UUID id) {
        return db.sql("update processing_jobs set status = 'RUNNING', started_at = coalesce(started_at, now()) where id = :id and status = 'PENDING'")
                .bind("id", id).then();
    }

    public Mono<Void> markDone(UUID id, String resultPath, OffsetDateTime startedAt) {
        // greatest(created_at, ...): un desfase de reloj entre contenedores no debe romper la restricción started_at >= created_at
        GenericExecuteSpec s = db.sql("""
                update processing_jobs set status = 'DONE', result_path = :r,
                       started_at = greatest(created_at, coalesce(cast(:s as timestamptz), started_at, now())),
                       finished_at = now() where id = :id""").bind("id", id);
        s = bind(s, "r", resultPath, String.class);
        return bind(s, "s", startedAt, OffsetDateTime.class).then();
    }

    /** status: FAILED (falló tras aceptarse) o REJECTED (no se aceptó: validación, cola llena). */
    public Mono<Void> markError(UUID id, String status, String code, String message) {
        GenericExecuteSpec s = db.sql("""
                update processing_jobs set status = cast(:st as job_status), error_code = :c, error_message = :m, finished_at = now()
                 where id = :id""").bind("id", id).bind("st", status);
        s = bind(s, "c", code, String.class);
        return bind(s, "m", message, String.class).then();
    }

    /** Persistencia de métricas; con launched=false todo lo de lanzamiento va NULL (la base lo exige). */
    public Mono<Void> insertMetrics(UUID jobId, UUID userId, String filter, String status, JsonNode m, Integer w, Integer h) {
        boolean launched = m != null && m.path("launched").asBoolean(false);
        GenericExecuteSpec s = db.sql("""
                insert into gpu_metrics (job_id, user_id, filter_code, status, launched, width, height, block_x, block_y, grid_x, grid_y,
                       total_threads, kernel_ms, h2d_ms, d2h_ms, aux_ms, queue_wait_ms, encode_ms, kernels, gpu_name)
                values (:j, :u, :f, cast(:st as job_status), :l, :w, :h, :bx, :by, :gx, :gy, :tt, :k, :h2d, :d2h, :aux, :q, :enc, :ks, :gpu)
                on conflict (job_id) do nothing""")
                .bind("j", jobId).bind("u", userId).bind("f", filter).bind("st", status).bind("l", launched);
        s = bind(s, "w", m != null && m.hasNonNull("width") ? Integer.valueOf(m.path("width").asInt()) : w, Integer.class);
        s = bind(s, "h", m != null && m.hasNonNull("height") ? Integer.valueOf(m.path("height").asInt()) : h, Integer.class);
        s = bind(s, "bx", launched ? m.path("block_x").asInt() : null, Integer.class);
        s = bind(s, "by", launched ? m.path("block_y").asInt() : null, Integer.class);
        s = bind(s, "gx", launched ? m.path("grid_x").asInt() : null, Integer.class);
        s = bind(s, "gy", launched ? m.path("grid_y").asInt() : null, Integer.class);
        s = bind(s, "tt", launched ? m.path("total_threads").asLong() : null, Long.class);
        s = bind(s, "k", launched ? m.path("kernel_ms").asDouble() : null, Double.class);
        s = bind(s, "h2d", launched ? m.path("h2d_ms").asDouble() : null, Double.class);
        s = bind(s, "d2h", launched ? m.path("d2h_ms").asDouble() : null, Double.class);
        s = bind(s, "aux", launched ? m.path("aux_ms").asDouble() : null, Double.class);
        s = bind(s, "q", m != null && m.hasNonNull("queue_wait_ms") ? m.path("queue_wait_ms").asDouble() : null, Double.class);
        s = bind(s, "enc", m != null && m.hasNonNull("encode_ms") ? m.path("encode_ms").asDouble() : null, Double.class);
        s = bind(s, "ks", launched && m.hasNonNull("kernels") ? joinKernels(m.get("kernels")) : null, String.class);
        s = bind(s, "gpu", m != null && m.hasNonNull("gpu_name") ? m.path("gpu_name").asText() : null, String.class);
        return s.then();
    }

    private static String joinKernels(JsonNode arr) {
        StringBuilder sb = new StringBuilder();
        arr.forEach(n -> sb.append(sb.length() == 0 ? "" : ",").append(n.asText()));
        return sb.toString();
    }

    /** Marca como FAILED los trabajos que quedaron sin terminar tras un reinicio del backend. */
    public Mono<Long> failStale(java.time.Duration older) {
        return db.sql("""
                update processing_jobs set status = 'FAILED', error_code = 'interrumpido',
                       error_message = 'El procesamiento se interrumpió (reinicio del servidor).', finished_at = now()
                 where status in ('PENDING','RUNNING') and created_at < now() - cast(:s as double precision) * interval '1 second'""")
                .bind("s", (double) older.toSeconds()).fetch().rowsUpdated();
    }
}
