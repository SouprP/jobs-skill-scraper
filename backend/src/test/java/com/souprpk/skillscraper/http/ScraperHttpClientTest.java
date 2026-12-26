package com.souprpk.skillscraper.http;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import com.souprpk.skillscraper.proxy.ProxyNode;
import com.souprpk.skillscraper.proxy.RedisProxyPoolService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.GZIPOutputStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ScraperHttpClientTest {

    @Mock
    private RuntimeConfigService runtimeConfigService;

    @Mock
    private RedisProxyPoolService proxyPool;

    private ScraperHttpClient httpClient;
    private HttpServer server;
    private String baseUrl;

    @BeforeEach
    void setUp() throws IOException {
        httpClient = new ScraperHttpClient(runtimeConfigService, proxyPool, new HostRateLimiter());

        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.start();
        baseUrl = "http://127.0.0.1:" + server.getAddress().getPort();

        RuntimeScraperConfig cfg = RuntimeScraperConfig.builder()
                .proxyMode(ProxyMode.DIRECT)
                .minDelayMs(0L)
                .maxDelayMs(0L)
                .connectTimeoutMs(3000L)
                .readTimeoutMs(3000L)
                .maxRetries(2)
                .initialBackoffMs(50L)
                .build();

        lenient().when(runtimeConfigService.getConfig()).thenReturn(cfg);
    }

    @AfterEach
    void tearDown() {
        httpClient.shutdown();
        server.stop(0);
    }

    @Test
    void fetchTextForwardsExtraHeadersAndDecodesGzip() {
        AtomicReference<String> receivedOrigin = new AtomicReference<>();
        server.createContext("/gzip", exchange -> {
            receivedOrigin.set(exchange.getRequestHeaders().getFirst("Origin"));
            ByteArrayOutputStream baos = new ByteArrayOutputStream();
            try (GZIPOutputStream gos = new GZIPOutputStream(baos)) {
                gos.write("<html>Java Spring Boot</html>".getBytes(StandardCharsets.UTF_8));
            }
            byte[] compressed = baos.toByteArray();
            exchange.getResponseHeaders().add("Content-Encoding", "gzip");
            exchange.sendResponseHeaders(200, compressed.length);
            exchange.getResponseBody().write(compressed);
            exchange.close();
        });

        Optional<String> body = httpClient.fetchText("justjoinit", baseUrl + "/gzip", Map.of("Origin", "https://justjoin.it"));

        assertThat(body).contains("<html>Java Spring Boot</html>");
        assertThat(receivedOrigin.get()).isEqualTo("https://justjoin.it");
    }

    @Test
    void fetchTextRetriesOn429AndSucceeds() {
        AtomicInteger attempts = new AtomicInteger();
        server.createContext("/rate-limited", exchange -> {
            int count = attempts.incrementAndGet();
            if (count == 1) {
                exchange.getResponseHeaders().add("Retry-After", "1");
                exchange.sendResponseHeaders(429, -1);
                exchange.close();
            } else {
                byte[] resp = "ok-after-backoff".getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, resp.length);
                exchange.getResponseBody().write(resp);
                exchange.close();
            }
        });

        Optional<String> body = httpClient.fetchText("linkedin", baseUrl + "/rate-limited");

        assertThat(body).contains("ok-after-backoff");
        assertThat(attempts.get()).isEqualTo(2);
    }

    @Test
    void fetchTextReturnsEmptyOn404WithoutEvictingProxy() {
        server.createContext("/missing", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });

        Optional<String> body = httpClient.fetchText("linkedin", baseUrl + "/missing");

        assertThat(body).isEmpty();
        verify(proxyPool, never()).removeProxy(org.mockito.ArgumentMatchers.any());
    }

    @Test
    void fetchTextThrowsScrapeBlockedExceptionOnCloudflare403() {
        server.createContext("/blocked", exchange -> {
            byte[] resp = "<html><title>Just a moment...</title><div>cf-turnstile</div></html>"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(403, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });

        assertThatThrownBy(() -> httpClient.fetchText("linkedin", baseUrl + "/blocked"))
                .isInstanceOf(ScrapeBlockedException.class)
                .hasMessageContaining("403");
    }

    @Test
    void proxyPoolWithDirectFallbackFallsBackWhenProxyFails() {
        server.createContext("/direct-ok", exchange -> {
            byte[] resp = "direct-success".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });

        RuntimeScraperConfig cfg = RuntimeScraperConfig.builder()
                .proxyMode(ProxyMode.DIRECT)
                .sourceModes(Map.of(
                        "linkedin", ProxyMode.PROXIES,
                        "justjoinit", ProxyMode.DIRECT
                ))
                .minDelayMs(0L)
                .maxDelayMs(0L)
                .connectTimeoutMs(500L)
                .readTimeoutMs(1000L)
                .maxRetries(2)
                .initialBackoffMs(20L)
                .build();
        when(runtimeConfigService.getConfig()).thenReturn(cfg);

        // JustJoinIT is configured as DIRECT, so it bypasses the proxy pool completely
        Optional<String> directSiteBody = httpClient.fetchText("justjoinit", baseUrl + "/direct-ok");
        assertThat(directSiteBody).contains("direct-success");
        verify(proxyPool, never()).getRandomAvailableProxy();

        ProxyNode deadProxy = new ProxyNode("127.0.0.1", 1);
        when(proxyPool.getRandomAvailableProxy())
                .thenReturn(Optional.of(deadProxy))
                .thenReturn(Optional.empty());

        Optional<String> body = httpClient.fetchText("linkedin", baseUrl + "/direct-ok");

        assertThat(body).contains("direct-success");
        verify(proxyPool).removeProxy(deadProxy);
    }

    @Test
    void postJsonPreservesExplicitJsonHeaders() {
        AtomicReference<String> receivedAccept = new AtomicReference<>();
        AtomicReference<String> receivedContentType = new AtomicReference<>();
        AtomicReference<String> receivedOrigin = new AtomicReference<>();
        AtomicReference<String> receivedBody = new AtomicReference<>();

        server.createContext("/api/search", exchange -> {
            receivedAccept.set(exchange.getRequestHeaders().getFirst("Accept"));
            receivedContentType.set(exchange.getRequestHeaders().getFirst("Content-Type"));
            receivedOrigin.set(exchange.getRequestHeaders().getFirst("Origin"));
            receivedBody.set(new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8));
            byte[] resp = "{\"postings\":[]}".getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json");
            exchange.sendResponseHeaders(200, resp.length);
            exchange.getResponseBody().write(resp);
            exchange.close();
        });

        Optional<String> resp = httpClient.postJson(
                "nofluffjobs",
                baseUrl + "/api/search",
                "{\"page\":1}",
                Map.of("Origin", "https://nofluffjobs.com")
        );

        assertThat(resp).contains("{\"postings\":[]}");
        assertThat(receivedAccept.get()).isEqualTo("application/json");
        assertThat(receivedContentType.get()).contains("application/json");
        assertThat(receivedOrigin.get()).isEqualTo("https://nofluffjobs.com");
        assertThat(receivedBody.get()).isEqualTo("{\"page\":1}");
    }
}
