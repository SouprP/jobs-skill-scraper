package com.souprpk.skillscraper.proxy;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.ScraperProperties;
import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.net.InetSocketAddress;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Fetches, validates, and scores public HTTP proxies in a Redis sorted set ({@code proxy:pool:alive})
 * ordered by response latency, with deduplicated concurrent refreshes and atomic staging swaps.
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class RedisProxyPoolService {

    public static final String PROXY_ZSET_KEY = "proxy:pool:alive";
    private static final String PROXY_STAGING_KEY = "proxy:pool:alive:staging";
    private static final String VALIDATION_TARGET = "https://httpbin.org/ip";
    private static final long EMPTY_POOL_REFRESH_COOLDOWN_MS = 60_000L;

    private final StringRedisTemplate redisTemplate;
    private final ScraperProperties properties;
    private final RuntimeConfigService runtimeConfigService;

    private final AtomicReference<CompletableFuture<Integer>> activeRefresh = new AtomicReference<>();
    private final AtomicReference<Instant> lastRefreshedAt = new AtomicReference<>();
    private final AtomicLong lastAutoTriggerEpochMs = new AtomicLong(0L);

    /**
     * Periodically refreshes the proxy pool when at least one enabled source uses proxies.
     */
    @Scheduled(fixedRateString = "${scraper.proxy.refresh-rate-ms:1800000}")
    public void scheduledRefreshProxyPool() {
        if (isProxyPoolModeActive()) {
            refreshProxyPool();
        }
    }

    /**
     * Ensures a fresh proxy pool refresh is triggered (or joins an in-progress one) and waits
     * up to {@code maxWait} before returning whether any alive proxies are available.
     *
     * @param maxWait maximum wait duration before proceeding with whatever proxies are ready
     * @return {@code true} if at least one alive proxy exists in Redis
     */
    public boolean refreshBeforeScrape(Duration maxWait) {
        long timeoutMs = maxWait != null ? Math.max(1_000L, maxWait.toMillis()) : 90_000L;
        CompletableFuture<Integer> future = activeRefresh.get();
        if (future == null) {
            log.info("Forcing fresh proxy pool refresh before scrape run...");
            CompletableFuture<Integer> async = new CompletableFuture<>();
            Thread.ofVirtual().name("pre-scrape-proxy-refresh").start(() -> {
                try {
                    async.complete(refreshProxyPool());
                } catch (Exception ex) {
                    async.completeExceptionally(ex);
                }
            });
            future = async;
        } else {
            log.info("Joining in-progress proxy pool refresh before scrape (timeout {} ms)...", timeoutMs);
        }

        try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ex) {
            log.warn("Pre-scrape proxy pool refresh timed out or failed: {}", ex.getMessage());
        }
        return getAvailableProxyCount() > 0;
    }

    /**
     * Validates all candidate proxies from configured feeds and atomically swaps healthy ones
     * into Redis. Concurrent callers share the same in-flight refresh via {@code activeRefresh}.
     *
     * @return number of healthy proxies stored in Redis
     */
    public int refreshProxyPool() {
        CompletableFuture<Integer> newFuture = new CompletableFuture<>();
        // deduplicate concurrent refreshes so only one validation sweep runs at a time
        if (!activeRefresh.compareAndSet(null, newFuture)) {
            CompletableFuture<Integer> existing = activeRefresh.get();
            if (existing != null) {
                try {
                    return existing.join();
                } catch (Exception ex) {
                    return (int) getAvailableProxyCount();
                }
            }
        }

        try {
            int count = doRefreshProxyPool();
            lastRefreshedAt.set(Instant.now());
            newFuture.complete(count);
            return count;
        } catch (Exception ex) {
            newFuture.completeExceptionally(ex);
            throw ex;
        } finally {
            activeRefresh.compareAndSet(newFuture, null);
        }
    }

    private int doRefreshProxyPool() {
        List<ProxyNode> allCandidates = fetchPublicProxyList();
        if (allCandidates.isEmpty()) {
            log.warn("No candidate proxies fetched from configured proxySources.");
            return 0;
        }

        List<ProxyNode> toTest = new ArrayList<>(allCandidates);
        Collections.shuffle(toTest);

        // on a cold start, also seed the live key immediately so waiting scrapers can start early
        boolean coldStart = getAvailableProxyCount() == 0;
        redisTemplate.delete(PROXY_STAGING_KEY);
        int concurrency = Math.max(1, properties.getProxy().getValidationConcurrency());
        Semaphore semaphore = new Semaphore(concurrency);
        AtomicInteger testedCount = new AtomicInteger(0);

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (ProxyNode proxy : toTest) {
                executor.submit(() -> {
                    boolean acquired = false;
                    try {
                        semaphore.acquire();
                        acquired = true;
                        testedCount.incrementAndGet();
                        validateAndStore(proxy, PROXY_STAGING_KEY, coldStart);
                    } catch (InterruptedException ex) {
                        Thread.currentThread().interrupt();
                    } finally {
                        if (acquired) {
                            semaphore.release();
                        }
                    }
                });
            }
        }

        Long stagedCount = redisTemplate.opsForZSet().size(PROXY_STAGING_KEY);
        int aliveCount = stagedCount != null ? stagedCount.intValue() : 0;

        if (aliveCount > 0) {
            // atomic rename prunes dead proxies from the previous run without leaving an empty gap
            redisTemplate.rename(PROXY_STAGING_KEY, PROXY_ZSET_KEY);
            log.info("Refreshed Redis proxy pool with {} healthy proxies (tested all {} candidates).",
                    aliveCount, testedCount.get());
        } else {
            redisTemplate.delete(PROXY_STAGING_KEY);
            log.warn("Proxy validation found 0 healthy proxies out of {} tested; keeping previous pool if any.",
                    testedCount.get());
        }
        return aliveCount;
    }

    List<ProxyNode> fetchPublicProxyList() {
        RuntimeScraperConfig config = runtimeConfigService.getConfig();
        List<String> sourceUrls = (config != null && config.getProxySources() != null && !config.getProxySources().isEmpty())
                ? config.getProxySources()
                : properties.getProxy().getSources();

        Map<String, ProxyNode> deduped = new LinkedHashMap<>();
        Duration timeout = Duration.ofMillis(Math.max(1_000L, properties.getProxy().getValidationTimeoutMs()));

        try (HttpClient client = HttpClient.newBuilder()
                .followRedirects(HttpClient.Redirect.NORMAL)
                .connectTimeout(timeout)
                .build()) {
            for (String sourceUrl : sourceUrls) {
                if (sourceUrl == null || sourceUrl.isBlank()) {
                    continue;
                }
                try {
                    HttpRequest request = HttpRequest.newBuilder()
                            .uri(URI.create(sourceUrl.trim()))
                            .timeout(timeout)
                            .GET()
                            .build();
                    HttpResponse<String> response = client.send(
                            request,
                            HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8)
                    );
                    if (response.statusCode() == 200 && response.body() != null) {
                        for (ProxyNode node : ProxyNode.parseLines(response.body())) {
                            deduped.putIfAbsent(node.address(), node);
                        }
                    } else {
                        log.warn("Proxy source {} returned status {}", sourceUrl, response.statusCode());
                    }
                } catch (Exception ex) {
                    log.warn("Failed fetching proxy list from {}: {}", sourceUrl, ex.getMessage());
                }
            }
        }

        return List.copyOf(deduped.values());
    }

    private void validateAndStore(ProxyNode proxy, String targetZSetKey, boolean alsoPopulateLiveKey) {
        long start = System.currentTimeMillis();
        Duration timeout = Duration.ofMillis(Math.max(1_000L, properties.getProxy().getValidationTimeoutMs()));

        try (HttpClient client = HttpClient.newBuilder()
                .proxy(ProxySelector.of(new InetSocketAddress(proxy.host(), proxy.port())))
                .connectTimeout(timeout)
                .build()) {
            HttpRequest request = HttpRequest.newBuilder()
                    .uri(URI.create(VALIDATION_TARGET))
                    .timeout(timeout)
                    .GET()
                    .build();
            HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() == 200) {
                long latency = Math.max(1L, System.currentTimeMillis() - start);
                redisTemplate.opsForZSet().add(targetZSetKey, proxy.toRedisValue(), latency);
                if (alsoPopulateLiveKey) {
                    redisTemplate.opsForZSet().add(PROXY_ZSET_KEY, proxy.toRedisValue(), latency);
                }
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
        } catch (Exception ignored) {
        }
    }

    /**
     * Picks a random proxy from the fastest top-N candidates in the Redis sorted set.
     *
     * @return a healthy {@link ProxyNode}, or empty if the pool is currently empty
     */
    public Optional<ProxyNode> getRandomAvailableProxy() {
        int maxCandidates = Math.max(1, properties.getProxy().getMaxPoolCandidates());
        try {
            Set<String> fastest = redisTemplate.opsForZSet().range(PROXY_ZSET_KEY, 0, maxCandidates - 1L);
            if (fastest == null || fastest.isEmpty()) {
                triggerBackgroundRefreshIfEmpty();
                return Optional.empty();
            }
            List<String> list = List.copyOf(fastest);
            return ProxyNode.parse(list.get(ThreadLocalRandom.current().nextInt(list.size())));
        } catch (Exception ex) {
            log.warn("Failed to read proxy from Redis pool: {}", ex.getMessage());
            return Optional.empty();
        }
    }

    /**
     * Evicts a failed or blocked proxy from Redis and schedules a background refill if the pool empties.
     *
     * @param proxy proxy node to evict
     */
    public void removeProxy(ProxyNode proxy) {
        if (proxy == null) {
            return;
        }
        try {
            redisTemplate.opsForZSet().remove(PROXY_ZSET_KEY, proxy.toRedisValue());
            if (getAvailableProxyCount() == 0) {
                triggerBackgroundRefreshIfEmpty();
            }
        } catch (Exception ex) {
            log.debug("Failed to remove proxy {} from Redis: {}", proxy.address(), ex.getMessage());
        }
    }

    /**
     * Clears all validated proxies from Redis (used by admin purge).
     */
    public void clearPool() {
        try {
            redisTemplate.delete(PROXY_ZSET_KEY);
        } catch (Exception ex) {
            log.warn("Failed clearing proxy pool from Redis: {}", ex.getMessage());
        }
    }

    /**
     * Returns the current number of validated proxies stored in Redis regardless of active proxy mode.
     *
     * @return ZSET cardinality, or {@code 0} on Redis error
     */
    public long getAvailableProxyCount() {
        try {
            Long size = redisTemplate.opsForZSet().size(PROXY_ZSET_KEY);
            return size != null ? size : 0L;
        } catch (Exception ex) {
            return 0L;
        }
    }

    public Instant getLastRefreshedAt() {
        return lastRefreshedAt.get();
    }

    private void triggerBackgroundRefreshIfEmpty() {
        if (!isProxyPoolModeActive() || activeRefresh.get() != null) {
            return;
        }
        long now = System.currentTimeMillis();
        long prev = lastAutoTriggerEpochMs.get();
        if (now - prev >= EMPTY_POOL_REFRESH_COOLDOWN_MS && lastAutoTriggerEpochMs.compareAndSet(prev, now)) {
            log.info("Redis proxy pool became empty; triggering asynchronous background refresh...");
            Thread.ofVirtual().name("proxy-pool-auto-refresh").start(this::refreshProxyPool);
        }
    }

    private boolean isProxyPoolModeActive() {
        RuntimeScraperConfig config = runtimeConfigService.getConfig();
        if (config != null) {
            return config.usesProxyPoolForAnyEnabledSource();
        }
        ProxyMode mode = properties.getProxy().getMode();
        return mode != null && mode.usesProxyPool();
    }
}
