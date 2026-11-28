package ec.edu.ups.upsglam.supabase;

import com.fasterxml.jackson.databind.JsonNode;
import ec.edu.ups.upsglam.common.ApiException;
import ec.edu.ups.upsglam.config.AppProperties;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.ClientResponse;
import org.springframework.web.reactive.function.client.WebClient;
import org.springframework.web.reactive.function.client.WebClientRequestException;
import reactor.core.publisher.Mono;

/** Cliente no bloqueante de Supabase Auth (GoTrue). Las contraseñas solo viajan hacia Supabase: nunca se guardan aquí. */
@Component
public class SupabaseAuthClient {
    private final WebClient http;
    private final String anonKey;

    public SupabaseAuthClient(WebClient supabaseWebClient, AppProperties p) {
        this.http = supabaseWebClient;
        this.anonKey = p.supabase().anonKey();
    }

    public Mono<JsonNode> signUp(String email, String password, String username, String displayName) {
        Map<String, Object> data = new java.util.HashMap<>();
        if (username != null && !username.isBlank()) data.put("username", username);
        if (displayName != null && !displayName.isBlank()) data.put("display_name", displayName);
        return post("/auth/v1/signup", Map.of("email", email, "password", password, "data", data));
    }

    public Mono<JsonNode> signIn(String email, String password) {
        return post("/auth/v1/token?grant_type=password", Map.of("email", email, "password", password));
    }

    public Mono<JsonNode> refresh(String refreshToken) {
        return post("/auth/v1/token?grant_type=refresh_token", Map.of("refresh_token", refreshToken));
    }

    public Mono<Void> signOut(String accessToken) {
        return http.post().uri("/auth/v1/logout").header("apikey", anonKey)
                .header("Authorization", "Bearer " + accessToken)
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.releaseBody() : errorDe(r).flatMap(Mono::error))
                .onErrorMap(WebClientRequestException.class, e -> inaccesible(e));
    }

    private Mono<JsonNode> post(String uri, Object body) {
        return http.post().uri(uri).header("apikey", anonKey).contentType(MediaType.APPLICATION_JSON).bodyValue(body)
                .exchangeToMono(r -> r.statusCode().is2xxSuccessful() ? r.bodyToMono(JsonNode.class)
                        : errorDe(r).flatMap(Mono::error))
                .onErrorMap(WebClientRequestException.class, e -> inaccesible(e));
    }

    private static ApiException inaccesible(Throwable e) {
        return ApiException.of(HttpStatus.BAD_GATEWAY, "supabase_inaccesible", "No se pudo contactar a Supabase Auth.");
    }

    /** Traduce los errores de GoTrue ({error_code,msg}) a códigos propios y estables. */
    private static Mono<ApiException> errorDe(ClientResponse r) {
        return r.bodyToMono(JsonNode.class).defaultIfEmpty(com.fasterxml.jackson.databind.node.NullNode.getInstance()).map(j -> {
            String gc = j.path("error_code").asText(j.path("error").asText(""));
            String msg = j.path("msg").asText(j.path("error_description").asText(j.path("message").asText("Error de autenticación.")));
            return switch (gc) {
                case "invalid_credentials" -> ApiException.of(HttpStatus.UNAUTHORIZED, "credenciales_invalidas", "Correo o contraseña incorrectos.");
                case "user_already_exists", "email_exists" -> ApiException.of(HttpStatus.CONFLICT, "usuario_existente", "Ya existe una cuenta con ese correo.");
                case "weak_password" -> ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "password_debil", msg);
                case "validation_failed", "email_address_invalid" -> ApiException.of(HttpStatus.UNPROCESSABLE_ENTITY, "validacion", msg);
                case "refresh_token_not_found", "refresh_token_already_used", "session_not_found" ->
                        ApiException.of(HttpStatus.UNAUTHORIZED, "sesion_invalida", "La sesión ya no es válida; inicia sesión de nuevo.");
                case "over_request_rate_limit", "over_email_send_rate_limit" ->
                        new ApiException(HttpStatus.TOO_MANY_REQUESTS, "demasiados_intentos", "Demasiados intentos; espera un momento.", Map.of("Retry-After", "10"));
                default -> r.statusCode().is4xxClientError()
                        ? new ApiException(r.statusCode(), "auth_error", msg)
                        : ApiException.of(HttpStatus.BAD_GATEWAY, "supabase_error", "Supabase Auth no pudo atender la solicitud.");
            };
        });
    }
}
