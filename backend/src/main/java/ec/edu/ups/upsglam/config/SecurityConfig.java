package ec.edu.ups.upsglam.config;

import java.nio.charset.StandardCharsets;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/**
 * La identidad la valida Supabase Auth: el backend verifica la firma HS256 del JWT con el secreto del proyecto
 * (sin llamar a Auth en cada petición, de modo que la validación no bloquea ni añade latencia) y exige aud=authenticated.
 */
@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {
    @Bean
    SecurityWebFilterChain chain(ServerHttpSecurity http) {
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .authorizeExchange(a -> a
                        .pathMatchers("/api/auth/register", "/api/auth/login", "/api/auth/refresh", "/api/config").permitAll()
                        .pathMatchers("/actuator/health", "/actuator/health/**").permitAll()
                        .anyExchange().authenticated())
                .oauth2ResourceServer(o -> o.jwt(j -> { }).authenticationEntryPoint(entryPoint()))
                .exceptionHandling(e -> e.authenticationEntryPoint(entryPoint()).accessDeniedHandler(denied()))
                .build();
    }

    @Bean
    ReactiveJwtDecoder jwtDecoder(AppProperties p) {
        var key = new SecretKeySpec(p.supabase().jwtSecret().getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        NimbusReactiveJwtDecoder d = NimbusReactiveJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();
        OAuth2TokenValidator<Jwt> audiencia = jwt -> jwt.getAudience() != null && jwt.getAudience().contains("authenticated")
                ? OAuth2TokenValidatorResult.success()
                : OAuth2TokenValidatorResult.failure(new OAuth2Error("invalid_token", "audiencia inválida", null));
        d.setJwtValidator(new DelegatingOAuth2TokenValidator<>(JwtValidators.createDefault(), audiencia));
        return d;
    }

    private static ServerAuthenticationEntryPoint entryPoint() {
        return (ex, e) -> escribir(ex, HttpStatus.UNAUTHORIZED, "no_autenticado", "Falta el token o es inválido/expiró.");
    }

    private static ServerAccessDeniedHandler denied() {
        return (ex, e) -> escribir(ex, HttpStatus.FORBIDDEN, "prohibido", "No tienes permiso para esta operación.");
    }

    private static Mono<Void> escribir(ServerWebExchange ex, HttpStatus st, String code, String msg) {
        var res = ex.getResponse();
        res.setStatusCode(st);
        res.getHeaders().setContentType(MediaType.APPLICATION_JSON);
        String json = "{\"error\":{\"code\":\"" + code + "\",\"message\":\"" + msg + "\"}}";
        return res.writeWith(Mono.just(res.bufferFactory().wrap(json.getBytes(StandardCharsets.UTF_8))));
    }
}
