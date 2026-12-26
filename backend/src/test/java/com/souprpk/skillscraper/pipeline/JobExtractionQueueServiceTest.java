package com.souprpk.skillscraper.pipeline;

import com.souprpk.skillscraper.config.RuntimeConfigService;
import com.souprpk.skillscraper.config.RuntimeScraperConfig;
import com.souprpk.skillscraper.config.SeniorityLevel;
import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.graph.SkillGraphStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.ListOperations;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashSet;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobExtractionQueueServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private ListOperations<String, String> listOps;

    @Mock
    private SetOperations<String, String> setOps;

    @Mock
    private SkillGraphStore graphStore;

    @Mock
    private RuntimeConfigService runtimeConfigService;

    private final Deque<String> redisQueue = new ArrayDeque<>();
    private final Set<String> queuedSet = new HashSet<>();
    private JobExtractionQueueService queueService;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = JsonMapper.builder().build();
        lenient().when(redisTemplate.opsForList()).thenReturn(listOps);
        lenient().when(redisTemplate.opsForSet()).thenReturn(setOps);
        lenient().when(runtimeConfigService.getConfig()).thenReturn(RuntimeScraperConfig.builder()
                .extractorMode(ExtractorMode.REGEX)
                .allowUnknownSkillTags(true)
                .build());

        lenient().when(setOps.add(eq(JobExtractionQueueService.QUEUED_HASHES_REDIS_KEY), any(String[].class)))
                .thenAnswer(inv -> {
                    String hash = inv.getArgument(1);
                    return queuedSet.add(hash) ? 1L : 0L;
                });
        lenient().when(setOps.remove(eq(JobExtractionQueueService.QUEUED_HASHES_REDIS_KEY), any(Object[].class)))
                .thenAnswer(inv -> {
                    Object hash = inv.getArgument(1);
                    return queuedSet.remove(String.valueOf(hash)) ? 1L : 0L;
                });
        lenient().when(listOps.rightPush(eq(JobExtractionQueueService.QUEUE_REDIS_KEY), anyString()))
                .thenAnswer(inv -> {
                    redisQueue.addLast(inv.getArgument(1));
                    return (long) redisQueue.size();
                });
        lenient().when(listOps.leftPop(JobExtractionQueueService.QUEUE_REDIS_KEY))
                .thenAnswer(inv -> redisQueue.pollFirst());

        JobDeduplicationService dedupService = new JobDeduplicationService(redisTemplate, graphStore);
        SkillExtractorService extractor = new SkillExtractorService(
                new SkillCatalog(),
                runtimeConfigService,
                objectMapper
        );
        queueService = new JobExtractionQueueService(redisTemplate, objectMapper, extractor, graphStore, dedupService);
    }

    @Test
    @SuppressWarnings("unchecked")
    void enqueuesDeduplicatesDrainsSequentiallyAndPersistsToNeo4j() {
        Instant posted = Instant.parse("2026-12-26T10:00:00Z");
        JobPosting job = new JobPosting(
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

        assertThat(queueService.enqueue("hash-1", "justjoinit", job)).isTrue();
        // Duplicate enqueue before drain is ignored
        assertThat(queueService.enqueue("hash-1", "justjoinit", job)).isFalse();
        assertThat(redisQueue).hasSize(1);

        when(setOps.isMember(JobDeduplicationService.JOBS_HASH_REDIS_KEY, "hash-1")).thenReturn(false);
        when(graphStore.existsByHashId("hash-1")).thenReturn(false);
        when(graphStore.upsertJobWithSkills(any(), any(), any(), any(), any(), any(), any(), any(), any(), any()))
                .thenReturn(true);

        int persisted = queueService.drainQueue();

        assertThat(persisted).isEqualTo(1);
        assertThat(queueService.getProcessedCount()).isEqualTo(1);
        assertThat(queuedSet).isEmpty();

        ArgumentCaptor<Set<String>> skillsCaptor = ArgumentCaptor.forClass(Set.class);
        verify(graphStore).upsertJobWithSkills(
                eq("hash-1"),
                eq("Acme PL"),
                eq("Junior Java Engineer"),
                eq("Warszawa"),
                eq("https://justjoin.it/job-offer/jj-1"),
                eq("JustJoinIT"),
                eq("JUNIOR"),
                eq("2026-12-26T10:00:00Z"),
                skillsCaptor.capture(),
                eq("justjoinit:jj-1")
        );
        assertThat(skillsCaptor.getValue())
                .containsExactlyInAnyOrder("java", "kubernetes", "micronaut", "docker", "postgresql");

        verify(setOps).add(JobDeduplicationService.JOBS_HASH_REDIS_KEY, "hash-1");
        verify(setOps).add(JobDeduplicationService.JOBS_EXTERNAL_ID_REDIS_KEY, "justjoinit:jj-1");
    }

    @Test
    void doesNotMarkJobSeenInRedisWhenNeo4jUpsertFailsDuringDrain() {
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
        queueService.enqueue("hash-2", "justjoinit", job);

        when(setOps.isMember(JobDeduplicationService.JOBS_HASH_REDIS_KEY, "hash-2")).thenReturn(false);
        when(graphStore.existsByHashId("hash-2")).thenReturn(false);
        doThrow(new RuntimeException("Neo4j down"))
                .when(graphStore).upsertJobWithSkills(any(), any(), any(), any(), any(), any(), any(), any(), any(), any());

        int persisted = queueService.drainQueue();

        assertThat(persisted).isEqualTo(0);
        assertThat(queueService.getFailedCount()).isEqualTo(1);
        assertThat(queuedSet).isEmpty();
        verify(setOps, never()).add(eq(JobDeduplicationService.JOBS_HASH_REDIS_KEY), anyString());
        verify(setOps, never()).add(eq(JobDeduplicationService.JOBS_EXTERNAL_ID_REDIS_KEY), anyString());
    }

    @Test
    void clearQueueDeletesPendingRedisKeysAndReturnsPreviousSize() {
        when(listOps.size(JobExtractionQueueService.QUEUE_REDIS_KEY)).thenReturn(3L);

        long cleared = queueService.clearQueue(true);

        assertThat(cleared).isEqualTo(3L);
        verify(redisTemplate).delete(java.util.List.of(
                JobExtractionQueueService.QUEUE_REDIS_KEY,
                JobExtractionQueueService.QUEUED_HASHES_REDIS_KEY
        ));
    }
}
