package ec.edu.ups.upsglam.gpu;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.config.AppProperties;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.BodyInserters;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

/**
 * Cliente no bloqueante del servicio PyCUDA. Se llama por NOMBRE de servicio de Compose (gpu-service), nunca localhost.
 * El backend nunca espera en un hilo: las esperas son suscripciones reactivas (espera larga en el GET de estado).
 */
@Component
public class GpuClient {
    public record GpuJob(String status, String startedAt, JsonNode error, JsonNode metrics) {
        public boolean terminal() { return "DONE".equals(status) || "FAILED".equals(status); }

        static GpuJob de(JsonNode j) {
            return new GpuJob(j.path("status").asText(), j.path("started_at").asText(null), j.path("error"), j.path("metrics"));
        }
    }

    private final WebClient http;
    private final String output;

    public GpuClient(WebClient gpuWebClient, AppProperties p) {
        this.http = gpuWebClient;
        this.output = p.gpu().output();
    }

    /** Encola el trabajo (wait_s=0). Los rechazos del servicio GPU se propagan con su estado HTTP y código. */
    public Mono<GpuJob> submit(UUID jobId, UUID userId, byte[] image, String filename, String mime, String filter, String paramsJson) {
        MultipartBodyBuilder mb = new MultipartBodyBuilder();
        mb.part("image", new ByteArrayResource(image)).filename(filename).contentType(MediaType.parseMediaType(mime));
        mb.part("filter", filter);
        mb.part("params", paramsJson);
        mb.part("job_id", jobId.toString());
        mb.part("output", output);
        return http.post().uri("/jobs?wait_s=0").header("X-User-Id", userId.toString())
                .body(BodyInserters.fromMultipartData(mb.build()))
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.bodyToMono(JsonNode.class).map(GpuJob::de) : rechazo(r))
                .onErrorMap(WebClientRequestException.class, GpuClient::inaccesible);
    }

    /** Estado con espera larga: la respuesta se retiene hasta que el trabajo termine o venza `espera`. */
    public Mono<GpuJob> status(UUID jobId, UUID userId, Duration espera) {
        return http.get().uri("/jobs/{id}?wait_s={w}", jobId, espera.toSeconds()).header("X-User-Id", userId.toString())
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.bodyToMono(JsonNode.class).map(GpuJob::de) : rechazo(r))
                .onErrorMap(WebClientRequestException.class, GpuClient::inaccesible);
    }

    public Mono<byte[]> result(UUID jobId, UUID userId) {
        return http.get().uri("/jobs/{id}/result", jobId).header("X-User-Id", userId.toString())
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.bodyToMono(byte[].class) : rechazo(r))
                .onErrorMap(WebClientRequestException.class, GpuClient::inaccesible);
    }

    /** Libera los temporales del servicio GPU; es "mejor esfuerzo" (el TTL del servicio los borra de todos modos). */
    public Mono<Void> delete(UUID jobId, UUID userId) {
        return http.delete().uri("/jobs/{id}", jobId).header("X-User-Id", userId.toString())
                .exchangeToMono(ClientResponse::releaseBody).onErrorResume(e -> Mono.empty());
    }

    private static ApiException inaccesible(Throwable e) {
        return ApiException.of(HttpStatus.BAD_GATEWAY, "gpu_inaccesible", "No se pudo contactar al servicio GPU.");
    }

    private static <T> Mono<T> rechazo(ClientResponse r) {
        return r.bodyToMono(JsonNode.class).defaultIfEmpty(com.fasterxml.jackson.databind.node.NullNode.getInstance()).flatMap(j -> {
            String code = j.path("error").path("code").asText("gpu_error");
            String msg = j.path("error").path("message").asText("El servicio GPU rechazó la solicitud.");
            int st = r.statusCode().value();
            if (st == 404) return Mono.<T>error(ApiException.of(HttpStatus.NOT_FOUND, "gpu_job_perdido", msg));
            if (st >= 500 && st != 503) return Mono.<T>error(ApiException.of(HttpStatus.BAD_GATEWAY, "gpu_error", msg));
            Map<String, String> h = st == 429 ? Map.of("Retry-After", r.headers().asHttpHeaders().getFirst("Retry-After") == null
                    ? "2" : r.headers().asHttpHeaders().getFirst("Retry-After")) : Map.of();
            return Mono.<T>error(new ApiException(r.statusCode(), code, msg, h));
        });
    }
}
