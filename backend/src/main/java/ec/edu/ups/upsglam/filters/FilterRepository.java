package ec.edu.ups.upsglam.filters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Repository;
import reactor.core.publisher.Flux;

@Repository
public class FilterRepository {
    public record Filtro(String code, String name, String description, String kind, JsonNode params) {}

    private final DatabaseClient db;
    private final ObjectMapper json;

    public FilterRepository(DatabaseClient db, ObjectMapper json) {
        this.db = db;
        this.json = json;
    }

    public Flux<Filtro> habilitados() {
        return db.sql("select code, name, description, kind::text as kind, params_schema::text as params from filters where enabled order by sort_order")
                .map(r -> {
                    try {
                        return new Filtro(r.get("code", String.class), r.get("name", String.class), r.get("description", String.class),
                                r.get("kind", String.class), json.readTree(r.get("params", String.class)));
                    } catch (Exception e) {
                        throw new IllegalStateException("params_schema inválido en filters", e);
                    }
                }).all();
    }
}
