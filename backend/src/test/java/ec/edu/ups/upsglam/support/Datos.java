package ec.edu.ups.upsglam.support;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import ec.edu.ups.upsglam.config.AppProperties;
import java.time.Duration;
import java.util.Date;
import java.util.List;
import java.util.UUID;
import org.springframework.util.unit.DataSize;

/** Datos de prueba compartidos: propiedades, tokens firmados como Supabase y JSON de ejemplo. */
public final class Datos {
    public static final String JWT_SECRET = "super-secreto-de-pruebas-con-mas-de-32-caracteres-123456";
    public static final ObjectMapper JSON = new ObjectMapper();

    private Datos() {}

    public static AppProperties props() {
        return props(Duration.ofSeconds(180), DataSize.ofMegabytes(16), "http://localhost", "http://localhost");
    }

    public static AppProperties props(Duration jobTimeout, DataSize maxUpload, String supabaseUrl, String gpuUrl) {
        return new AppProperties(
                new AppProperties.Supabase(supabaseUrl, "http://pub.example", "anon-key", "service-key", JWT_SECRET),
                new AppProperties.Gpu(gpuUrl, Duration.ofSeconds(25), jobTimeout, "jpeg"),
                new AppProperties.Limits(maxUpload, Duration.ofHours(1), 20, 50));
    }

    /** Token HS256 como el que emite GoTrue: sub, aud=authenticated, role, email, exp. */
    public static String token(UUID usuario, String audiencia, Duration validez, String secreto, String email) {
        try {
            JWTClaimsSet.Builder c = new JWTClaimsSet.Builder().subject(usuario.toString()).claim("role", "authenticated")
                    .issueTime(new Date()).expirationTime(new Date(System.currentTimeMillis() + validez.toMillis()));
            if (audiencia != null) c.audience(audiencia);
            if (email != null) c.claim("email", email);
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), c.build());
            jwt.sign(new MACSigner(secreto.getBytes()));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String tokenValido(UUID usuario) {
        return token(usuario, "authenticated", Duration.ofHours(1), JWT_SECRET, "u@test.local");
    }

    public static JsonNode json(String texto) {
        try {
            return JSON.readTree(texto);
        } catch (Exception e) {
            throw new IllegalArgumentException(e);
        }
    }

    public static final String METRICAS_OK = """
            {"launched":true,"width":1200,"height":800,"block_x":256,"block_y":1,"grid_x":3750,"grid_y":1,"total_threads":960000,
             "kernel_ms":0.1055,"h2d_ms":1.2,"d2h_ms":1.5,"aux_ms":0.4,"queue_wait_ms":0.2,"encode_ms":12.0,"gpu_name":"RTX 3060",
             "kernels":["rgb_a_planos","upsGPU","planos_a_rgb"],"status":"DONE"}""";

    public static final String METRICAS_NO_LANZADO = """
            {"launched":false,"width":1200,"height":800,"block_x":null,"block_y":null,"grid_x":null,"grid_y":null,"total_threads":null,
             "kernel_ms":null,"queue_wait_ms":null,"status":"FAILED"}""";

    public static List<String> lista(String... xs) {
        return List.of(xs);
    }
}
