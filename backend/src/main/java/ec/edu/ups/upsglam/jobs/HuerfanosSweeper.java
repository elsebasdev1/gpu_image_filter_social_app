package ec.edu.ups.upsglam.jobs;

import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

/** Cada minuto marca como FAILED los trabajos sin terminar pasado el tiempo máximo (réplica caída, reinicio). */
@Component
class HuerfanosSweeper implements ApplicationRunner {
    private static final Logger log = LoggerFactory.getLogger(HuerfanosSweeper.class);
    private final JobService jobs;

    HuerfanosSweeper(JobService jobs) {
        this.jobs = jobs;
    }

    @Override
    public void run(ApplicationArguments args) {
        Flux.interval(Duration.ofSeconds(20), Duration.ofSeconds(60)).concatMap(i -> jobs.barrerHuerfanos()
                        .doOnNext(n -> { if (n > 0) log.warn("{} trabajo(s) huérfano(s) marcados FAILED", n); })
                        .onErrorResume(e -> { log.error("barrido de huérfanos falló", e); return reactor.core.publisher.Mono.empty(); }))
                .subscribe();
    }
}
