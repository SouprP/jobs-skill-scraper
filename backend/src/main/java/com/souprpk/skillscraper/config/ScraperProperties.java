package com.souprpk.skillscraper.config;

import com.souprpk.skillscraper.pipeline.ExtractorMode;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Static YAML-backed defaults bound from {@code scraper.*} in {@code application.yaml}.
 * Runtime edits saved to Redis via {@link RuntimeConfigService} override these values without a restart.
 */
@Data
@ConfigurationProperties(prefix = "scraper")
public class ScraperProperties {

    private boolean autoScheduleEnabled = false;
    private ExtractorMode extractorMode = ExtractorMode.REGEX;
    private boolean allowUnknownSkillTags = false;
    private long initialDelayMs = 15_000;
    private long scheduleRateMs = 14_400_000;
    private List<String> keywords = new ArrayList<>(List.of(
            "Software Engineer", "Backend", "Frontend", "Fullstack",
            "Java", "Python", "JavaScript", "DevOps", "Data Engineer", "QA Engineer"
    ));
    private List<String> locations = new ArrayList<>(List.of("Poland"));
    private Set<SeniorityLevel> seniorityLevels = new LinkedHashSet<>(List.of(
            SeniorityLevel.INTERN, SeniorityLevel.JUNIOR
    ));
    private int maxPages = 20;
    private int hoursOld = 720;

    private RateLimitProperties rateLimit = new RateLimitProperties();
    private ProxyProperties proxy = new ProxyProperties();
    private LinkedInProperties linkedin = new LinkedInProperties();
    private JustJoinItProperties justjoinit = new JustJoinItProperties();
    private NoFluffJobsProperties nofluffjobs = new NoFluffJobsProperties();
    private AiProperties ai = new AiProperties();

    /**
     * Unified per-source execution and transport mode:
     * {@code DISABLED} skips the source, {@code DIRECT} fetches without proxies, and
     * {@code PROXIES} rotates through the Redis proxy pool with automatic direct fallback.
     */
    public enum ProxyMode {
        DISABLED,
        DIRECT,
        PROXIES;

        /**
         * Returns {@code true} when this mode routes requests through the Redis proxy pool.
         */
        public boolean usesProxyPool() {
            return this == PROXIES;
        }
    }

    @Data
    public static class RateLimitProperties {
        private long minDelayMs = 6_000;
        private long maxDelayMs = 11_000;
        private long pageDelayMs = 8_000;
        private long connectTimeoutMs = 10_000;
        private long readTimeoutMs = 15_000;
        private int maxRetries = 3;
        private long initialBackoffMs = 6_000;
    }

    @Data
    public static class ProxyProperties {
        private ProxyMode mode = ProxyMode.DIRECT;
        private long refreshRateMs = 1_800_000;
        private int validationConcurrency = 40;
        private long validationTimeoutMs = 5_000;
        private int maxPoolCandidates = 15;
        private List<String> sources = new ArrayList<>(List.of(
                "https://api.proxyscrape.com/v4/free-proxy-list/get?protocol=http&timeout=10000&country=all&ssl=yes&anonymity=all&limit=500&request=displayproxies"
        ));
    }

    @Data
    public static class LinkedInProperties {
        private ProxyMode mode;
    }

    @Data
    public static class JustJoinItProperties {
        private ProxyMode mode;
        private String baseUrl = "https://justjoin.it/api/candidate-api/offers";
        private String webBaseUrl = "https://justjoin.it";
    }

    @Data
    public static class NoFluffJobsProperties {
        private ProxyMode mode;
        private String baseUrl = "https://nofluffjobs.com";
    }

    @Data
    public static class AiProperties {
        private String baseUrl = "http://localhost:12434/engines/llama.cpp/v1";
        private String model = "docker.io/ai/qwen2.5:7B-Q4_0";
        private String apiKey = "";
        private long timeoutMs = 45_000;
    }
}
