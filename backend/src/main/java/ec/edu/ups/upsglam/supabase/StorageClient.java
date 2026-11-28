package ec.edu.ups.upsglam.supabase;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.config.AppProperties;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

/**
 * Supabase Storage con la service_role (solo servidor). Toda escritura pasa por aquí: los clientes solo leen,
 * mediante URLs firmadas, lo que sus políticas RLS les permiten, así que nadie puede sobrescribir ni borrar archivos ajenos.
 */
@Component
public class StorageClient {
    public static final String ORIGINALS = "originals";
    public static final String RESULTS = "results";
    public static final String POSTS = "posts";

    private final WebClient http;
    private final String serviceKey;
    private final String publicUrl;

    public StorageClient(WebClient supabaseWebClient, AppProperties p) {
        this.http = supabaseWebClient;
        this.serviceKey = p.supabase().serviceKey();
        this.publicUrl = p.supabase().publicUrl().replaceAll("/+$", "");
    }

    private WebClient.RequestBodySpec req(org.springframework.http.HttpMethod m, String uri) {
        return http.method(m).uri(uri).header("apikey", serviceKey).header("Authorization", "Bearer " + serviceKey);
    }

    public Mono<Void> upload(String bucket, String path, byte[] data, String contentType) {
        return req(org.springframework.http.HttpMethod.POST, "/storage/v1/object/" + bucket + "/" + path)
                .contentType(MediaType.parseMediaType(contentType)).header("x-upsert", "false").bodyValue(data)
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.releaseBody() : falla(r, "subir " + bucket))
                .onErrorMap(WebClientRequestException.class, e -> inaccesible());
    }

    public Mono<byte[]> download(String bucket, String path) {
        return req(org.springframework.http.HttpMethod.GET, "/storage/v1/object/" + bucket + "/" + path)
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.bodyToMono(byte[].class) : falla(r, "descargar " + bucket))
                .onErrorMap(WebClientRequestException.class, e -> inaccesible());
    }

    /** Copia entre buckets en el servidor de Storage (sin pasar los bytes por el backend). */
    public Mono<Void> copy(String srcBucket, String srcPath, String dstBucket, String dstPath) {
        return req(org.springframework.http.HttpMethod.POST, "/storage/v1/object/copy")
                .contentType(MediaType.APPLICATION_JSON)
                .bodyValue(Map.of("bucketId", srcBucket, "sourceKey", srcPath, "destinationBucket", dstBucket, "destinationKey", dstPath))
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.releaseBody() : falla(r, "copiar"))
                .onErrorMap(WebClientRequestException.class, e -> inaccesible());
    }

    public Mono<Void> delete(String bucket, List<String> paths) {
        if (paths.isEmpty()) return Mono.empty();
        return req(org.springframework.http.HttpMethod.DELETE, "/storage/v1/object/" + bucket)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("prefixes", paths))
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.releaseBody() : falla(r, "borrar " + bucket))
                .onErrorMap(WebClientRequestException.class, e -> inaccesible());
    }

    /** URL firmada de lectura (recursos privados). */
    public Mono<String> sign(String bucket, String path, long seconds) {
        return req(org.springframework.http.HttpMethod.POST, "/storage/v1/object/sign/" + bucket + "/" + path)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("expiresIn", seconds))
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.bodyToMono(JsonNode.class) : falla(r, "firmar"))
                .map(j -> absoluta(j.path("signedURL").asText()))
                .onErrorMap(WebClientRequestException.class, e -> inaccesible());
    }

    /** Firma varias rutas de un bucket en una sola llamada (historial y listados). */
    public Mono<Map<String, String>> signMany(String bucket, List<String> paths, long seconds) {
        if (paths.isEmpty()) return Mono.just(Map.of());
        return req(org.springframework.http.HttpMethod.POST, "/storage/v1/object/sign/" + bucket)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(Map.of("expiresIn", seconds, "paths", paths))
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.bodyToMono(JsonNode.class) : falla(r, "firmar"))
                .map(arr -> {
                    Map<String, String> out = new HashMap<>();
                    arr.forEach(n -> {
                        String url = n.path("signedURL").asText(null);
                        if (url != null && !url.isBlank()) out.put(n.path("path").asText(), absoluta(url));
                    });
                    return out;
                })
                .onErrorMap(WebClientRequestException.class, e -> inaccesible());
    }

    /** URL pública (bucket `posts`). */
    public String publicObjectUrl(String bucket, String path) {
        return publicUrl + "/storage/v1/object/public/" + bucket + "/" + path;
    }

    private String absoluta(String signed) {
        return publicUrl + "/storage/v1" + (signed.startsWith("/") ? signed : "/" + signed);
    }

    private static ApiException inaccesible() {
        return ApiException.of(HttpStatus.BAD_GATEWAY, "supabase_inaccesible", "No se pudo contactar a Supabase Storage.");
    }

    private static <T> Mono<T> falla(org.springframework.web.reactive.function.client.ClientResponse r, String op) {
        return r.bodyToMono(String.class).defaultIfEmpty("").flatMap(b -> Mono.error(
                ApiException.of(HttpStatus.BAD_GATEWAY, "storage_error", "Storage falló al " + op + " (" + r.statusCode().value() + ")")));
    }
}
