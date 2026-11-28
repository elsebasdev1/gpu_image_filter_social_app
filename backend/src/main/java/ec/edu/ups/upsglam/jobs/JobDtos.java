package ec.edu.ups.upsglam.jobs;

import com.fasterxml.jackson.databind.JsonNode;
import java.time.OffsetDateTime;
import java.util.UUID;

public final class JobDtos {
    private JobDtos() {}

    public record ErrorDto(String code, String message) {}

    /** Métricas GPU del procesamiento. Si `launched` es false, los campos de lanzamiento son null (no disponibles). */
    public record MetricasDto(boolean launched, Integer width, Integer height, Integer blockX, Integer blockY, Integer gridX,
                              Integer gridY, Long totalThreads, Double kernelMs, Double h2dMs, Double d2hMs, Double auxMs,
                              Double queueWaitMs, Double encodeMs, String gpuName, String kernels, String unit) {}

    public record JobDto(UUID id, String status, String filter, JsonNode params, OffsetDateTime createdAt, OffsetDateTime startedAt,
                         OffsetDateTime finishedAt, ErrorDto error, String originalUrl, String resultUrl, MetricasDto metrics) {}

    public record Pagina(java.util.List<JobDto> items, String nextCursor) {}
}
