package ec.edu.ups.upsglam.jobs;

import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.common.Usuario;
import ec.edu.ups.upsglam.config.AppProperties;
import ec.edu.ups.upsglam.jobs.JobDtos.JobDto;
import ec.edu.ups.upsglam.jobs.JobDtos.Pagina;
import java.net.URI;
import java.util.UUID;
import org.springframework.core.io.buffer.DataBufferUtils;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.codec.multipart.FilePart;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;

@RestController
public class JobController {
    private final JobService jobs;
    private final long maxBytes;

    public JobController(JobService jobs, AppProperties props) {
        this.jobs = jobs;
        this.maxBytes = props.limits().maxUpload().toBytes();
    }

    /**
     * Crea un procesamiento. Responde 202 en cuanto la GPU acepta el trabajo (el flujo sigue desacoplado) y la app consulta
     * GET /api/jobs/{id}. Con la cabecera Idempotency-Key, reenviar la misma solicitud devuelve el mismo trabajo (200)
     * en lugar de procesarlo otra vez: evita envíos duplicados accidentales.
     */
    @PostMapping(path = "/api/jobs", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Mono<ResponseEntity<JobDto>> crear(@AuthenticationPrincipal Jwt jwt,
                                              @RequestPart(value = "image", required = false) FilePart image,
                                              @RequestPart(value = "sourcePostId", required = false) String sourcePostId,
                                              @RequestPart("filter") String filter,
                                              @RequestPart(value = "params", required = false) String params,
                                              @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey) {
        UUID user = Usuario.id(jwt);
        boolean remix = sourcePostId != null && !sourcePostId.isBlank();
        if (image != null && remix)
            return Mono.error(ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "origen_ambiguo", "Envía 'image' o 'sourcePostId', no los dos."));
        if (image == null && !remix)
            return Mono.error(ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "entrada_invalida", "Falta la imagen ('image') o la publicación a remixear ('sourcePostId')."));
        final UUID origen;
        try {
            origen = remix ? UUID.fromString(sourcePostId.trim()) : null;
        } catch (IllegalArgumentException e) {
            return Mono.error(ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "post_invalido", "sourcePostId debe ser un UUID."));
        }
        Mono<JobService.Enviado> enviado = remix
                ? jobs.enviarDesdePost(user, origen, filter.trim(), params, idempotencyKey)
                : DataBufferUtils.join(image.content(), (int) maxBytes).map(buf -> {
                    byte[] b = new byte[buf.readableByteCount()];
                    buf.read(b);
                    DataBufferUtils.release(buf);
                    return b;
                }).flatMap(bytes -> jobs.enviar(user, bytes, filter.trim(), params, idempotencyKey));
        return enviado.map(e -> {
            HttpStatus st = e.repetido() ? HttpStatus.OK : HttpStatus.ACCEPTED;
            return ResponseEntity.status(st).location(URI.create("/api/jobs/" + e.job().id())).body(e.job());
        });
    }

    @GetMapping("/api/jobs/{id}")
    public Mono<JobDto> detalle(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        return jobs.detalle(id, Usuario.id(jwt));
    }

    /** Historial del usuario autenticado: imágenes originales, resultados, filtro, estado y métricas. */
    @GetMapping({"/api/jobs", "/api/me/history"})
    public Mono<Pagina> historial(@AuthenticationPrincipal Jwt jwt, @RequestParam(required = false) String cursor,
                                  @RequestParam(required = false) Integer limit) {
        return jobs.historial(Usuario.id(jwt), cursor, limit);
    }
}
