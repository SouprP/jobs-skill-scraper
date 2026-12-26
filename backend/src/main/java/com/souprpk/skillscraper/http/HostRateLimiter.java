package com.souprpk.skillscraper.http;

import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ThreadLocalRandom;

/**
 * Per-host polite request pacer with randomized jitter and adaptive cooldown penalties.
 * Each host gets its own lock so parallel scrapers never block unrelated domains.
 */
@Slf4j
@Component
public class HostRateLimiter {

    private static final long ADAPTIVE_STEP_MS = 3_000L;
    private static final long ADAPTIVE_CAP_MS = 12_000L;

    private final ConcurrentHashMap<String, Object> hostLocks = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> nextAllowedEpochMs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Long> adaptiveExtraDelayMs = new ConcurrentHashMap<>();

    /**
     * Blocks the calling thread until the next request slot for {@code host} opens,
     * then reserves a randomized jitter window for the following request.
     *
     * @param host       target hostname
     * @param minDelayMs base minimum delay in milliseconds
     * @param maxDelayMs base maximum delay in milliseconds
     */
    public void acquire(String host, long minDelayMs, long maxDelayMs) {
        String key = normalizeHost(host);
        Object lock = hostLocks.computeIfAbsent(key, ignored -> new Object());

        // add any adaptive penalty accumulated from earlier 429s on this host
        long extra = adaptiveExtraDelayMs.getOrDefault(key, 0L);
        long safeMin = Math.max(0L, minDelayMs) + extra;
        long safeMax = Math.max(safeMin, Math.max(0L, maxDelayMs) + extra);

        // serialize requests per host so two virtual threads don't burst the same domain together
        synchronized (lock) {
            long waitMs = nextAllowedEpochMs.getOrDefault(key, 0L) - System.currentTimeMillis();
            if (waitMs > 0) {
                log.debug("Rate limiting host '{}': sleeping {} ms", key, waitMs);
                sleepQuietly(waitMs);
            }
            long jitter = (safeMax > safeMin)
                    ? ThreadLocalRandom.current().nextLong(safeMin, safeMax + 1)
                    : safeMin;
            nextAllowedEpochMs.put(key, System.currentTimeMillis() + jitter);
        }
    }

    /**
     * Pushes the next allowed request time forward after a rate-limit response (HTTP 429/999)
     * and gradually increases future per-request pacing for that host.
     *
     * @param host     rate-limited hostname
     * @param cooldown backoff duration requested by the server or exponential strategy
     */
    public void penalize(String host, Duration cooldown) {
        if (cooldown == null || cooldown.isNegative() || cooldown.isZero()) {
            return;
        }
        String key = normalizeHost(host);
        nextAllowedEpochMs.merge(key, System.currentTimeMillis() + cooldown.toMillis(), Math::max);
        // widen future delays in 3s steps (capped at 12s) so we stop triggering repeated 429s
        if (cooldown.toMillis() >= 1_000L) {
            long updatedExtra = adaptiveExtraDelayMs.merge(
                    key, ADAPTIVE_STEP_MS, (prev, step) -> Math.min(ADAPTIVE_CAP_MS, prev + step));
            log.info("Applied cooldown of {} ms to host '{}' (adaptive pacing +{} ms)",
                    cooldown.toMillis(), key, updatedExtra);
        } else {
            log.debug("Applied cooldown of {} ms to host '{}'", cooldown.toMillis(), key);
        }
    }

    /**
     * Sleeps for the given duration and converts thread interruption into an unchecked exception
     * so stop signals propagate cleanly out of scraper loops.
     *
     * @param millis milliseconds to sleep (values {@code <= 0} return immediately)
     */
    public void sleepQuietly(long millis) {
        if (millis <= 0) {
            return;
        }
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted while waiting for rate limit delay", ex);
        }
    }

    private String normalizeHost(String host) {
        return host == null ? "unknown" : host.trim().toLowerCase(Locale.ROOT);
    }
}
