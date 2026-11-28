package ec.edu.ups.upsglam.filters;

import ec.edu.ups.upsglam.filters.FilterRepository.Filtro;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Flux;

/** Catálogo de los 6 filtros/efectos (tabla `filters`); la app arma la pantalla de parámetros con `params`. */
@RestController
@RequestMapping("/api/filters")
public class FilterController {
    private final FilterRepository repo;

    public FilterController(FilterRepository repo) {
        this.repo = repo;
    }

    @GetMapping
    public Flux<Filtro> listar() {
        return repo.habilitados();
    }
}
