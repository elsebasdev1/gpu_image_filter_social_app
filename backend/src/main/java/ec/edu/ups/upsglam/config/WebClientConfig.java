package ec.edu.ups.upsglam.config;

import io.netty.channel.ChannelOption;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.reactive.ReactorClientHttpConnector;
import org.springframework.web.reactive.function.client.ExchangeStrategies;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.netty.http.client.HttpClient;
import reactor.netty.resources.ConnectionProvider;

/** Dos clientes no bloqueantes con pools propios: Supabase (Auth/Storage) y servicio GPU. */
@Configuration
public class WebClientConfig {

    private static final ExchangeStrategies GRANDES = ExchangeStrategies.builder()
            .codecs(c -> c.defaultCodecs().maxInMemorySize(64 * 1024 * 1024)).build();

    @Bean
    WebClient supabaseWebClient(AppProperties p) {
        ConnectionProvider pool = ConnectionProvider.builder("supabase").maxConnections(200)
                .pendingAcquireMaxCount(2000).pendingAcquireTimeout(Duration.ofSeconds(30)).build();
        HttpClient http = HttpClient.create(pool).option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 5000)
                .responseTimeout(Duration.ofSeconds(60));
        return WebClient.builder().baseUrl(p.supabase().url()).exchangeStrategies(GRANDES)
                .clientConnector(new ReactorClientHttpConnector(http)).build();
    }

    @Bean
    WebClient gpuWebClient(AppProperties p) {
        ConnectionProvider pool = ConnectionProvider.builder("gpu").maxConnections(200)
                .pendingAcquireMaxCount(2000).pendingAcquireTimeout(Duration.ofSeconds(30)).build();
        // la respuesta puede retenerse hasta `long-poll` (espera larga), así que el timeout lo supera con holgura
        HttpClient http = HttpClient.create(pool).option(ChannelOption.CONNECT_TIMEOUT_MILLIS, 3000)
                .responseTimeout(p.gpu().longPoll().plusSeconds(20));
        return WebClient.builder().baseUrl(p.gpu().url()).exchangeStrategies(GRANDES)
                .clientConnector(new ReactorClientHttpConnector(http)).build();
    }
}
