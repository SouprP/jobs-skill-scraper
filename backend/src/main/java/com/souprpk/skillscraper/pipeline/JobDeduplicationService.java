package com.souprpk.skillscraper.pipeline;

import com.souprpk.skillscraper.graph.JobPosting;
import com.souprpk.skillscraper.graph.SkillGraphStore;
import com.souprpk.skillscraper.graph.SkillGraphStore.DeletedJobRef;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;
import org.springframework.util.DigestUtils;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Two-tier job deduplication service: checks fast Redis sets first, falls back to Neo4j
 * {@link SkillGraphStore#existsByHashId(String)} on Redis cache misses, and backfills Redis automatically.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class JobDeduplicationService {

    public static final String JOBS_HASH_REDIS_KEY = "jobs:dedup:seen";
    public static final String JOBS_EXTERNAL_ID_REDIS_KEY = "jobs:dedup:external-id";

    private final StringRedisTemplate redisTemplate;
    private final SkillGraphStore graphStore;

    /**
     * Computes the deterministic MD5 content hash for a {@link JobPosting} based on company, title, and source.
     *
     * @param job job posting to hash
     * @return 32-character hex MD5 hash
     */
    public String computeJobHash(JobPosting job) {
        return computeJobHash(job.company(), job.title(), job.source());
    }

    /**
     * Computes a case- and whitespace-insensitive MD5 hash of {@code company:title:source}.
     *
     * @param company company name
     * @param title   job title
     * @param source  job board name
     * @return 32-character hex MD5 hash
     */
    public String computeJobHash(String company, String title, String source) {
        String safeCompany = company != null ? company.trim() : "";
        String safeTitle = title != null ? title.trim() : "";
        String safeSource = source != null ? source.trim() : "";
        String rawKey = (safeCompany + ":" + safeTitle + ":" + safeSource).toLowerCase(Locale.ROOT);
        return DigestUtils.md5DigestAsHex(rawKey.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * Checks whether a {@code (company, title, source)} combination has already been persisted.
     */
    public boolean isCompanyTitleSeen(String company, String title, String sourceName) {
        return isJobSeen(computeJobHash(company, title, sourceName));
    }

    /**
     * Checks Redis first for {@code jobHash}, then falls back to Neo4j on a cache miss and backfills Redis.
     *
     * @param jobHash MD5 content hash
     * @return {@code true} if the job already exists
     */
    public boolean isJobSeen(String jobHash) {
        if (jobHash == null || jobHash.isBlank()) {
            return false;
        }
        // check redis first so we don't hit neo4j on every duplicate card
        try {
            if (Boolean.TRUE.equals(redisTemplate.opsForSet().isMember(JOBS_HASH_REDIS_KEY, jobHash))) {
                return true;
            }
        } catch (Exception ex) {
            log.warn("Redis dedup check failed for hash {}: {}", jobHash, ex.getMessage());
        }

        // fall back to neo4j ground truth (e.g. after a redis flush) and backfill redis
        try {
            if (graphStore.existsByHashId(jobHash)) {
                try {
                    redisTemplate.opsForSet().add(JOBS_HASH_REDIS_KEY, jobHash);
                } catch (Exception ignored) {
                }
                return true;
            }
        } catch (Exception ex) {
            log.warn("Neo4j dedup check failed for hash {}: {}", jobHash, ex.getMessage());
        }
        return false;
    }

    /**
     * Checks whether a board-specific external ID (e.g. {@code linkedin:12345}) is already in Redis.
     */
    public boolean isExternalIdSeen(String sourceKey, String jobId) {
        if (jobId == null || jobId.isBlank()) {
            return false;
        }
        try {
            return Boolean.TRUE.equals(redisTemplate.opsForSet().isMember(JOBS_EXTERNAL_ID_REDIS_KEY, sourceKey + ":" + jobId));
        } catch (Exception ex) {
            log.warn("Redis external-id check failed for {}:{}: {}", sourceKey, jobId, ex.getMessage());
            return false;
        }
    }

    /**
     * Records a job's hash and optional external ID in Redis after Neo4j persistence succeeds.
     */
    public void markSeen(String jobHash, String sourceKey, String jobId) {
        try {
            redisTemplate.opsForSet().add(JOBS_HASH_REDIS_KEY, jobHash);
            if (jobId != null && !jobId.isBlank()) {
                redisTemplate.opsForSet().add(JOBS_EXTERNAL_ID_REDIS_KEY, sourceKey + ":" + jobId);
            }
        } catch (Exception ex) {
            log.warn("Failed to record dedup keys in Redis after Neo4j persist: {}", ex.getMessage());
        }
    }

    /**
     * Removes deleted job hashes and external IDs from Redis so deleted postings can be re-scraped later.
     *
     * @param deletedJobs job references returned by Neo4j deletion
     * @return total number of Redis set members removed
     */
    public long removeJobs(List<DeletedJobRef> deletedJobs) {
        if (deletedJobs == null || deletedJobs.isEmpty()) {
            return 0L;
        }
        Set<String> hashes = new LinkedHashSet<>();
        Set<String> externalIds = new LinkedHashSet<>();
        for (DeletedJobRef ref : deletedJobs) {
            if (ref.hashId() != null && !ref.hashId().isBlank()) {
                hashes.add(ref.hashId());
            }
            if (ref.externalId() != null && !ref.externalId().isBlank()) {
                externalIds.add(ref.externalId());
            } else {
                String inferred = inferExternalIdFromUrl(ref.source(), ref.url());
                if (inferred != null) {
                    externalIds.add(inferred);
                }
            }
        }

        long removed = 0L;
        try {
            if (!hashes.isEmpty()) {
                Long r = redisTemplate.opsForSet().remove(JOBS_HASH_REDIS_KEY, hashes.toArray());
                if (r != null) removed += r;
            }
            if (!externalIds.isEmpty()) {
                Long r = redisTemplate.opsForSet().remove(JOBS_EXTERNAL_ID_REDIS_KEY, externalIds.toArray());
                if (r != null) removed += r;
            }
        } catch (Exception ex) {
            log.warn("Failed removing deleted job keys from Redis: {}", ex.getMessage());
        }
        return removed;
    }

    public long removeSourceExternalIds(String source) {
        if (source == null || source.isBlank()) {
            return 0L;
        }
        String prefix = normalizeSourceKey(source) + ":";
        try {
            Set<String> members = redisTemplate.opsForSet().members(JOBS_EXTERNAL_ID_REDIS_KEY);
            if (members == null || members.isEmpty()) {
                return 0L;
            }
            List<Object> toRemove = new ArrayList<>();
            for (String m : members) {
                if (m != null && m.toLowerCase(Locale.ROOT).startsWith(prefix)) {
                    toRemove.add(m);
                }
            }
            if (toRemove.isEmpty()) {
                return 0L;
            }
            Long removed = redisTemplate.opsForSet().remove(JOBS_EXTERNAL_ID_REDIS_KEY, toRemove.toArray());
            return removed != null ? removed : 0L;
        } catch (Exception ex) {
            log.warn("Failed removing external IDs for source '{}' from Redis: {}", source, ex.getMessage());
            return 0L;
        }
    }

    public void clearAllDedupKeys() {
        try {
            redisTemplate.delete(List.of(JOBS_HASH_REDIS_KEY, JOBS_EXTERNAL_ID_REDIS_KEY));
        } catch (Exception ex) {
            log.warn("Failed clearing Redis dedup keys: {}", ex.getMessage());
        }
    }

    private String normalizeSourceKey(String source) {
        return source.trim().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]", "");
    }

    private String inferExternalIdFromUrl(String source, String url) {
        if (source == null || source.isBlank() || url == null || url.isBlank()) {
            return null;
        }
        String sourceKey = normalizeSourceKey(source);
        String cleanUrl = url.split("\\?")[0];
        if (cleanUrl.endsWith("/")) {
            cleanUrl = cleanUrl.substring(0, cleanUrl.length() - 1);
        }
        int lastSlash = cleanUrl.lastIndexOf('/');
        if (lastSlash < 0 || lastSlash + 1 >= cleanUrl.length()) {
            return null;
        }
        String tail = cleanUrl.substring(lastSlash + 1);
        if (sourceKey.equals("linkedin")) {
            int lastDash = tail.lastIndexOf('-');
            String digits = (lastDash >= 0 ? tail.substring(lastDash + 1) : tail).replaceAll("\\D", "");
            return digits.isBlank() ? null : "linkedin:" + digits;
        }
        return tail.isBlank() ? null : sourceKey + ":" + tail;
    }
}
