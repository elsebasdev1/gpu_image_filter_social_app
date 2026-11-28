package ec.edu.ups.upsglam.social;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.edu.ups.upsglam.common.ApiException;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class CursorTest {
    @Test
    void ciclaSinPerderPrecisionDeMicrosegundos() {
        Cursor c = new Cursor(OffsetDateTime.parse("2026-11-28T20:45:03.968944Z"), UUID.randomUUID());
        assertThat(Cursor.decodificar(c.codificar())).isEqualTo(c);
    }

    @Test
    void esBase64UrlSinRellenoYOpaco() {
        String t = new Cursor(OffsetDateTime.parse("2026-11-28T20:00:00Z"), UUID.randomUUID()).codificar();
        assertThat(t).matches("[A-Za-z0-9_-]+");   // seguro en una URL, sin '=' ni '+' ni '/'
        assertThat(t).doesNotContain("2026");        // no expone el formato interno
    }

    @Test
    void nuloOVacioEsLaPrimeraPagina() {
        assertThat(Cursor.decodificar(null)).isNull();
        assertThat(Cursor.decodificar("")).isNull();
        assertThat(Cursor.decodificar("   ")).isNull();
    }

    @ParameterizedTest
    @ValueSource(strings = {"esto-no-es-un-cursor", "!!!", "YWJj", "MjAyNi0xMS0yOFQyMDowMDowMFp8bm8tdXVpZA", "bm8tdGllbmUtc2VwYXJhZG9y"})
    void cursoresMalFormadosSonErrorDelCliente(String malo) {
        assertThatThrownBy(() -> Cursor.decodificar(malo)).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.status().value()).isEqualTo(422);
            assertThat(e.code()).isEqualTo("cursor_invalido");
        });
    }

    @Test
    void fechaInvalidaOUuidInvalidoSeRechazan() {
        String f = Base64.getUrlEncoder().withoutPadding().encodeToString("ayer|".concat(UUID.randomUUID().toString()).getBytes(StandardCharsets.UTF_8));
        String u = Base64.getUrlEncoder().withoutPadding().encodeToString("2026-11-28T20:00:00Z|x".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> Cursor.decodificar(f)).isInstanceOf(ApiException.class);
        assertThatThrownBy(() -> Cursor.decodificar(u)).isInstanceOf(ApiException.class);
    }
}
