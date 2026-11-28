package ec.edu.ups.upsglam.web;

import ec.edu.ups.upsglam.config.AppProperties;
import ec.edu.ups.upsglam.config.SecurityConfig;
import ec.edu.ups.upsglam.filters.FilterRepository;
import ec.edu.ups.upsglam.jobs.JobService;
import ec.edu.ups.upsglam.profile.AvatarService;
import ec.edu.ups.upsglam.profile.ProfileRepository;
import ec.edu.ups.upsglam.social.SocialService;
import ec.edu.ups.upsglam.supabase.SupabaseAuthClient;
import ec.edu.ups.upsglam.support.Datos;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.autoconfigure.web.reactive.WebFluxTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Base de las pruebas de la capa web: controladores reales + SecurityConfig real (el JWT se valida de verdad con un
 * token firmado como Supabase) y los servicios simulados. Límite de subida: 1 KB para poder probar el 413.
 */
@WebFluxTest
@Import(SecurityConfig.class)
@EnableConfigurationProperties(AppProperties.class)
@TestPropertySource(properties = {
        "upsglam.supabase.url=http://supabase", "upsglam.supabase.public-url=http://pub", "upsglam.supabase.anon-key=anon",
        "upsglam.supabase.service-key=svc", "upsglam.supabase.jwt-secret=" + Datos.JWT_SECRET,
        "upsglam.gpu.url=http://gpu", "upsglam.gpu.long-poll=25s", "upsglam.gpu.job-timeout=180s", "upsglam.gpu.output=jpeg",
        "upsglam.limits.max-upload=1KB", "upsglam.limits.signed-url-ttl=1h", "upsglam.limits.default-page-size=20",
        "upsglam.limits.max-page-size=50"})
abstract class WebSliceTest {
    static final UUID USER = UUID.fromString("22222222-2222-4222-8222-222222222222");

    @Autowired WebTestClient web;
    @MockitoBean JobService jobs;
    @MockitoBean SupabaseAuthClient auth;
    @MockitoBean ProfileRepository profiles;
    @MockitoBean FilterRepository filters;
    @MockitoBean SocialService social;
    @MockitoBean AvatarService avatars;

    String bearer() {
        return "Bearer " + Datos.tokenValido(USER);
    }
}
