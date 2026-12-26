package com.souprpk.skillscraper.config;

import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class RuntimeConfigServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ValueOperations<String, String> valueOps;

    private ObjectMapper objectMapper;
    private ScraperProperties defaults;
    private RuntimeConfigService service;

    @BeforeEach
    void setUp() {
        objectMapper = JsonMapper.builder().build();
        defaults = new ScraperProperties();
        lenient().when(redisTemplate.opsForValue()).thenReturn(valueOps);
        service = new RuntimeConfigService(redisTemplate, objectMapper, defaults);
    }

    @Test
    void returnsYamlDefaultsWhenRedisHasNoConfigAndCachesInMemory() {
        when(valueOps.get(RuntimeConfigService.RUNTIME_CONFIG_REDIS_KEY)).thenReturn(null);

        RuntimeScraperConfig config = service.getConfig();
        RuntimeScraperConfig cachedAgain = service.getConfig();

        assertThat(cachedAgain).isSameAs(config);
        verify(valueOps, times(1)).get(RuntimeConfigService.RUNTIME_CONFIG_REDIS_KEY);
        assertThat(config.isAutoScheduleEnabled()).isFalse();
        assertThat(config.getProxyMode()).isEqualTo(ProxyMode.DIRECT);
        assertThat(config.getSourceModes()).containsEntry("linkedin", ProxyMode.DIRECT);
        assertThat(config.getLocations()).containsExactly("Poland");
        assertThat(config.isSourceEnabled("justjoinit")).isTrue();
    }

    @Test
    void savesReloadsFromRedisAndResetsRuntimeConfigToDefaults() {
        AtomicReference<String> storedJson = new AtomicReference<>();
        doAnswer(inv -> {
            storedJson.set(inv.getArgument(1));
            return null;
        }).when(valueOps).set(eq(RuntimeConfigService.RUNTIME_CONFIG_REDIS_KEY), any());
        when(valueOps.get(RuntimeConfigService.RUNTIME_CONFIG_REDIS_KEY)).thenAnswer(inv -> storedJson.get());

        RuntimeScraperConfig updated = RuntimeScraperConfig.builder()
                .autoScheduleEnabled(true)
                .proxyMode(ProxyMode.PROXIES)
                .sourceModes(Map.of(
                        "linkedin", ProxyMode.PROXIES,
                        "justjoinit", ProxyMode.DIRECT,
                        "nofluffjobs", ProxyMode.DISABLED
                ))
                .minDelayMs(4000L)
                .maxDelayMs(2000L) // should sanitize maxDelayMs >= minDelayMs
                .maxPages(3)
                .proxySources(List.of("https://example.com/http.txt", "https://example.com/http.txt", "https://example.com/https.txt"))
                .build();

        RuntimeScraperConfig saved = service.updateConfig(updated);
        assertThat(saved.getMaxDelayMs()).isEqualTo(4000L);
        assertThat(saved.getProxySources()).containsExactly("https://example.com/http.txt", "https://example.com/https.txt");
        assertThat(service.getConfig()).isSameAs(saved);

        RuntimeConfigService coldStarted = new RuntimeConfigService(redisTemplate, objectMapper, defaults);
        RuntimeScraperConfig reloaded = coldStarted.getConfig();
        assertThat(reloaded.isAutoScheduleEnabled()).isTrue();
        assertThat(reloaded.getProxyMode()).isEqualTo(ProxyMode.PROXIES);
        assertThat(reloaded.getSourceMode("linkedin")).isEqualTo(ProxyMode.PROXIES);
        assertThat(reloaded.getSourceMode("justjoinit")).isEqualTo(ProxyMode.DIRECT);
        assertThat(reloaded.getSourceMode("nofluffjobs")).isEqualTo(ProxyMode.DISABLED);
        assertThat(reloaded.isSourceEnabled("nofluffjobs")).isFalse();
        assertThat(reloaded.getMaxPages()).isEqualTo(3);
        assertThat(reloaded.getProxySources()).containsExactly("https://example.com/http.txt", "https://example.com/https.txt");

        service.resetToDefaults();
        verify(redisTemplate).delete(RuntimeConfigService.RUNTIME_CONFIG_REDIS_KEY);
        assertThat(service.getConfig().getProxyMode()).isEqualTo(ProxyMode.DIRECT);
        assertThat(service.getConfig().isAutoScheduleEnabled()).isFalse();
    }

    @Test
    void persistsCustomAddedModifiedAndRemovedRegexSkillsWithoutMergingDefaultsBack() {
        AtomicReference<String> storedJson = new AtomicReference<>();
        doAnswer(inv -> {
            storedJson.set(inv.getArgument(1));
            return null;
        }).when(valueOps).set(eq(RuntimeConfigService.RUNTIME_CONFIG_REDIS_KEY), any());
        when(valueOps.get(RuntimeConfigService.RUNTIME_CONFIG_REDIS_KEY)).thenAnswer(inv -> storedJson.get());

        RuntimeScraperConfig updated = RuntimeScraperConfig.builder()
                .regexSkills(Map.of("rust", List.of("rust", "cargo")))
                .build();

        service.updateConfig(updated);
        RuntimeConfigService coldStarted = new RuntimeConfigService(redisTemplate, objectMapper, defaults);
        RuntimeScraperConfig reloaded = coldStarted.getConfig();

        assertThat(reloaded.getRegexSkills()).containsOnlyKeys("rust");
        assertThat(reloaded.getRegexSkills().get("rust")).containsExactly("rust", "cargo");
    }
}
