package com.souprpk.skillscraper.config;

import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import com.souprpk.skillscraper.pipeline.ExtractorMode;
import com.souprpk.skillscraper.pipeline.SkillCatalog;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Manages the active {@link RuntimeScraperConfig}, backed by Redis and cached in memory
 * so hot paths (HTTP requests, rate limiting, extraction) avoid repeated Redis round-trips.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class RuntimeConfigService {

    public static final String RUNTIME_CONFIG_REDIS_KEY = "scraper:config:runtime";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final ScraperProperties defaults;
    private final AtomicReference<RuntimeScraperConfig> cachedConfig = new AtomicReference<>();

    /**
     * Returns the current sanitized runtime configuration from the in-memory cache,
     * lazily loading from Redis (or YAML defaults) on first access.
     *
     * @return active runtime config snapshot
     */
    public RuntimeScraperConfig getConfig() {
        RuntimeScraperConfig current = cachedConfig.get();
        if (current != null) {
            return current;
        }
        RuntimeScraperConfig loaded = loadFromRedisOrDefaults();
        cachedConfig.compareAndSet(null, loaded);
        return cachedConfig.get();
    }

    /**
     * Merges non-null fields from {@code incoming} over YAML defaults, clamps out-of-range values,
     * persists the result to Redis, and updates the in-memory cache.
     *
     * @param incoming partial or full configuration update
     * @return sanitized and persisted configuration
     */
    public RuntimeScraperConfig updateConfig(RuntimeScraperConfig incoming) {
        RuntimeScraperConfig base = RuntimeScraperConfig.fromDefaults(defaults);
        RuntimeScraperConfig merged = base;
        if (incoming != null) {
            // clear default maps first so removed skills or explicit mode overrides don't get merged back in
            if (incoming.getRegexSkills() != null) {
                base.setRegexSkills(new LinkedHashMap<>());
            }
            if (incoming.getSourceModes() != null || incoming.getProxyMode() != null) {
                base.setSourceModes(new LinkedHashMap<>());
            }
            String nonNullJson = objectMapper.writeValueAsString(stripNulls(incoming));
            merged = objectMapper.readerForUpdating(base).readValue(nonNullJson);
        }
        RuntimeScraperConfig sanitized = sanitize(merged, RuntimeScraperConfig.fromDefaults(defaults));
        try {
            redisTemplate.opsForValue().set(RUNTIME_CONFIG_REDIS_KEY, objectMapper.writeValueAsString(sanitized));
            cachedConfig.set(sanitized);
            return sanitized;
        } catch (Exception ex) {
            log.error("Failed to persist runtime scraper config to Redis: {}", ex.getMessage());
            throw new IllegalStateException("Could not save runtime config to Redis", ex);
        }
    }

    /**
     * Deletes the saved runtime config from Redis and resets the in-memory cache to YAML defaults.
     */
    public void resetToDefaults() {
        try {
            redisTemplate.delete(RUNTIME_CONFIG_REDIS_KEY);
        } catch (Exception ex) {
            log.warn("Failed to delete runtime config key from Redis: {}", ex.getMessage());
        }
        cachedConfig.set(RuntimeScraperConfig.fromDefaults(defaults));
    }

    /**
     * Reads and sanitizes the persisted JSON config from Redis, falling back to YAML defaults if missing or invalid.
     */
    private RuntimeScraperConfig loadFromRedisOrDefaults() {
        RuntimeScraperConfig base = RuntimeScraperConfig.fromDefaults(defaults);
        try {
            String raw = redisTemplate.opsForValue().get(RUNTIME_CONFIG_REDIS_KEY);
            if (raw == null || raw.isBlank()) {
                return base;
            }
            JsonNode tree = objectMapper.readTree(raw);
            if (tree.has("regexSkills") && tree.get("regexSkills").isObject()) {
                base.setRegexSkills(new LinkedHashMap<>());
            }
            if ((tree.has("sourceModes") && tree.get("sourceModes").isObject()) || tree.has("proxyMode")) {
                base.setSourceModes(new LinkedHashMap<>());
            }
            RuntimeScraperConfig updated = objectMapper.readerForUpdating(base).readValue(raw);
            return sanitize(updated, RuntimeScraperConfig.fromDefaults(defaults));
        } catch (Exception ex) {
            log.warn("Failed to load runtime scraper config from Redis, falling back to YAML defaults: {}", ex.getMessage());
            return base;
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> stripNulls(RuntimeScraperConfig incoming) {
        Map<String, Object> raw = objectMapper.convertValue(incoming, Map.class);
        Map<String, Object> clean = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            if (v != null) {
                clean.put(k, v);
            }
        });
        return clean;
    }

    /**
     * Normalizes collections, deduplicates proxy URLs, cleans regex keys, and clamps numeric bounds.
     */
    private RuntimeScraperConfig sanitize(RuntimeScraperConfig cfg, RuntimeScraperConfig fallback) {
        if (cfg.getProxyMode() == null) {
            cfg.setProxyMode(fallback.getProxyMode() != null ? fallback.getProxyMode() : ProxyMode.DIRECT);
        }
        if (cfg.getExtractorMode() == null) {
            cfg.setExtractorMode(ExtractorMode.REGEX);
        }
        if (cfg.getKeywords() == null || cfg.getKeywords().isEmpty()) {
            cfg.setKeywords(fallback.getKeywords());
        }
        if (cfg.getLocations() == null || cfg.getLocations().isEmpty()) {
            cfg.setLocations(fallback.getLocations());
        }
        if (cfg.getSeniorityLevels() == null || cfg.getSeniorityLevels().isEmpty()) {
            cfg.setSeniorityLevels(fallback.getSeniorityLevels());
        }
        if (cfg.getProxySources() == null || cfg.getProxySources().isEmpty()) {
            cfg.setProxySources(fallback.getProxySources());
        } else {
            cfg.setProxySources(cfg.getProxySources().stream()
                    .filter(u -> u != null && !u.isBlank())
                    .map(String::trim)
                    .distinct()
                    .toList());
        }
        Map<String, ProxyMode> mergedModes = new LinkedHashMap<>();
        for (String knownKey : fallback.getSourceModes().keySet()) {
            mergedModes.put(knownKey, cfg.getProxyMode());
        }
        if (cfg.getSourceModes() != null) {
            cfg.getSourceModes().forEach((k, v) -> {
                if (k != null && v != null) {
                    mergedModes.put(k.toLowerCase(Locale.ROOT), v);
                }
            });
        }
        cfg.setSourceModes(mergedModes);
        if (cfg.getRegexSkills() == null) {
            cfg.setRegexSkills(fallback.getRegexSkills());
        } else {
            Map<String, List<String>> cleanedRules = new LinkedHashMap<>();
            cfg.getRegexSkills().forEach((rawKey, terms) -> {
                String cleanKey = SkillCatalog.cleanSkillKey(rawKey);
                if (cleanKey.isBlank() || terms == null) {
                    return;
                }
                List<String> cleanTerms = terms.stream()
                        .filter(t -> t != null && !t.isBlank())
                        .map(String::trim)
                        .distinct()
                        .toList();
                if (!cleanTerms.isEmpty()) {
                    cleanedRules.put(cleanKey, cleanTerms);
                }
            });
            cfg.setRegexSkills(cleanedRules);
        }
        cfg.setMaxDelayMs(Math.max(cfg.getMinDelayMs(), cfg.getMaxDelayMs()));
        cfg.setMaxPages(Math.max(1, Math.min(20, cfg.getMaxPages())));
        cfg.setHoursOld(Math.max(0, Math.min(720, cfg.getHoursOld())));
        cfg.setMaxRetries(Math.max(0, Math.min(10, cfg.getMaxRetries())));
        cfg.setScheduleRateMs(cfg.getScheduleRateMs());
        cfg.setAiTimeoutMs(cfg.getAiTimeoutMs());
        return cfg;
    }
}
