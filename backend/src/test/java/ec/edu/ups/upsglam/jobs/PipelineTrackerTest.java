package ec.edu.ups.upsglam.jobs;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;

/** El apagado ordenado de una réplica espera a los procesamientos en vuelo (y no se queda esperando para siempre). */
class PipelineTrackerTest {
    @Test
    void cuentaLosPipelinesMientrasCorrenYLosLibera() {
        PipelineTracker t = new PipelineTracker();
        Sinks.Empty<Void> a = Sinks.empty(), b = Sinks.empty();
        t.rastrear(a.asMono()).subscribe();
        Disposable d = t.rastrear(b.asMono()).subscribe();
        assertThat(t.enVuelo()).isEqualTo(2);
        a.tryEmitEmpty();
        assertThat(t.enVuelo()).isEqualTo(1);
        d.dispose();   // cancelar (p. ej. por timeout) también libera
        assertThat(t.enVuelo()).isZero();
    }

    @Test
    void tambienSeLiberaCuandoElPipelineFalla() {
        PipelineTracker t = new PipelineTracker();
        t.rastrear(Mono.error(new IllegalStateException("x"))).onErrorResume(e -> Mono.empty()).subscribe();
        assertThat(t.enVuelo()).isZero();
    }

    @Test
    void elApagadoEsperaAQueTerminenLosPendientes() throws Exception {
        PipelineTracker t = new PipelineTracker(Duration.ofSeconds(5));
        t.start();
        Sinks.Empty<Void> pendiente = Sinks.empty();
        t.rastrear(pendiente.asMono()).subscribe();
        CountDownLatch cerrado = new CountDownLatch(1);
        long t0 = System.nanoTime();
        t.stop(cerrado::countDown);
        assertThat(cerrado.await(300, TimeUnit.MILLISECONDS)).isFalse();   // sigue esperando mientras haya un procesamiento en vuelo
        pendiente.tryEmitEmpty();
        assertThat(cerrado.await(2, TimeUnit.SECONDS)).isTrue();            // en cuanto termina, el apagado continúa
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isLessThan(Duration.ofSeconds(3));
        assertThat(t.isRunning()).isFalse();
    }

    @Test
    void sinPendientesElApagadoEsInmediato() throws Exception {
        PipelineTracker t = new PipelineTracker(Duration.ofSeconds(5));
        CountDownLatch cerrado = new CountDownLatch(1);
        t.stop(cerrado::countDown);
        assertThat(cerrado.await(500, TimeUnit.MILLISECONDS)).isTrue();
    }

    @Test
    void siUnoNuncaTerminaElApagadoSeRindeAlVencerElLimite() throws Exception {
        PipelineTracker t = new PipelineTracker(Duration.ofMillis(300));
        t.rastrear(Mono.never()).subscribe();
        CountDownLatch cerrado = new CountDownLatch(1);
        long t0 = System.nanoTime();
        t.stop(cerrado::countDown);
        assertThat(cerrado.await(3, TimeUnit.SECONDS)).isTrue();
        assertThat(Duration.ofNanos(System.nanoTime() - t0)).isBetween(Duration.ofMillis(250), Duration.ofSeconds(2));   // no bloquea el apagado indefinidamente
    }

    @Test
    void seDetieneDespuesDelServidorWeb() {
        assertThat(new PipelineTracker().getPhase()).isLessThan(Integer.MAX_VALUE - 1024);   // fase del servidor web: se detiene primero (fases altas primero)
    }
}
