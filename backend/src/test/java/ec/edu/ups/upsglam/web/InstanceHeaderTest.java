package ec.edu.ups.upsglam.web;

import org.junit.jupiter.api.Test;

class InstanceHeaderTest extends WebSliceTest {
    @Test
    void todaRespuestaIdentificaALaReplicaIncluidosLosErrores() {
        web.get().uri("/api/me").exchange().expectStatus().isUnauthorized().expectHeader().exists("X-Instance");   // 401
        web.get().uri("/api/jobs/no-es-uuid").header("Authorization", bearer()).exchange().expectStatus().is4xxClientError().expectHeader().exists("X-Instance");   // 422
        web.post().uri("/api/auth/login").exchange().expectStatus().is4xxClientError().expectHeader().exists("X-Instance");
    }
}
