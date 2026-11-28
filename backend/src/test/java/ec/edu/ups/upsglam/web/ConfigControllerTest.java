package ec.edu.ups.upsglam.web;

import org.junit.jupiter.api.Test;

class ConfigControllerTest extends WebSliceTest {
    @Test
    void esPublicaYEntregaLoQueLaAppNecesitaSinSecretos() {
        web.get().uri("/api/config").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.supabase.url").isEqualTo("http://pub")
                .jsonPath("$.supabase.anonKey").isEqualTo("anon")
                .jsonPath("$.supabase.realtimeUrl").isEqualTo("ws://pub/realtime/v1/websocket")
                .jsonPath("$.images.maxLongSidePx").isEqualTo(1920)
                .jsonPath("$.images.jpegQuality").isEqualTo(85)
                .jsonPath("$.images.maxUploadBytes").isEqualTo(1024)       // 1 KB en las pruebas de la capa web
                .jsonPath("$.images.accepted.length()").isEqualTo(3)
                .jsonPath("$.limits.captionMax").isEqualTo(500)
                .jsonPath("$.processing.timeoutSeconds").isEqualTo(180);
    }

    @Test
    void nuncaExponeSecretosDeServidor() {
        String cuerpo = new String(web.get().uri("/api/config").exchange().expectBody().returnResult().getResponseBody());
        org.assertj.core.api.Assertions.assertThat(cuerpo).doesNotContain("svc").doesNotContain("service").doesNotContain("secret").doesNotContain("password");
    }
}
