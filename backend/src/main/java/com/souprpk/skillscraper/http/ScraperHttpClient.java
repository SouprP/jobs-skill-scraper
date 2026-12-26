package com.souprpk.skillscraper.http;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import com.souprpk.skillscraper.proxy.ProxyNode;
import com.souprpk.skillscraper.proxy.RedisProxyPoolService;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.net.Authenticator;
import java.net.InetSocketAddress;
import java.net.PasswordAuthentication;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.zip.GZIPInputStream;

/**
 * Shared HTTP transport for all scrapers with per-source proxy routing, automatic direct fallback,
 * per-host rate limiting, gzip decoding, retry/backoff on 429/5xx, and dead-proxy eviction.
 */
@Slf4j
@Component
public class ScraperHttpClient {

    private static final String DEFAULT_USER_AGENT =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36";

    private static final List<String> ANTI_BOT_MARKERS = List.of(
            "cf-browser-verification",
            "challenge-platform",
            "cf-turnstile",
            "just a moment...",
            "attention required! | cloudflare",
            "checking if the site connection is secure",
            "verify you are human"
    );

    private static final List<String> AUTH_WALL_MARKERS = List.of(
            "/authwall",
            "authwall-join-form",
            "sign in to view more jobs"
    );

    private final RuntimeConfigService runtimeConfigService;
    private final RedisProxyPoolService proxyPool;
    private final HostRateLimiter rateLimiter;
    private final HttpClient directClient;

    public ScraperHttpClient(
            RuntimeConfigService runtimeConfigService,
            RedisProxyPoolService proxyPool,
            HostRateLimiter rateLimiter
    ) {
        this.runtimeConfigService = runtimeConfigService;
        this.proxyPool = proxyPool;
        this.rateLimiter = rateLimiter;
        this.directClient = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @PreDestroy
    public void shutdown() {
        directClient.close();
    }

    /**
     * Performs a GET request for {@code sourceKey} with default browser-like headers.
     *
     * @param sourceKey board key used to resolve per-source proxy mode
     * @param url       target URL
     * @return decoded response body, or {@link Optional#empty()} on 404/410 or exhausted retries
     */
    public Optional<String> fetchText(String sourceKey, String url) {
        return fetchText(sourceKey, url, Map.of());
    }

    /**
     * Performs a GET request with additional custom headers (e.g. {@code Origin}, {@code Referer}).
     *
     * @param sourceKey    board key used to resolve per-source proxy mode
     * @param url          target URL
     * @param extraHeaders additional HTTP headers overriding defaults
     * @return decoded response body, or {@link Optional#empty()} when unavailable
     */
    public Optional<String> fetchText(String sourceKey, String url, Map<String, String> extraHeaders) {
        return executeRequest(sourceKey, "GET", url, null, extraHeaders);
    }

    /**
     * Performs an HTTP POST with a JSON body and JSON accept/content-type headers.
     *
     * @param sourceKey    board key used to resolve per-source proxy mode
     * @param url          target endpoint URL
     * @param jsonBody     serialized JSON request payload
     * @param extraHeaders additional headers (e.g. {@code Origin}, {@code Referer})
     * @return decoded response body, or {@link Optional#empty()} when unavailable
     */
    public Optional<String> postJson(String sourceKey, String url, String jsonBody, Map<String, String> extraHeaders) {
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json");
        headers.put("Accept", "application/json");
        if (extraHeaders != null) {
            headers.putAll(extraHeaders);
        }
        return executeRequest(sourceKey, "POST", url, jsonBody, headers);
    }

    /**
     * Sleeps for the configured inter-page delay between paginated search requests.
     */
    public void pauseBetweenPages() {
        rateLimiter.sleepQuietly(runtimeConfigService.getConfig().getPageDelayMs());
    }

    /**
     * Core retry loop handling per-source proxy selection, pacing, anti-bot detection, and backoff.
     */
    private Optional<String> executeRequest(
            String sourceKey,
            String method,
            String url,
            String body,
            Map<String, String> extraHeaders
    ) {
        RuntimeScraperConfig config = runtimeConfigService.getConfig();
        URI uri = URI.create(url);
        String host = uri.getHost() != null ? uri.getHost() : sourceKey;
        int maxAttempts = Math.max(1, config.getMaxRetries() + 1);
        ProxyMode proxyMode = config.getEffectiveTransportMode(sourceKey);

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            // returns null in direct mode or when the proxy pool is empty (auto-fallback to direct)
            ProxyNode selectedProxy = resolveProxy(proxyMode);
            boolean useDirect = (selectedProxy == null);

            if (useDirect) {
                rateLimiter.acquire(host, config.getMinDelayMs(), config.getMaxDelayMs());
            } else {
                // proxies spread traffic across ips so we can use a shorter polite delay
                long proxyMin = Math.min(config.getMinDelayMs(), 1_000L);
                long proxyMax = Math.min(config.getMaxDelayMs(), 2_500L);
                rateLimiter.acquire(host, proxyMin, proxyMax);
            }

            HttpRequest request = buildRequest(uri, method, body, config, extraHeaders);

            try {
                HttpResponse<byte[]> response = send(request, selectedProxy, config);
                int status = response.statusCode();
                String responseText = decodeBody(response);

                if (status >= 200 && status < 300) {
                    if (isAntiBotBlocked(responseText)) {
                        if (!useDirect && attempt < maxAttempts) {
                            proxyPool.removeProxy(selectedProxy);
                            log.warn("[{}] Proxy {} hit anti-bot challenge on attempt {}/{}, rotating...",
                                    sourceKey, selectedProxy.address(), attempt, maxAttempts);
                            continue;
                        }
                        throw new ScrapeBlockedException(sourceKey, status,
                                "Anti-bot challenge detected while fetching " + url);
                    }
                    if (isAuthWall(responseText)) {
                        throw new ScrapeBlockedException(sourceKey, status,
                                "Login/auth wall encountered while fetching " + url);
                    }
                    return Optional.of(responseText);
                }

                // 404/410 is an expired or missing posting, not a broken proxy, so don't evict
                if (status == 404 || status == 410) {
                    log.warn("[{}] Resource not found (HTTP {}): {}", sourceKey, status, url);
                    return Optional.empty();
                }

                if (status == 429 || status == 999) {
                    Duration backoff = computeBackoff(response, attempt, config.getInitialBackoffMs());
                    rateLimiter.penalize(host, backoff);
                    log.warn("[{}] Rate limited (HTTP {}) on attempt {}/{}. Backing off {} ms.",
                            sourceKey, status, attempt, maxAttempts, backoff.toMillis());
                    if (attempt == maxAttempts) {
                        throw new ScrapeBlockedException(sourceKey, status,
                                "Rate limited (HTTP " + status + ") after " + maxAttempts + " attempts on " + url);
                    }
                    rateLimiter.sleepQuietly(backoff.toMillis());
                    continue;
                }

                if (status == 403 || status == 401 || status == 451) {
                    if (!useDirect && attempt < maxAttempts) {
                        proxyPool.removeProxy(selectedProxy);
                        log.warn("[{}] Proxy {} got HTTP {} on attempt {}/{}; evicting and retrying...",
                                sourceKey, selectedProxy.address(), status, attempt, maxAttempts);
                        continue;
                    }
                    if (status == 451) {
                        log.warn("[{}] Unavailable for legal reasons (HTTP 451) on {}", sourceKey, url);
                        return Optional.empty();
                    }
                    throw new ScrapeBlockedException(sourceKey, status,
                            "Access denied or anti-bot block (HTTP " + status + ") on " + url);
                }

                if (status >= 500 && status < 600) {
                    Duration backoff = computeBackoff(response, attempt, config.getInitialBackoffMs());
                    log.warn("[{}] Upstream HTTP {} on attempt {}/{}, retrying after {} ms",
                            sourceKey, status, attempt, maxAttempts, backoff.toMillis());
                    if (attempt < maxAttempts) {
                        rateLimiter.sleepQuietly(backoff.toMillis());
                        continue;
                    }
                    return Optional.empty();
                }

                log.warn("[{}] Unexpected HTTP {} for {}", sourceKey, status, url);
                return Optional.empty();

            } catch (ScrapeBlockedException ex) {
                throw ex;
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("HTTP fetch interrupted for " + url, ex);
            } catch (Exception ex) {
                if (!useDirect) {
                    proxyPool.removeProxy(selectedProxy);
                    log.warn("[{}] Proxy {} failed on attempt {}/{} ({}); evicting and retrying...",
                            sourceKey, selectedProxy.address(), attempt, maxAttempts, ex.getMessage());
                } else {
                    log.warn("[{}] Direct request failed on attempt {}/{} ({})",
                            sourceKey, attempt, maxAttempts, ex.getMessage());
                    if (attempt < maxAttempts) {
                        long backoffMs = computeExponentialBackoffMs(attempt, config.getInitialBackoffMs());
                        rateLimiter.sleepQuietly(backoffMs);
                    }
                }
            }
        }

        log.warn("[{}] Exhausted {} attempts fetching {}", sourceKey, maxAttempts, url);
        return Optional.empty();
    }

    private ProxyNode resolveProxy(ProxyMode mode) {
        return mode == ProxyMode.PROXIES
                ? proxyPool.getRandomAvailableProxy().orElse(null)
                : null;
    }

    private HttpRequest buildRequest(
            URI uri,
            String method,
            String body,
            RuntimeScraperConfig config,
            Map<String, String> extraHeaders
    ) {
        HttpRequest.Builder builder = HttpRequest.newBuilder()
                .uri(uri)
                .timeout(Duration.ofMillis(Math.max(1_000L, config.getReadTimeoutMs())))
                .header("User-Agent", DEFAULT_USER_AGENT)
                .header("Accept", "text/html,application/xhtml+xml,application/xml;q=0.9,application/json;q=0.8,*/*;q=0.7")
                .header("Accept-Language", "pl-PL,pl;q=0.9,en-US;q=0.8,en;q=0.7")
                .header("Accept-Encoding", "gzip");

        if (extraHeaders != null) {
            extraHeaders.forEach((k, v) -> {
                if (k != null && !k.isBlank() && v != null) {
                    builder.setHeader(k, v);
                }
            });
        }

        if ("POST".equalsIgnoreCase(method)) {
            builder.POST(HttpRequest.BodyPublishers.ofString(body != null ? body : "", StandardCharsets.UTF_8));
        } else {
            builder.GET();
        }
        return builder.build();
    }

    /**
     * Dispatches the HTTP request using either the shared direct client or a short-lived
     * proxied client closed via try-with-resources to avoid leaking selector threads/sockets.
     */
    private HttpResponse<byte[]> send(HttpRequest request, ProxyNode proxy, RuntimeScraperConfig config)
            throws IOException, InterruptedException {
        if (proxy == null) {
            return directClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        }

        // build a dedicated client per proxy node and close it right after the call
        HttpClient.Builder clientBuilder = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .proxy(ProxySelector.of(new InetSocketAddress(proxy.host(), proxy.port())))
                .connectTimeout(Duration.ofMillis(Math.max(1_000L, config.getConnectTimeoutMs())));

        if (proxy.hasCredentials()) {
            clientBuilder.authenticator(new Authenticator() {
                @Override
                protected PasswordAuthentication getPasswordAuthentication() {
                    if (getRequestorType() == RequestorType.PROXY) {
                        return new PasswordAuthentication(
                                proxy.username(),
                                proxy.password() != null ? proxy.password().toCharArray() : new char[0]
                        );
                    }
                    return null;
                }
            });
        }

        try (HttpClient proxiedClient = clientBuilder.build()) {
            return proxiedClient.send(request, HttpResponse.BodyHandlers.ofByteArray());
        }
    }

    private String decodeBody(HttpResponse<byte[]> response) throws IOException {
        byte[] raw = response.body();
        if (raw == null || raw.length == 0) {
            return "";
        }
        boolean gzipped = response.headers()
                .firstValue("Content-Encoding")
                .map(v -> v.toLowerCase(Locale.ROOT).contains("gzip"))
                .orElse(false);

        if (gzipped) {
            try (GZIPInputStream gis = new GZIPInputStream(new ByteArrayInputStream(raw))) {
                return new String(gis.readAllBytes(), StandardCharsets.UTF_8);
            }
        }
        return new String(raw, StandardCharsets.UTF_8);
    }

    private Duration computeBackoff(HttpResponse<?> response, int attempt, long initialBackoffMs) {
        Optional<String> retryAfter = response.headers().firstValue("Retry-After");
        if (retryAfter.isPresent()) {
            try {
                long seconds = Long.parseLong(retryAfter.get().trim());
                if (seconds > 0) {
                    return Duration.ofSeconds(Math.min(seconds, 120));
                }
            } catch (NumberFormatException ignored) {
            }
        }
        return Duration.ofMillis(computeExponentialBackoffMs(attempt, initialBackoffMs));
    }

    private long computeExponentialBackoffMs(int attempt, long initialBackoffMs) {
        long base = Math.max(100L, initialBackoffMs);
        long exp = base * (1L << Math.min(attempt - 1, 5));
        long jitter = ThreadLocalRandom.current().nextLong(0, Math.max(1L, base / 2));
        return Math.min(exp + jitter, 120_000L);
    }

    private boolean isAntiBotBlocked(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        String sample = body.length() > 15_000 ? body.substring(0, 15_000) : body;
        String lower = sample.toLowerCase(Locale.ROOT);
        for (String marker : ANTI_BOT_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    private boolean isAuthWall(String body) {
        if (body == null || body.isBlank()) {
            return false;
        }
        String sample = body.length() > 15_000 ? body.substring(0, 15_000) : body;
        String lower = sample.toLowerCase(Locale.ROOT);
        for (String marker : AUTH_WALL_MARKERS) {
            if (lower.contains(marker)) {
                return true;
            }
        }
        return false;
    }
}
