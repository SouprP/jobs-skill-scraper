package com.souprpk.skillscraper.pipeline;

import com.souprpk.skillscraper.graph.SkillGraphStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.core.SetOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobDeduplicationServiceTest {

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private SetOperations<String, String> setOps;

    @Mock
    private SkillGraphStore graphStore;

    private JobDeduplicationService service;

    @BeforeEach
    void setUp() {
        lenient().when(redisTemplate.opsForSet()).thenReturn(setOps);
        service = new JobDeduplicationService(redisTemplate, graphStore);
    }

    @Test
    void computesCaseAndWhitespaceInsensitiveHash() {
        String h1 = service.computeJobHash("Acme PL", "Junior Java", "LinkedIn");
        String h2 = service.computeJobHash("  acme pl ", "junior java ", "linkedin");

        assertThat(h1).isEqualTo(h2).hasSize(32);
    }

    @Test
    void returnsTrueImmediatelyOnRedisHitWithoutQueryingNeo4j() {
        when(setOps.isMember(JobDeduplicationService.JOBS_HASH_REDIS_KEY, "abc")).thenReturn(true);

        assertThat(service.isJobSeen("abc")).isTrue();
        verify(graphStore, never()).existsByHashId("abc");
    }

    @Test
    void fallsBackToNeo4jOnRedisMissAndBackfillsRedis() {
        when(setOps.isMember(JobDeduplicationService.JOBS_HASH_REDIS_KEY, "hash-in-neo4j")).thenReturn(false);
        when(graphStore.existsByHashId("hash-in-neo4j")).thenReturn(true);

        assertThat(service.isJobSeen("hash-in-neo4j")).isTrue();
        verify(setOps).add(JobDeduplicationService.JOBS_HASH_REDIS_KEY, "hash-in-neo4j");
    }

    @Test
    void removesDeletedJobHashesAndExternalIdsIncludingUrlFallback() {
        var refs = java.util.List.of(
                new SkillGraphStore.DeletedJobRef("h1", "justjoinit:slug-1", "JustJoinIT", "https://justjoin.it/job-offer/slug-1"),
                new SkillGraphStore.DeletedJobRef("h2", "", "LinkedIn", "https://pl.linkedin.com/jobs/view/junior-java-987654?ref=abc")
        );
        when(setOps.remove(JobDeduplicationService.JOBS_HASH_REDIS_KEY, "h1", "h2")).thenReturn(2L);
        when(setOps.remove(JobDeduplicationService.JOBS_EXTERNAL_ID_REDIS_KEY, "justjoinit:slug-1", "linkedin:987654")).thenReturn(2L);

        long removed = service.removeJobs(refs);

        assertThat(removed).isEqualTo(4L);
    }
}
