package ec.edu.ups.upsglam.filters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/** Catálogo de los 6 filtros/efectos (tabla `filters`); la app arma la pantalla de parámetros con `params`. */
@RestController
@RequestMapping("/api/filters")
public class FilterController {
    public record FiltroDto(String code, String name, String description, String kind, JsonNode params) {}

    private final DatabaseClient db;
    private final ObjectMapper json;

    public FilterController(DatabaseClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    @GetMapping
    public Flux<FiltroDto> listar() {
        return db.sql("select code, name, description, kind::text as kind, params_schema::text as params from filters where enabled order by sort_order")
                .map(r -> {
                    try {
                        return new FiltroDto(r.get("code", String.class), r.get("name", String.class), r.get("description", String.class),
                                r.get("kind", String.class), json.readTree(r.get("params", String.class)));
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }).all();
    }

}
