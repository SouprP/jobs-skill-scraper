package com.souprpk.skillscraper.config;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import com.souprpk.skillscraper.pipeline.ExtractorMode;
import com.souprpk.skillscraper.pipeline.SkillCatalog;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Mutable runtime configuration persisted in Redis and cached in memory by {@link RuntimeConfigService}.
 * Unknown JSON properties are ignored so older Redis snapshots remain forward-compatible.
 */
@Data
@Builder(toBuilder = true)
@NoArgsConstructor
@AllArgsConstructor
@JsonIgnoreProperties(ignoreUnknown = true)
public class RuntimeScraperConfig {

    private Boolean autoScheduleEnabled;
    private Long scheduleRateMs;
    private ProxyMode proxyMode;
    private ExtractorMode extractorMode;
    private Boolean allowUnknownSkillTags;

    private String aiBaseUrl;
    private String aiModel;
    private String aiApiKey;
    private Long aiTimeoutMs;

    private List<String> keywords;
    private List<String> locations;
    private Set<SeniorityLevel> seniorityLevels;

    private Integer maxPages;
    private Integer hoursOld;
    private Long minDelayMs;
    private Long maxDelayMs;
    private Long pageDelayMs;
    private Long connectTimeoutMs;
    private Long readTimeoutMs;
    private Integer maxRetries;
    private Long initialBackoffMs;

    private Map<String, ProxyMode> sourceModes;
    private List<String> proxySources;
    private Map<String, List<String>> regexSkills;

    /**
     * Builds a fresh config snapshot populated from static {@link ScraperProperties} defaults.
     *
     * @param props YAML-bound scraper properties
     * @return default runtime configuration
     */
    public static RuntimeScraperConfig fromDefaults(ScraperProperties props) {
        ProxyMode defaultMode = props.getProxy().getMode() != null ? props.getProxy().getMode() : ProxyMode.DIRECT;
        Map<String, ProxyMode> modes = new LinkedHashMap<>();
        modes.put("linkedin", props.getLinkedin().getMode() != null ? props.getLinkedin().getMode() : defaultMode);
        modes.put("justjoinit", props.getJustjoinit().getMode() != null ? props.getJustjoinit().getMode() : defaultMode);
        modes.put("nofluffjobs", props.getNofluffjobs().getMode() != null ? props.getNofluffjobs().getMode() : defaultMode);

        return RuntimeScraperConfig.builder()
                .autoScheduleEnabled(props.isAutoScheduleEnabled())
                .scheduleRateMs(props.getScheduleRateMs())
                .proxyMode(defaultMode)
                .extractorMode(props.getExtractorMode())
                .allowUnknownSkillTags(props.isAllowUnknownSkillTags())
                .aiBaseUrl(props.getAi().getBaseUrl())
                .aiModel(props.getAi().getModel())
                .aiApiKey(props.getAi().getApiKey())
                .aiTimeoutMs(props.getAi().getTimeoutMs())
                .keywords(new ArrayList<>(props.getKeywords()))
                .locations(new ArrayList<>(props.getLocations()))
                .seniorityLevels(new LinkedHashSet<>(props.getSeniorityLevels()))
                .maxPages(props.getMaxPages())
                .hoursOld(props.getHoursOld())
                .minDelayMs(props.getRateLimit().getMinDelayMs())
                .maxDelayMs(props.getRateLimit().getMaxDelayMs())
                .pageDelayMs(props.getRateLimit().getPageDelayMs())
                .connectTimeoutMs(props.getRateLimit().getConnectTimeoutMs())
                .readTimeoutMs(props.getRateLimit().getReadTimeoutMs())
                .maxRetries(props.getRateLimit().getMaxRetries())
                .initialBackoffMs(props.getRateLimit().getInitialBackoffMs())
                .sourceModes(modes)
                .proxySources(new ArrayList<>(props.getProxy().getSources()))
                .regexSkills(SkillCatalog.defaultRegexSkills())
                .build();
    }

    public boolean isAutoScheduleEnabled() {
        return Boolean.TRUE.equals(autoScheduleEnabled);
    }

    public boolean isAllowUnknownSkillTags() {
        return Boolean.TRUE.equals(allowUnknownSkillTags);
    }

    /**
     * Returns the configured mode for a given source key, falling back to the global {@code proxyMode}.
     *
     * @param sourceKey lowercase board key (e.g. {@code "linkedin"}, {@code "justjoinit"})
     * @return resolved {@link ProxyMode}
     */
    public ProxyMode getSourceMode(String sourceKey) {
        if (sourceModes != null && sourceKey != null) {
            ProxyMode specific = sourceModes.get(sourceKey.toLowerCase(Locale.ROOT));
            if (specific != null) {
                return specific;
            }
        }
        return proxyMode != null ? proxyMode : ProxyMode.DIRECT;
    }

    /**
     * Returns {@code true} if the source is not {@link ProxyMode#DISABLED}.
     *
     * @param sourceKey board key to check
     * @return whether automatic/global scrapes should include this source
     */
    public boolean isSourceEnabled(String sourceKey) {
        return getSourceMode(sourceKey) != ProxyMode.DISABLED;
    }

    /**
     * Resolves the actual HTTP transport mode ({@link ProxyMode#DIRECT} or {@link ProxyMode#PROXIES})
     * for a source, falling back cleanly if a {@code DISABLED} source is triggered manually.
     *
     * @param sourceKey board key being fetched
     * @return non-disabled transport mode
     */
    public ProxyMode getEffectiveTransportMode(String sourceKey) {
        ProxyMode mode = getSourceMode(sourceKey);
        if (mode != ProxyMode.DISABLED) {
            return mode;
        }
        // fall back to direct if a disabled source is ever triggered explicitly via the api
        return (proxyMode != null && proxyMode != ProxyMode.DISABLED) ? proxyMode : ProxyMode.DIRECT;
    }

    /**
     * Returns {@code true} if at least one enabled source uses the Redis proxy pool.
     */
    public boolean usesProxyPoolForAnyEnabledSource() {
        if (sourceModes == null || sourceModes.isEmpty()) {
            return proxyMode != null && proxyMode.usesProxyPool();
        }
        return sourceModes.values().stream().anyMatch(m -> m != null && m.usesProxyPool());
    }

    public long getScheduleRateMs() {
        return scheduleRateMs != null && scheduleRateMs >= 60_000L ? scheduleRateMs : 14_400_000L;
    }

    public int getMaxPages() {
        return maxPages != null ? maxPages : 20;
    }

    public int getHoursOld() {
        return hoursOld != null ? Math.max(0, hoursOld) : 720;
    }

    public long getMinDelayMs() {
        return minDelayMs != null ? Math.max(0L, minDelayMs) : 6_000L;
    }

    public long getMaxDelayMs() {
        return maxDelayMs != null ? Math.max(getMinDelayMs(), maxDelayMs) : Math.max(getMinDelayMs(), 11_000L);
    }

    public long getPageDelayMs() {
        return pageDelayMs != null ? Math.max(0L, pageDelayMs) : 8_000L;
    }

    public long getConnectTimeoutMs() {
        return connectTimeoutMs != null && connectTimeoutMs > 0 ? connectTimeoutMs : 10_000L;
    }

    public long getReadTimeoutMs() {
        return readTimeoutMs != null && readTimeoutMs > 0 ? readTimeoutMs : 15_000L;
    }

    public int getMaxRetries() {
        return maxRetries != null ? Math.max(0, maxRetries) : 3;
    }

    public long getInitialBackoffMs() {
        return initialBackoffMs != null ? Math.max(0L, initialBackoffMs) : 6_000L;
    }

    public long getAiTimeoutMs() {
        return aiTimeoutMs != null ? Math.max(2_000L, aiTimeoutMs) : 45_000L;
    }
}
