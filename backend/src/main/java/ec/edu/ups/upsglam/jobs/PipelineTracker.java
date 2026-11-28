package ec.edu.ups.upsglam.jobs;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicInteger;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

/**
 * Cuenta los procesamientos en vuelo de ESTA réplica (el flujo GPU -> Storage -> BD corre desacoplado de la petición HTTP).
 * En un apagado ordenado (`docker stop`, redespliegue, `--scale` a la baja) el servidor HTTP deja de aceptar peticiones y,
 * DESPUÉS, este componente espera a que terminen los pipelines pendientes (hasta `espera`) antes de cerrar el contexto.
 * Sin esto, el JVM cancelaría trabajos ya aceptados y quedarían PENDING hasta el barrido de huérfanos.
 * Un `kill -9` o la caída del equipo no se pueden proteger así: ese caso lo cubre el barrido de huérfanos.
 */
@Component
public class PipelineTracker implements SmartLifecycle {
    private static final Logger log = LoggerFactory.getLogger(PipelineTracker.class);

    private final AtomicInteger enVuelo = new AtomicInteger();
    private final Duration espera;
    private volatile boolean activo;

    public PipelineTracker() {
        this(Duration.ofSeconds(30));
    }

    public PipelineTracker(Duration espera) {
        this.espera = espera;
    }

    /** Envuelve un pipeline para contarlo mientras dure su ejecución (hasta que termine, falle o se cancele). */
    public <T> Mono<T> rastrear(Mono<T> pipeline) {
        return pipeline.doOnSubscribe(s -> enVuelo.incrementAndGet()).doFinally(s -> enVuelo.decrementAndGet());
    }

    public int enVuelo() {
        return enVuelo.get();
    }

    @Override
    public void start() {
        activo = true;
    }

    @Override
    public boolean isRunning() {
        return activo;
    }

    /** Se detiene DESPUÉS del servidor web (fase baja): ya no entran peticiones nuevas, solo se espera a las pendientes. */
    @Override
    public int getPhase() {
        return 1000;
    }

    @Override
    public void stop(Runnable callback) {
        Thread t = new Thread(() -> {
            long limite = System.nanoTime() + espera.toNanos();
            int inicial = enVuelo.get();
            if (inicial > 0) log.info("apagado ordenado: esperando {} procesamiento(s) en vuelo (máx. {} s)", inicial, espera.toSeconds());
            while (enVuelo.get() > 0 && System.nanoTime() < limite) {
                try {
                    Thread.sleep(50);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            if (enVuelo.get() > 0) log.warn("apagado con {} procesamiento(s) sin terminar; el barrido de huérfanos los marcará FAILED", enVuelo.get());
            activo = false;
            callback.run();
        }, "pipeline-tracker-stop");
        t.setDaemon(true);
        t.start();
    }

    @Override
    public void stop() {
        stop(() -> { });
    }
}
