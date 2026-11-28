package ec.edu.ups.upsglam.config;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * Añade `X-Instance` (nombre del contenedor/réplica) a TODAS las respuestas, también a las 401. Permite comprobar desde fuera
 * el reparto del balanceador y que cualquier réplica atiende las consultas de un trabajo que otra aceptó.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class InstanceHeaderFilter implements WebFilter {
    private final String instancia = System.getenv().getOrDefault("HOSTNAME", "local");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        exchange.getResponse().beforeCommit(() -> {
            exchange.getResponse().getHeaders().set("X-Instance", instancia);
            return Mono.empty();
        });
        return chain.filter(exchange);
    }
}
