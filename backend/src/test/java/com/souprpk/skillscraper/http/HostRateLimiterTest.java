package com.souprpk.skillscraper.http;

import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;

class HostRateLimiterTest {

    @Test
    void acquireEnforcesMinimumDelayBetweenConsecutiveCalls() {
        HostRateLimiter limiter = new HostRateLimiter();
        String host = "test-rate-limit.local";

        long start = System.currentTimeMillis();
        limiter.acquire(host, 60, 80);
        limiter.acquire(host, 60, 80);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(55L);
    }

    @Test
    void penalizeDelaysNextAcquire() {
        HostRateLimiter limiter = new HostRateLimiter();
        String host = "penalized.local";

        limiter.penalize(host, Duration.ofMillis(80));
        long start = System.currentTimeMillis();
        limiter.acquire(host, 0, 0);
        long elapsed = System.currentTimeMillis() - start;

        assertThat(elapsed).isGreaterThanOrEqualTo(65L);
    }
}
