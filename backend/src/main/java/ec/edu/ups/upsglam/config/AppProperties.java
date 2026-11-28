package ec.edu.ups.upsglam.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.util.unit.DataSize;

@ConfigurationProperties(prefix = "upsglam")
public record AppProperties(Supabase supabase, Gpu gpu, Limits limits) {

    public record Supabase(String url, String publicUrl, String anonKey, String serviceKey, String jwtSecret) {}

    public record Gpu(String url, Duration longPoll, Duration jobTimeout, String output) {}

    public record Limits(DataSize maxUpload, Duration signedUrlTtl, int defaultPageSize, int maxPageSize) {}
}
