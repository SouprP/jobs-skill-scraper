package com.souprpk.skillscraper.pipeline;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.ScraperProperties.ProxyMode;
import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.graph.SkillGraphStore;
import com.souprpk.skillscraper.http.ScrapeBlockedException;
import com.souprpk.skillscraper.pipeline.IngestionOrchestrator.ScrapeRunSummary;
import com.souprpk.skillscraper.proxy.RedisProxyPoolService;
import com.souprpk.skillscraper.scrapers.JobScraperStrategy;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.function.BiPredicate;
import java.util.function.Consumer;
import java.util.function.Predicate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IngestionOrchestratorTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private SetOperations<String, String> setOps;

    @Mock
    private SkillGraphStore graphStore;

    @Mock
    private JobExtractionQueueService extractionQueue;

    @Mock
    private RuntimeConfigService runtimeConfigService;

    @Mock
    private RedisProxyPoolService proxyPoolService;

    @Mock
    private JobScraperStrategy failingStrategy;

    @Mock
    private JobScraperStrategy workingStrategy;

    private IngestionOrchestrator orchestrator;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForSet()).thenReturn(setOps);
        lenient().when(failingStrategy.getSourceKey()).thenReturn("nofluffjobs");
        lenient().when(failingStrategy.getSourceName()).thenReturn("NoFluffJobs");
        lenient().when(workingStrategy.getSourceKey()).thenReturn("justjoinit");
        lenient().when(workingStrategy.getSourceName()).thenReturn("JustJoinIT");

        RuntimeScraperConfig config = RuntimeScraperConfig.builder()
                .autoScheduleEnabled(true)
                .proxyMode(ProxyMode.DIRECT)
                .hoursOld(24)
                .keywords(List.of("Java"))
                .locations(List.of("Poland"))
                .seniorityLevels(Set.of(SeniorityLevel.INTERN, SeniorityLevel.JUNIOR))
                .sourceModes(Map.of("nofluffjobs", ProxyMode.DIRECT, "justjoinit", ProxyMode.DIRECT))
                .build();
        lenient().when(runtimeConfigService.getConfig()).thenReturn(config);

        JobDeduplicationService dedupService = new JobDeduplicationService(redisTemplate, graphStore);

        orchestrator = new IngestionOrchestrator(
                dedupService,
                extractionQueue,
                runtimeConfigService,
                proxyPoolService,
                List.of(failingStrategy, workingStrategy)
        );
    }

    @AfterEach
    void tearDown() {
        orchestrator.shutdown();
    }

    @Test
    @SuppressWarnings("unchecked")
    void isolatesStrategyFailuresEnqueuesUnseenJobsAndDropsMismatchedSeniority() {
        when(failingStrategy.scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class)))
                .thenThrow(new RuntimeException("Simulated upstream error"));

        Instant posted = Instant.parse("2026-12-24T10:00:00Z");
        JobPosting juniorJob = new JobPosting(
                "jj-1",
                "JustJoinIT",
                "Acme PL",
                "Junior Java Engineer",
                "Warszawa",
                "https://justjoin.it/job-offer/jj-1",
                "We use Docker and PostgreSQL",
                SeniorityLevel.JUNIOR,
                Set.of("K8s", "Micronaut"),
                posted
        );
        JobPosting seniorJob = new JobPosting(
                "jj-senior",
                "JustJoinIT",
                "BigCorp",
                "Senior Java Engineer",
                "Warszawa",
                "https://justjoin.it/job-offer/jj-senior",
                "Java",
                SeniorityLevel.SENIOR,
                Set.of("Java"),
                posted
        );
        when(workingStrategy.scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class)))
                .thenAnswer(inv -> {
                    Consumer<JobPosting> consumer = inv.getArgument(5);
                    consumer.accept(juniorJob);
                    consumer.accept(seniorJob);
                    return List.of(juniorJob, seniorJob);
                });
        when(setOps.isMember(eq(JobDeduplicationService.JOBS_HASH_REDIS_KEY), anyString())).thenReturn(false);
        when(graphStore.existsByHashId(anyString())).thenReturn(false);
        when(extractionQueue.enqueue(anyString(), eq("justjoinit"), eq(juniorJob))).thenReturn(true);

        ScrapeRunSummary summary = orchestrator.runJobScrape();

        assertThat(summary.sources().get("nofluffjobs").errors()).isEqualTo(1);
        assertThat(summary.sources().get("justjoinit").queued()).isEqualTo(1);
        assertThat(summary.sources().get("justjoinit").skippedSeniority()).isEqualTo(1);

        verify(extractionQueue).enqueue(anyString(), eq("justjoinit"), eq(juniorJob));
        verify(extractionQueue, org.mockito.Mockito.atLeastOnce()).triggerDrainAsync();
    }

    @Test
    @SuppressWarnings("unchecked")
    void countsAlreadyQueuedJobsAsSkippedDuplicates() {
        when(failingStrategy.scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class)))
                .thenReturn(List.of());
        JobPosting job = new JobPosting(
                "jj-2",
                "JustJoinIT",
                "Acme PL",
                "Junior Java",
                "Warszawa",
                "https://justjoin.it/job-offer/jj-2",
                "Java",
                SeniorityLevel.JUNIOR,
                Set.of("Java"),
                null
        );
        when(workingStrategy.scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class)))
                .thenAnswer(inv -> {
                    Consumer<JobPosting> consumer = inv.getArgument(5);
                    consumer.accept(job);
                    return List.of(job);
                });
        when(setOps.isMember(eq(JobDeduplicationService.JOBS_HASH_REDIS_KEY), anyString())).thenReturn(false);
        when(graphStore.existsByHashId(anyString())).thenReturn(false);
        when(extractionQueue.enqueue(anyString(), eq("justjoinit"), eq(job))).thenReturn(false);

        ScrapeRunSummary summary = orchestrator.runJobScrape();

        assertThat(summary.sources().get("justjoinit").queued()).isEqualTo(0);
        assertThat(summary.sources().get("justjoinit").skippedDuplicates()).isEqualTo(1);
    }

    @Test
    @SuppressWarnings("unchecked")
    void executesEnabledStrategiesConcurrentlyInParallel() {
        CountDownLatch bothStarted = new CountDownLatch(2);

        when(failingStrategy.scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class)))
                .thenAnswer(inv -> {
                    bothStarted.countDown();
                    assertThat(bothStarted.await(3, TimeUnit.SECONDS)).isTrue();
                    return List.of();
                });

        when(workingStrategy.scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class)))
                .thenAnswer(inv -> {
                    bothStarted.countDown();
                    assertThat(bothStarted.await(3, TimeUnit.SECONDS)).isTrue();
                    return List.of();
                });

        ScrapeRunSummary summary = orchestrator.runJobScrape();

        assertThat(summary.sources()).containsKeys("nofluffjobs", "justjoinit");
        assertThat(summary.sources().get("nofluffjobs").errors()).isZero();
        assertThat(summary.sources().get("justjoinit").errors()).isZero();
    }

    @Test
    @SuppressWarnings("unchecked")
    void waitsForProxyPoolInProxyModeAndMarksBlockedSourceWithoutRepeatingKeywords() {
        RuntimeScraperConfig proxyConfig = RuntimeScraperConfig.builder()
                .autoScheduleEnabled(true)
                .proxyMode(ProxyMode.DIRECT)
                .hoursOld(24)
                .keywords(List.of("Java", "Spring Boot"))
                .locations(List.of("Poland"))
                .seniorityLevels(Set.of(SeniorityLevel.JUNIOR))
                .sourceModes(Map.of("nofluffjobs", ProxyMode.PROXIES, "justjoinit", ProxyMode.DISABLED))
                .build();
        when(runtimeConfigService.getConfig()).thenReturn(proxyConfig);
        when(proxyPoolService.refreshBeforeScrape(any())).thenReturn(true);
        when(failingStrategy.scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class)))
                .thenThrow(new ScrapeBlockedException("nofluffjobs", 403, "Access blocked"));

        ScrapeRunSummary summary = orchestrator.runJobScrape();

        verify(proxyPoolService).refreshBeforeScrape(any());
        verify(failingStrategy, times(1))
                .scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class));
        assertThat(summary.sources().get("nofluffjobs").blocked()).isTrue();
        assertThat(summary.sources().get("nofluffjobs").lastError()).contains("Access blocked");
    }

    @Test
    @SuppressWarnings("unchecked")
    void directSourcesStartImmediatelyWhileProxySourcesAwaitProxyRefresh() {
        CountDownLatch directFinished = new CountDownLatch(1);
        RuntimeScraperConfig mixedConfig = RuntimeScraperConfig.builder()
                .autoScheduleEnabled(true)
                .proxyMode(ProxyMode.DIRECT)
                .hoursOld(24)
                .keywords(List.of("Java"))
                .locations(List.of("Poland"))
                .seniorityLevels(Set.of(SeniorityLevel.JUNIOR))
                .sourceModes(Map.of("nofluffjobs", ProxyMode.PROXIES, "justjoinit", ProxyMode.DIRECT))
                .build();
        when(runtimeConfigService.getConfig()).thenReturn(mixedConfig);

        // Proxy refresh blocks until the DIRECT source has already finished scraping
        when(proxyPoolService.refreshBeforeScrape(any())).thenAnswer(inv -> {
            assertThat(directFinished.await(3, TimeUnit.SECONDS)).isTrue();
            return true;
        });
        when(workingStrategy.scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class)))
                .thenAnswer(inv -> {
                    directFinished.countDown();
                    return List.of();
                });
        when(failingStrategy.scrapeJobs(anyString(), anyString(), anySet(), any(Predicate.class), any(BiPredicate.class), any(Consumer.class)))
                .thenReturn(List.of());

        ScrapeRunSummary summary = orchestrator.runJobScrape();

        assertThat(directFinished.getCount()).isZero();
        verify(proxyPoolService, times(1)).refreshBeforeScrape(any());
        assertThat(summary.sources()).containsKeys("nofluffjobs", "justjoinit");
    }
}
