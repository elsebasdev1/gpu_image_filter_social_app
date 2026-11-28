package ec.edu.ups.upsglam.web;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

import ec.edu.ups.upsglam.filters.FilterRepository.Filtro;
import ec.edu.ups.upsglam.profile.ProfileRepository.Perfil;
import ec.edu.ups.upsglam.support.Datos;
import java.time.OffsetDateTime;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

class ProfileAndFiltersControllerTest extends WebSliceTest {
    Perfil perfil(String bio) {
        return new Perfil(USER, "ana_01", "Ana", bio, null, OffsetDateTime.parse("2026-11-28T20:00:00Z"));
    }

    @Test
    void meDevuelveElPerfilDelUsuarioDelTokenConSuCorreo() {
        when(profiles.find(USER)).thenReturn(Mono.just(perfil("hola")));
        web.get().uri("/api/me").header("Authorization", bearer()).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.id").isEqualTo(USER.toString()).jsonPath("$.email").isEqualTo("u@test.local")
                .jsonPath("$.username").isEqualTo("ana_01").jsonPath("$.displayName").isEqualTo("Ana").jsonPath("$.bio").isEqualTo("hola")
                .jsonPath("$.avatarPath").doesNotExist();
        verify(profiles).find(USER);   // el id sale del token, no de un parámetro manipulable
    }

    @Test
    void meSinPerfilEs404() {
        when(profiles.find(USER)).thenReturn(Mono.empty());
        web.get().uri("/api/me").header("Authorization", bearer()).exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.error.code").isEqualTo("perfil_no_encontrado");
    }

    @Test
    void patchActualizaSoloLosCamposEnviados() {
        when(profiles.update(eq(USER), any(), any())).thenReturn(Mono.just(perfil("nueva bio")));
        web.patch().uri("/api/me").header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"bio\":\"nueva bio\"}").exchange().expectStatus().isOk().expectBody().jsonPath("$.bio").isEqualTo("nueva bio");
        verify(profiles).update(USER, null, "nueva bio");
    }

    @Test
    void patchValidaLongitudes() {
        for (String malo : new String[]{"{\"bio\":\"" + "b".repeat(201) + "\"}", "{\"displayName\":\"" + "n".repeat(61) + "\"}"}) {
            web.patch().uri("/api/me").header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON).bodyValue(malo)
                    .exchange().expectStatus().isEqualTo(422).expectBody().jsonPath("$.error.code").isEqualTo("validacion");
        }
        verify(profiles, never()).update(any(), any(), any());
    }

    @Test
    void patchNoPermiteCambiarElIdAjeno() {
        when(profiles.update(eq(USER), any(), any())).thenReturn(Mono.just(perfil("x")));
        web.patch().uri("/api/me").header("Authorization", bearer()).contentType(MediaType.APPLICATION_JSON)
                .bodyValue("{\"id\":\"99999999-9999-4999-8999-999999999999\",\"bio\":\"x\"}").exchange().expectStatus().isOk();
        verify(profiles).update(eq(USER), any(), any());   // siempre el usuario del token
    }

    @Test
    void catalogoDevuelveLosFiltrosConSusParametros() {
        when(filters.habilitados()).thenReturn(Flux.just(
                new Filtro("media", "Suavizado", "Box blur", "convolution", Datos.json("{\"mask\":{\"type\":\"enum\",\"values\":[3,9,21],\"default\":3}}")),
                new Filtro("ups", "Efecto UPS", "Composición", "composition", Datos.json("{\"intensity\":{\"type\":\"range\"}}"))));
        web.get().uri("/api/filters").header("Authorization", bearer()).exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.length()").isEqualTo(2).jsonPath("$[0].code").isEqualTo("media").jsonPath("$[0].kind").isEqualTo("convolution")
                .jsonPath("$[0].params.mask.values[1]").isEqualTo(9).jsonPath("$[1].kind").isEqualTo("composition");
    }
}
